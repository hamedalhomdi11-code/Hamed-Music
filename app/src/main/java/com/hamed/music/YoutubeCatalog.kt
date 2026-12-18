package com.hamed.music

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal data class YoutubeSearchBatch(val tracks: List<Track>, val nextPage: Page?)

internal object YoutubeCatalog {
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()
    private val cursors = ConcurrentHashMap<String, Page>()
    @Volatile private var initialized = false

    @Synchronized
    private fun initialize() {
        if (!initialized) {
            NewPipe.init(object : Downloader() {
                override fun execute(request: ExtractorRequest): ExtractorResponse {
                    val builder = okhttp3.Request.Builder().url(request.url())
                    request.headers().forEach { (name, values) ->
                        values.forEach { value -> builder.addHeader(name, value) }
                    }
                    val body = request.dataToSend()?.toRequestBody(
                        "application/json; charset=utf-8".toMediaType()
                    )
                    when (request.httpMethod().uppercase()) {
                        "POST" -> builder.post(body ?: ByteArray(0).toRequestBody())
                        "HEAD" -> builder.head()
                        else -> builder.get()
                    }
                    client.newCall(builder.build()).execute().use { response ->
                        val text = response.body?.string() ?: ""
                        return ExtractorResponse(
                            response.code,
                            response.message,
                            response.headers.toMultimap(),
                            text,
                            response.request.url.toString()
                        )
                    }
                }
            })
            initialized = true
        }
    }

    fun searchTracks(query: String, music: Boolean, offset: Int): List<Track> {
        val key = "$music|$query"
        val page = if (offset == 0) null else cursors[key]
        val result = searchBatch(query, music, page)
        if (result.nextPage == null) cursors.remove(key) else cursors[key] = result.nextPage
        return result.tracks
    }

    fun searchBatch(query: String, music: Boolean, page: Page?): YoutubeSearchBatch {
        initialize()
        val service = ServiceList.YouTube
        val filter = if (music) YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            else YoutubeSearchQueryHandlerFactory.VIDEOS
        val extractor = service.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        val result = if (page == null) extractor.initialPage else extractor.getPage(page)
        val tracks = result.items.filterIsInstance<StreamInfoItem>()
            .filter { it.url.startsWith("https://www.youtube.com/") || it.url.startsWith("https://music.youtube.com/") }
            .map { item ->
                val thumbnail = item.thumbnails.maxByOrNull { it.width * it.height }?.url
                    ?: item.thumbnails.firstOrNull()?.url.orEmpty()
                Track(
                    title = item.name.ifBlank { "فيديو من YouTube" },
                    artist = item.uploaderName.orEmpty().ifBlank { "YouTube" },
                    preview = item.url,
                    artwork = thumbnail,
                    releaseDate = item.textualUploadDate.orEmpty(),
                    searchQuery = query,
                    musicSearch = music
                )
            }
        return YoutubeSearchBatch(tracks, result.nextPage)
    }
}

internal object YoutubePlaybackResolver {
    private data class CachedStream(val url: String, val createdAt: Long)
    private val cache = ConcurrentHashMap<String, CachedStream>()

    fun resolve(watchUrl: String): String {
        val now = System.currentTimeMillis()
        cache[watchUrl]?.let {
            if (now - it.createdAt < 15 * 60 * 1000L) return it.url
            cache.remove(watchUrl)
        }

        val info = StreamInfo.getInfo(watchUrl)
        // Media3 is explicitly configured for progressive MP4. Prefer a muxed AVC stream
        // (audio + video in one file) so both the picture and sound are decoded.
        val muxedMp4 = info.videoStreams
            .filter { !it.isVideoOnly && it.format == MediaFormat.MPEG_4 }
            .sortedWith(
                compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream> {
                    it.codec.orEmpty().contains("avc", ignoreCase = true) || it.codec.orEmpty().contains("h264", ignoreCase = true)
                }.thenByDescending { it.height }
            )
            .firstOrNull { (it.url ?: it.content).startsWith("https://") }
            ?: throw IOException("YouTube did not provide a compatible MP4 video with audio")

        val streamUrl = muxedMp4.url ?: muxedMp4.content
        cache[watchUrl] = CachedStream(streamUrl, now)
        if (cache.size > 120) cache.entries.firstOrNull()?.let { cache.remove(it.key) }
        return streamUrl
    }
}
