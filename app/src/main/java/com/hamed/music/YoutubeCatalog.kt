package com.hamed.music

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.ConcurrentHashMap

internal data class YoutubeSearchBatch(val tracks: List<Track>, val nextPage: Page?)

internal object YoutubeCatalog {
    private val client = OkHttpClient.Builder().followRedirects(true).followSslRedirects(true).retryOnConnectionFailure(true).build()
    private val cursors = ConcurrentHashMap<String, Page>()
    @Volatile private var initialized = false

    @Synchronized private fun initialize() {
        if (!initialized) {
            NewPipe.init(object : Downloader() {
                override fun execute(request: ExtractorRequest): ExtractorResponse {
                    val builder = okhttp3.Request.Builder().url(request.url())
                    request.headers().forEach { (name, values) -> values.forEach { builder.addHeader(name, it) } }
                    val body = request.dataToSend()?.toRequestBody("application/json; charset=utf-8".toMediaType())
                    when (request.httpMethod().uppercase()) {
                        "POST" -> builder.post(body ?: ByteArray(0).toRequestBody())
                        "HEAD" -> builder.head()
                        else -> builder.get()
                    }
                    client.newCall(builder.build()).execute().use { response ->
                        val text = response.body?.string() ?: ""
                        return ExtractorResponse(response.code, response.message, response.headers.toMultimap(), text, response.request.url.toString())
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

    private fun searchBatch(query: String, music: Boolean, page: Page?): YoutubeSearchBatch {
        initialize()
        val filter = if (music) YoutubeSearchQueryHandlerFactory.MUSIC_SONGS else YoutubeSearchQueryHandlerFactory.VIDEOS
        val extractor = ServiceList.YouTube.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        val result = if (page == null) extractor.initialPage else extractor.getPage(page)
        val tracks = result.items.filterIsInstance<StreamInfoItem>()
            .filter { it.url.startsWith("https://www.youtube.com/") || it.url.startsWith("https://music.youtube.com/") }
            .map { item ->
                val thumbnail = item.thumbnails.maxByOrNull { it.width * it.height }?.url ?: item.thumbnails.firstOrNull()?.url.orEmpty()
                Track(item.name.ifBlank { "فيديو من YouTube" }, item.uploaderName.orEmpty().ifBlank { "YouTube" }, item.url, thumbnail,
                    item.textualUploadDate.orEmpty(), query, music)
            }
        return YoutubeSearchBatch(tracks, result.nextPage)
    }
}
