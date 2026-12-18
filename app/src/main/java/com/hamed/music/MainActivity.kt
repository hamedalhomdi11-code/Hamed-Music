package com.hamed.music

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class Track(val title: String, val artist: String, val preview: String, val artwork: String, val releaseDate: String = "")

class MainActivity : ComponentActivity() {
    private var controller: MediaController? by mutableStateOf(null)
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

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
                onPlay = { queue, startIndex ->
                    val items = queue.map { track ->
                        MediaItem.Builder().setUri(track.preview).setMediaMetadata(
                            MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist)
                                .setArtworkUri(android.net.Uri.parse(track.artwork)).build()
                        ).build()
                    }
                    controller?.setMediaItems(items, startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)), 0L)
                    controller?.prepare()
                    controller?.play()
                },
                onAppend = { additions ->
                    val items = additions.map { track ->
                        MediaItem.Builder().setUri(track.preview).setMediaMetadata(
                            MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist)
                                .setArtworkUri(android.net.Uri.parse(track.artwork)).build()
                        ).build()
                    }
                    if (items.isNotEmpty()) controller?.addMediaItems(items)
                }
            )
        }
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }
}

@Composable
private fun HamedMusicApp(player: MediaController?, onPlay: (List<Track>, Int) -> Unit, onAppend: (List<Track>) -> Unit) {
    val regions = listOf("اليمني", "العراقي", "الخليجي", "المصري", "العربي", "English")
    val separateCollections = listOf("الأغاني", "القرآن والأذكار")
    var collection by remember { mutableStateOf("الأغاني") }
    var selected by remember { mutableStateOf("الكل") }
    var activeTrack by remember { mutableStateOf<Track?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var playbackRevision by remember { mutableIntStateOf(0) }
    var volume by remember { mutableFloatStateOf(0.75f) }
    var page by remember { mutableIntStateOf(0) }
    var loadingMore by remember { mutableStateOf(false) }
    var knownPreviews by remember { mutableStateOf<Set<String>>(emptySet()) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val latestTracks by rememberUpdatedState(tracks)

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
                onAppend(fresh)
            }
        } catch (_: Exception) {
            // A failed refill must never interrupt the queue already playing.
        } finally { loadingMore = false }
    }

    DisposableEffect(player) {
        if (player == null) return@DisposableEffect onDispose { }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playbackRevision++ }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                playbackRevision++
                val uri = mediaItem?.localConfiguration?.uri?.toString()
                activeTrack = latestTracks.firstOrNull { it.preview == uri } ?: activeTrack
            }
            override fun onPlaybackStateChanged(playbackState: Int) { playbackRevision++ }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(Unit) {
        // Load a mixed Arabic home feed immediately; no category tap required.
        loading = true
        try {
            val deferred = regions.map { region -> async { loadTracks(region, "", false) } }
            tracks = deferred.flatMap { it.await() }.distinctBy { it.preview }.sortedByDescending { it.releaseDate }
            knownPreviews = tracks.map { it.preview }.toSet()
            page = 0
            if (tracks.isEmpty()) error = "لم تتوفر أغاني الآن. اسحب للتحديث أو جرّب البحث."
        } catch (_: Exception) {
            error = "تعذر تحميل القائمة التلقائية. تحقق من الإنترنت."
        } finally { loading = false }
    }

    DisposableEffect(player) {
        if (player == null) return@DisposableEffect onDispose { }
        val queueListener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (player.mediaItemCount - player.currentMediaItemIndex <= 4) {
                    scope.launch { loadMoreTracks() }
                }
            }
        }
        player.addListener(queueListener)
        onDispose { player.removeListener(queueListener) }
    }

    LaunchedEffect(listState, tracks.size) {
        snapshotFlow {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= tracks.size - 5
        }.distinctUntilChanged().collect { nearEnd ->
            if (nearEnd && tracks.isNotEmpty()) loadMoreTracks()
        }
    }

    val currentTrack = activeTrack
    val isPlaying = player?.isPlaying == true
    // Read the revision so Compose refreshes the player labels after steering-wheel commands.
    @Suppress("UNUSED_VARIABLE") val revision = playbackRevision

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFFB99AFF), secondary = Color(0xFF55D6BE),
        background = Color(0xFF0D0D12), surface = Color(0xFF191923)
    )) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF0D0D12)) {
            Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                Spacer(Modifier.height(28.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("HAMED", color = Color(0xFFB99AFF), fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                        Text("MUSIC", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Icon(Icons.Default.GraphicEq, null, tint = Color(0xFF55D6BE), modifier = Modifier.size(38.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text("موسيقاك في مكان واحد", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("الأغاني المشهورة أولاً • من الأحدث إلى الأقدم", color = Color.LightGray, fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    separateCollections.forEach { item ->
                        FilterChip(selected = collection == item, onClick = {
                            collection = item
                            selected = "الكل"
                            loading = true
                            scope.launch {
                                try {
                                    tracks = if (item == "الأغاني") regions.flatMap { loadTracks(it, "", false) }
                                        .distinctBy { it.preview }.sortedByDescending { it.releaseDate }
                                    else loadTracks("القرآن والأذكار", "", true)
                                    page = 0
                                    knownPreviews = tracks.map { it.preview }.toSet()
                                    error = if (tracks.isEmpty()) "لا توجد نتائج متاحة حالياً في هذه القائمة." else null
                                } catch (_: Exception) { error = "تعذر تحميل القائمة." }
                                finally { loading = false }
                            }
                        }, label = { Text(item) })
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf("الكل") + if (collection == "الأغاني") regions else listOf("القرآن والأذكار")).forEach { region ->
                        FilterChip(selected = selected == region, onClick = {
                            selected = region
                            loading = true
                            scope.launch {
                                try {
                                    tracks = if (collection == "القرآن والأذكار") loadTracks("القرآن والأذكار", query, true)
                                    else if (region == "الكل") regions.flatMap { loadTracks(it, query, false) }
                                        .distinctBy { it.preview }.sortedByDescending { it.releaseDate }
                                    else loadTracks(region, query, false)
                                    page = 0
                                    knownPreviews = tracks.map { it.preview }.toSet()
                                    error = if (tracks.isEmpty()) "لا توجد نتائج متاحة حالياً." else null
                                } catch (_: Exception) { error = "تعذر تحميل هذه القائمة." }
                                finally { loading = false }
                            }
                        }, label = { Text(region) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFFB99AFF),
                                selectedLabelColor = Color(0xFF15121C), labelColor = Color.White))
                    }
                }
                OutlinedTextField(value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(), placeholder = { Text("ابحث عن أغنية أو فنان") },
                    leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true,
                    shape = RoundedCornerShape(16.dp))
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    loading = true; error = null
                    scope.launch {
                        try {
                            tracks = if (collection == "القرآن والأذكار") loadTracks("القرآن والأذكار", query, true)
                                else if (selected == "الكل") regions.flatMap { loadTracks(it, query, false) }
                                    .distinctBy { it.preview }.sortedByDescending { it.releaseDate }
                                else loadTracks(selected, query, false)
                            page = 0
                            knownPreviews = tracks.map { it.preview }.toSet()
                            if (tracks.isEmpty()) error = "لم نعثر على نتائج مطابقة. جرّب كلمة بحث أخرى."
                        } catch (_: Exception) { error = "تعذر جلب النتائج. تحقق من الإنترنت وحاول مجدداً." }
                        loading = false
                    }
                }, modifier = Modifier.fillMaxWidth().height(46.dp), shape = RoundedCornerShape(15.dp)) {
                    Icon(Icons.Default.Search, null); Spacer(Modifier.width(8.dp))
                    Text("بحث", fontWeight = FontWeight.Bold)
                }

                // Player controls stay visible in-app; MediaSession exposes the same transport
                // controls to Bluetooth AVRCP steering-wheel buttons and headset controls.
                Card(Modifier.fillMaxWidth().padding(top = 10.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF211D2B)), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text(currentTrack?.title ?: "جاهز للتشغيل", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(currentTrack?.artist ?: "اختر أغنية من القائمة", color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                            IconButton(onClick = { if (isPlaying) player?.pause() else player?.play() }, enabled = player != null) {
                                Icon(if (isPlaying) Icons.Default.PauseCircleFilled else Icons.Default.PlayCircleFilled,
                                    if (isPlaying) "إيقاف مؤقت" else "تشغيل", tint = Color(0xFF55D6BE), modifier = Modifier.size(38.dp))
                            }
                            Spacer(Modifier.width(14.dp))
                            IconButton(onClick = { volume = (volume - 0.1f).coerceAtLeast(0f); player?.volume = volume }) {
                                Icon(Icons.Default.VolumeDown, "خفض الصوت", tint = Color.White)
                            }
                            IconButton(onClick = { volume = (volume + 0.1f).coerceAtMost(1f); player?.volume = volume }) {
                                Icon(Icons.Default.VolumeUp, "رفع الصوت", tint = Color.White)
                            }
                        }
                    }
                }

                if (loading) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("نجهّز لك مزيج الأغاني...", color = Color.LightGray, fontSize = 13.sp)
                    }
                }
                if (error != null) Text(error!!, color = Color(0xFFFFB4AB), fontSize = 13.sp)
                if (tracks.isNotEmpty()) Text("مختارات لك • ${tracks.size} أغنية", color = Color(0xFFB99AFF), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp, bottom = 5.dp))
                LazyColumn(state = listState, modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    itemsIndexed(tracks) { index, track ->
                        Row(Modifier.fillMaxWidth().background(Color(0xFF191923), RoundedCornerShape(15.dp))
                            .clickable { activeTrack = track; onPlay(tracks, index) }.padding(11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(48.dp).background(Color(0xFF302640), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.MusicNote, null, tint = Color(0xFFB99AFF))
                            }
                            Spacer(Modifier.width(11.dp))
                            Column(Modifier.weight(1f)) {
                                Text(track.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(track.artist, color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                            }
                            IconButton(onClick = { activeTrack = track; onPlay(tracks, index) }) {
                                Icon(Icons.Default.PlayCircle, null, tint = Color(0xFF55D6BE))
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Hamed Music", color = Color.Gray, fontSize = 11.sp)
                    Text("تحكم Bluetooth / Media", color = Color.Gray, fontSize = 10.sp)
                }
            }
        }
    }
}

private suspend fun loadTracks(region: String, query: String, religious: Boolean, offset: Int = 0): List<Track> = withContext(Dispatchers.IO) {
    val country = when (region) {
        "العراقي" -> "iq"
        "المصري", "العربي" -> "eg"
        "English" -> "us"
        else -> "sa"
    }
    val regionalTerm = when (region) {
        "اليمني" -> "Yemeni popular songs hits"
        "العراقي" -> "Iraqi popular songs hits"
        "الخليجي" -> "Khaleeji Gulf popular songs hits"
        "المصري" -> "Egyptian popular songs hits"
        "العربي" -> "Arabic popular songs top hits"
        "English" -> "popular English hit songs"
        else -> "Quran recitation adhkar"
    }
    val term = if (query.isBlank()) regionalTerm else "$regionalTerm $query"
    val url = "https://itunes.apple.com/search?term=" + java.net.URLEncoder.encode(term, "UTF-8") +
        "&country=$country&media=music&entity=song&limit=200&offset=$offset"
    val request = Request.Builder().url(url).header("User-Agent", "HamedMusic/1.2").build()
    val religiousTerms = listOf("quran", "qur'an", "قرآن", "اذكار", "أذكار", "دعاء", "تلاوة", "recitation", "adhkar")
    val allResults = OkHttpClient().newCall(request).execute().use { response ->
        if (!response.isSuccessful) error("HTTP ${response.code}")
        val array = JSONObject(response.body?.string() ?: "{}").optJSONArray("results")
            ?: return@withContext emptyList()
        (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val preview = item.optString("previewUrl")
            if (preview.isBlank() || preview == "null") return@mapNotNull null
            val title = item.optString("trackName", "بدون عنوان")
            val artist = item.optString("artistName", "فنان غير معروف")
            val searchable = "$title $artist".lowercase()
            val looksReligious = religiousTerms.any { searchable.contains(it) }
            val categoryMatches = if (religious) looksReligious else !looksReligious
            if (!categoryMatches) return@mapNotNull null
            val releaseDate = item.optString("releaseDate")
            val released = runCatching { java.time.Instant.parse(releaseDate).toEpochMilli() }.getOrDefault(0L)
            Track(title, artist, preview, item.optString("artworkUrl100", ""), releaseDate) to released
        }
    }
    // Widen the time window until a useful number of matches is available.
    // iTunes relevance order is retained as a practical signal for well-known tracks.
    val windowsInDays = listOf(30, 60, 90, 180, 365, Int.MAX_VALUE)
    val collected = mutableListOf<Track>()
    val seen = mutableSetOf<String>()
    for (days in windowsInDays) {
        val cutoff = if (days == Int.MAX_VALUE) 0L else
            System.currentTimeMillis() - days.toLong() * 24L * 60L * 60L * 1000L
        allResults.forEach { (track, released) ->
            if (released >= cutoff && seen.add(track.preview)) collected.add(track)
        }
        if (collected.size >= 30 || days == Int.MAX_VALUE) break
    }
    collected
}
