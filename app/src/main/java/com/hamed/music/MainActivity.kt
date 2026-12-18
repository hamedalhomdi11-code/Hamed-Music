package com.hamed.music

import android.content.ComponentName
import android.os.Build
import android.app.PictureInPictureParams
import android.util.Rational
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import androidx.media3.common.util.UnstableApi

data class Track(val title: String, val artist: String, val preview: String, val artwork: String, val releaseDate: String = "", val searchQuery: String = "", val musicSearch: Boolean = true)

class MainActivity : ComponentActivity() {
    private var controller: MediaController? by mutableStateOf(null)
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var inPip by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = SessionToken(this, ComponentName(this, MusicPlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            try { controller = controllerFuture?.get() } catch (_: Exception) { }
        }, MoreExecutors.directExecutor())

        setContent {
            HamedMusicApp(
                player = controller,
                pipMode = inPip,
                onEnterPip = { enterMusicPip() },
                onPlay = { queue, startIndex ->
                    queue.getOrNull(startIndex)?.let { MusicPlaybackService.prepareQueue(it.searchQuery, it.musicSearch) }
                    val items = queue.map { track ->
                        MediaItem.Builder().setUri(track.preview).setMimeType("application/dash+xml")
                            .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist)
                                .setArtworkUri(android.net.Uri.parse(track.artwork)).build()).build()
                    }
                    controller?.setMediaItems(items, startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)), 0L)
                    controller?.prepare()
                    controller?.play()
                },
                onAppend = { additions ->
                    val items = additions.map { track ->
                        MediaItem.Builder().setUri(track.preview).setMimeType("application/dash+xml")
                            .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist)
                                .setArtworkUri(android.net.Uri.parse(track.artwork)).build()).build()
                    }
                    if (items.isNotEmpty()) controller?.addMediaItems(items)
                }
            )
        }
    }

    private fun enterMusicPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && controller?.isPlaying == true) {
            val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(true)
            enterPictureInPictureMode(builder.build())
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterMusicPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun HamedMusicApp(player: MediaController?, pipMode: Boolean, onEnterPip: () -> Unit, onPlay: (List<Track>, Int) -> Unit, onAppend: (List<Track>) -> Unit) {
    val regions = listOf("اليمني", "العراقي", "الخليجي", "المصري", "العربي", "English")
    val separateCollections = listOf("الأغاني", "القرآن والأذكار")
    var collection by remember { mutableStateOf("الأغاني") }
    var selected by remember { mutableStateOf("الكل") }
    var activeTrack by remember { mutableStateOf<Track?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var playerError by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var playbackRevision by remember { mutableIntStateOf(0) }
    var volume by remember { mutableFloatStateOf(0.75f) }
    var page by remember { mutableIntStateOf(0) }
    var loadingMore by remember { mutableStateOf(false) }
    var knownPreviews by remember { mutableStateOf<Set<String>>(emptySet()) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val latestTracks by rememberUpdatedState(tracks)
    val headerItemCount = 5

    suspend fun loadMoreTracks() {
        if (loadingMore || collection != "الأغاني") return
        loadingMore = true
        try {
            val nextPage = page + 1
            val offset = nextPage * 200
            val fetched = if (selected == "الكل") regions.flatMap { loadTracks(it, query, false, offset) }
                else loadTracks(selected, query, false, offset)
            val fresh = fetched.filter { it.preview !in knownPreviews }.distinctBy { it.preview }
            page = nextPage
            if (fresh.isNotEmpty()) {
                knownPreviews = knownPreviews + fresh.map { it.preview }
                tracks = tracks + fresh
            }
        } catch (_: Exception) {
            error = "تعذر تحميل المزيد الآن؛ سيستمر تشغيل الطابور الحالي."
        } finally { loadingMore = false }
    }

    suspend fun reloadTracks(region: String = selected, targetCollection: String = collection, search: String = query) {
        loading = true
        error = null
        try {
            val freshTracks = if (targetCollection == "القرآن والأذكار") {
                loadTracks("القرآن والأذكار", search, true)
            } else if (region == "الكل") {
                regions.flatMap { loadTracks(it, search, false) }.distinctBy { it.preview }.sortedByDescending { it.releaseDate }
            } else {
                loadTracks(region, search, false)
            }
            tracks = freshTracks
            page = 0
            knownPreviews = freshTracks.map { it.preview }.toSet()
            if (freshTracks.isEmpty()) error = "لم نعثر على نتائج. جرّب بحثاً آخر."
            listState.scrollToItem(0)
        } catch (_: Exception) {
            error = "تعذر جلب النتائج من YouTube. تحقق من الاتصال وحاول مجدداً."
        } finally { loading = false }
    }

    DisposableEffect(player) {
        if (player == null) return@DisposableEffect onDispose { }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playbackRevision++ }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                playerError = null
                playbackRevision++
                val uri = mediaItem?.localConfiguration?.uri?.toString()
                activeTrack = latestTracks.firstOrNull { it.preview == uri } ?: activeTrack
            }
            override fun onPlaybackStateChanged(playbackState: Int) { playbackRevision++ }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                playerError = "تعذر تشغيل هذا الفيديو: " + (error.cause?.message ?: error.errorCodeName)
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(Unit) { reloadTracks("الكل", "الأغاني", "") }

    DisposableEffect(player) {
        if (player == null) return@DisposableEffect onDispose { }
        val queueListener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (player.mediaItemCount - player.currentMediaItemIndex <= 4) scope.launch { loadMoreTracks() }
            }
        }
        player.addListener(queueListener)
        onDispose { player.removeListener(queueListener) }
    }

    LaunchedEffect(listState, tracks.size) {
        snapshotFlow {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= headerItemCount + tracks.size - 5
        }.distinctUntilChanged().collect { nearEnd ->
            if (nearEnd && tracks.isNotEmpty()) loadMoreTracks()
        }
    }

    val currentTrack = activeTrack
    val isPlaying = player?.isPlaying == true
    @Suppress("UNUSED_VARIABLE") val revision = playbackRevision

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFFB99AFF), secondary = Color(0xFF55D6BE),
        background = Color(0xFF0D0D12), surface = Color(0xFF191923)
    )) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF0D0D12)) {
            if (pipMode) {
                AndroidView(
                    factory = { context -> PlayerView(context).apply { useController = true; this.player = player; resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT } },
                    update = { it.player = player },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(top = 24.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("HAMED", color = Color(0xFFB99AFF), fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                                Text("MUSIC", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            Icon(Icons.Default.GraphicEq, null, tint = Color(0xFF55D6BE), modifier = Modifier.size(38.dp))
                        }
                        Text("موسيقاك من YouTube", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("بحث وتشغيل فيديو وصوت • قائمة متجددة", color = Color.LightGray, fontSize = 13.sp)
                    }
                    item {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("ابحث عن أغنية أو فنان على YouTube") },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            trailingIcon = {
                                if (query.isNotBlank()) IconButton(onClick = { query = ""; scope.launch { reloadTracks(search = "") } }) {
                                    Icon(Icons.Default.Close, "مسح البحث")
                                }
                            },
                            singleLine = true, shape = RoundedCornerShape(16.dp)
                        )
                        Button(onClick = { scope.launch { reloadTracks(search = query) } },
                            modifier = Modifier.fillMaxWidth().height(46.dp), shape = RoundedCornerShape(15.dp)) {
                            Icon(Icons.Default.Search, null); Spacer(Modifier.width(8.dp))
                            Text("بحث في YouTube", fontWeight = FontWeight.Bold)
                        }
                    }
                    item {
                        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF211D2B)), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                AndroidView(
                                    factory = { context -> PlayerView(context).apply {
                                        useController = true
                                        this.player = player
                                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                                    } },
                                    update = { it.player = player },
                                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                                )
                                Text(currentTrack?.title ?: "شغّل فيديو من القائمة", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                                Text(currentTrack?.artist ?: "فيديو YouTube سيظهر هنا", color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                                playerError?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 11.sp, maxLines = 2) }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                                    IconButton(onClick = { player?.seekToPreviousMediaItem() }, enabled = player != null) { Icon(Icons.Default.SkipPrevious, "السابق", tint = Color.White) }
                                    IconButton(onClick = { if (isPlaying) player?.pause() else player?.play() }, enabled = player != null) {
                                        Icon(if (isPlaying) Icons.Default.PauseCircleFilled else Icons.Default.PlayCircleFilled,
                                            if (isPlaying) "إيقاف مؤقت" else "تشغيل", tint = Color(0xFF55D6BE), modifier = Modifier.size(42.dp))
                                    }
                                    IconButton(onClick = { player?.seekToNextMediaItem() }, enabled = player != null) { Icon(Icons.Default.SkipNext, "التالي", tint = Color.White) }
                                    IconButton(onClick = { volume = (volume - 0.1f).coerceAtLeast(0f); player?.volume = volume }) { Icon(Icons.Default.VolumeDown, "خفض الصوت", tint = Color.White) }
                                    IconButton(onClick = { volume = (volume + 0.1f).coerceAtMost(1f); player?.volume = volume }) { Icon(Icons.Default.VolumeUp, "رفع الصوت", tint = Color.White) }
                                    IconButton(onClick = onEnterPip, enabled = isPlaying) { Icon(Icons.Default.PictureInPictureAlt, "نافذة عائمة", tint = Color(0xFF55D6BE)) }
                                }
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("المكتبة", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                separateCollections.forEach { item ->
                                    FilterChip(selected = collection == item, onClick = {
                                        collection = item; selected = "الكل"
                                        scope.launch { reloadTracks("الكل", item, query) }
                                    }, label = { Text(item) })
                                }
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                (listOf("الكل") + if (collection == "الأغاني") regions else listOf("القرآن والأذكار")).forEach { region ->
                                    FilterChip(selected = selected == region, onClick = {
                                        selected = region; scope.launch { reloadTracks(region, collection, query) }
                                    }, label = { Text(region) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = Color(0xFFB99AFF),
                                            selectedLabelColor = Color(0xFF15121C), labelColor = Color.White))
                                }
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(if (collection == "الأغاني") "أغاني YouTube" else "القرآن والأذكار",
                                color = Color(0xFFB99AFF), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text("اضغط على أي نتيجة لبدء الفيديو وإضافته إلى قائمة التشغيل", color = Color.LightGray, fontSize = 12.sp)
                            if (loading) Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp)); Text("نبحث في YouTube...", color = Color.LightGray, fontSize = 13.sp)
                            }
                            error?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 13.sp) }
                            Text("${tracks.size} نتيجة", color = Color.Gray, fontSize = 11.sp)
                        }
                    }
                    itemsIndexed(tracks, key = { _, track -> track.preview }) { index, track ->
                        Row(Modifier.fillMaxWidth().background(Color(0xFF191923), RoundedCornerShape(15.dp))
                            .clickable { activeTrack = track; onPlay(tracks, index) }.padding(11.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(54.dp).background(Color(0xFF302640), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.PlayCircle, null, tint = Color(0xFF55D6BE), modifier = Modifier.size(30.dp))
                            }
                            Spacer(Modifier.width(11.dp))
                            Column(Modifier.weight(1f)) {
                                Text(track.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2)
                                Text(track.artist, color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                            }
                            IconButton(onClick = { activeTrack = track; onPlay(tracks, index) }) { Icon(Icons.Default.PlayArrow, "تشغيل", tint = Color(0xFF55D6BE)) }
                        }
                    }
                    if (loadingMore) item {
                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp)); Text("نضيف نتائج أخرى من YouTube...", color = Color.LightGray, fontSize = 12.sp)
                        }
                    }
                    item { Text("Hamed Music • تشغيل بالخلفية والتحكم عبر Bluetooth", color = Color.Gray, fontSize = 11.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) }
                }
            }
        }
    }
}

private suspend fun loadTracks(region: String, query: String, religious: Boolean, offset: Int = 0): List<Track> = withContext(Dispatchers.IO) {
    val regionalTerm = when (region) {
        "اليمني" -> "Yemeni songs music"
        "العراقي" -> "Iraqi songs music"
        "الخليجي" -> "Khaleeji Gulf songs music"
        "المصري" -> "Egyptian songs music"
        "العربي" -> "Arabic songs music"
        "English" -> "popular English songs"
        else -> if (religious) "Quran recitation adhkar" else "popular Arabic songs"
    }
    val term = if (query.isBlank()) regionalTerm else "$regionalTerm $query"
    YoutubeCatalog.searchTracks(term, music = !religious, offset = offset)
}
