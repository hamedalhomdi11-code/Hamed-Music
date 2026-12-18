package com.hamed.music

import android.app.PictureInPictureParams
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.util.Rational
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged

data class Track(val title: String, val artist: String, val preview: String, val artwork: String, val releaseDate: String = "", val searchQuery: String = "", val musicSearch: Boolean = true)

class MainActivity : ComponentActivity() {
    private var pipPlaying = false
    private var inPip by mutableStateOf(false)
    private var activeWebView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HamedMusicApp(
                pipMode = inPip,
                onPlaybackChanged = { pipPlaying = it },
                onWebViewReady = { activeWebView = it }
            )
        }
    }

    private fun enterMusicPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && pipPlaying) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterMusicPip()
    }

    override fun onPictureInPictureModeChanged(active: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(active, newConfig)
        inPip = active
    }

    override fun onDestroy() {
        activeWebView?.apply { stopLoading(); loadUrl("about:blank"); destroy() }
        activeWebView = null
        super.onDestroy()
    }
}

@Composable
private fun OfficialYouTubePlayer(
    track: Track?,
    pipMode: Boolean,
    onPlaybackChanged: (Boolean) -> Unit,
    onWebViewReady: (WebView) -> Unit,
    onEnded: () -> Unit,
    onPlayerError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.loadsImagesAutomatically = true
                setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                setBackgroundColor(android.graphics.Color.BLACK)
                webChromeClient = WebChromeClient()
                webViewClient = WebViewClient()
                addJavascriptInterface(object {
                    @JavascriptInterface fun state(value: Int) {
                        post {
                            onPlaybackChanged(value == 1)
                            if (value == 0) onEnded()
                        }
                    }
                    @JavascriptInterface fun playerError(value: Int) {
                        post { onPlayerError(if (value == 101 || value == 150 || value == 152) "YouTube منع تشغيل هذا الفيديو داخل التطبيق (رمز الخطأ $value). جرّب نسخة أخرى من الفيديو أو افتحه مباشرة في YouTube." else "تعذر تشغيل الفيديو من YouTube (رمز الخطأ $value). تحقق من الاتصال أو جرّب فيديو آخر.") }
                    }
                    @JavascriptInterface fun ready() {
                        post { onPlayerError("") }
                    }
                }, "HamedBridge")
                onWebViewReady(this)
                loadDataWithBaseURL(
                    "https://appassets.androidplatform.net/",
                    """
                    <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
                    <style>html,body,#player{margin:0;width:100%;height:100%;background:#000;overflow:hidden}</style></head>
                    <body><div id="player"></div><script>
                    var ytPlayer;
                    function onYouTubeIframeAPIReady(){
                      ytPlayer=new YT.Player('player',{width:'100%',height:'100%',videoId:'',
                        playerVars:{playsinline:1,controls:1,rel:0,enablejsapi:1,origin:'https://appassets.androidplatform.net'},
                        events:{
                          onReady:function(){if(window.HamedBridge)HamedBridge.ready();if(window.pendingVideo){playVideo(window.pendingVideo);window.pendingVideo=null;}},
                          onStateChange:function(e){if(window.HamedBridge)HamedBridge.state(e.data);},
                          onError:function(e){if(window.HamedBridge)HamedBridge.playerError(e.data);}
                        }
                      });
                      window.playerReady=true;
                      if(window.pendingVideo){playVideo(window.pendingVideo);window.pendingVideo=null;}
                    }
                    function playVideo(id){if(ytPlayer){ytPlayer.loadVideoById({videoId:id});ytPlayer.playVideo();}else{window.pendingVideo=id;}}
                    </script><script src="https://www.youtube.com/iframe_api"></script></body></html>
                    """.trimIndent(),
                    "text/html", "UTF-8", null
                )
            }
        },
        update = { webView ->
            val id = track?.preview?.let { Regex("(?:v=|youtu\\.be/|/shorts/|/embed/)([A-Za-z0-9_-]{11})").find(it)?.groupValues?.get(1) }
            if (id != null && webView.tag != id) {
                webView.tag = id
                webView.evaluateJavascript("if(window.playerReady){playVideo('$id');}else{window.pendingVideo='$id';}", null)
            }
            if (pipMode) webView.visibility = android.view.View.VISIBLE
        }
    )
}

@Composable
private fun HamedMusicApp(
    pipMode: Boolean,
    onPlaybackChanged: (Boolean) -> Unit,
    onWebViewReady: (WebView) -> Unit
) {
    val regions = listOf("اليمني", "العراقي", "الخليجي", "المصري", "العربي", "English")
    val collections = listOf("الأغاني", "القرآن والأذكار")
    var collection by remember { mutableStateOf("الأغاني") }
    var selected by remember { mutableStateOf("الكل") }
    var activeTrack by remember { mutableStateOf<Track?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var playing by remember { mutableStateOf(false) }
    var playerError by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(0) }
    var loadingMore by remember { mutableStateOf(false) }
    var known by remember { mutableStateOf<Set<String>>(emptySet()) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val latestTracks by rememberUpdatedState(tracks)

    suspend fun reload(region: String = selected, target: String = collection, search: String = query) {
        loading = true; error = null
        try {
            val result = if (target == "القرآن والأذكار") loadTracks(target, search, true)
                else if (region == "الكل") regions.flatMap { loadTracks(it, search, false) }.distinctBy { it.preview }.sortedByDescending { it.releaseDate }
                else loadTracks(region, search, false)
            tracks = result
            known = result.map { it.preview }.toSet()
            page = 0
            if (result.isEmpty()) error = "لم نعثر على نتائج. جرّب بحثاً آخر."
            listState.scrollToItem(0)
        } catch (_: Exception) { error = "تعذر جلب النتائج من YouTube. تحقق من الاتصال وحاول مجدداً." }
        finally { loading = false }
    }

    suspend fun loadMore() {
        if (loadingMore || collection != "الأغاني") return
        loadingMore = true
        try {
            val next = page + 1
            val fetched = if (selected == "الكل") regions.flatMap { loadTracks(it, query, false, next * 200) }
                else loadTracks(selected, query, false, next * 200)
            val fresh = fetched.filter { it.preview !in known }.distinctBy { it.preview }
            page = next
            tracks = tracks + fresh
            known = known + fresh.map { it.preview }
        } catch (_: Exception) { error = "تعذر تحميل المزيد الآن." }
        finally { loadingMore = false }
    }

    LaunchedEffect(Unit) { reload("الكل", "الأغاني", "") }
    LaunchedEffect(listState, tracks.size) {
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= tracks.size + 8 }
            .distinctUntilChanged().collect { if (it && tracks.isNotEmpty()) loadMore() }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFB99AFF), secondary = Color(0xFF55D6BE), background = Color(0xFF0D0D12), surface = Color(0xFF191923))) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF0D0D12)) {
            Column(Modifier.fillMaxSize()) {
                // Keep one WebView attached outside the lazy list so scrolling and PiP never destroy playback.
                OfficialYouTubePlayer(
                    activeTrack, pipMode, { playing = it; onPlaybackChanged(it) }, onWebViewReady,
                    { scope.launch {
                        val idx = latestTracks.indexOfFirst { it.preview == activeTrack?.preview }
                        if (idx >= 0 && idx + 1 < latestTracks.size) activeTrack = latestTracks[idx + 1]
                    } }, { playerError = it },
                    if (pipMode) Modifier.fillMaxSize()
                    else Modifier.fillMaxWidth().padding(horizontal = 16.dp).aspectRatio(16f / 9f)
                )
                if (!pipMode) {
                    LazyColumn(
                        state = listState, modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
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
                        Text("مشغل YouTube الرسمي • نافذة صورة داخل صورة", color = Color.LightGray, fontSize = 13.sp)
                    }
                    item {
                        OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("ابحث عن أغنية أو فنان على YouTube") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
                        Button(onClick = { scope.launch { reload(search = query) } }, modifier = Modifier.fillMaxWidth().height(46.dp)) {
                            Icon(Icons.Default.Search, null); Spacer(Modifier.width(8.dp)); Text("بحث في YouTube")
                        }
                    }
                    item {
                        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF211D2B)), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(activeTrack?.title ?: "اختر فيديو من القائمة لبدء التشغيل", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2)
                                Text(activeTrack?.artist ?: "مشغل YouTube الرسمي", color = Color.LightGray, fontSize = 12.sp)
                                Text(if (playerError.isNotBlank()) playerError else if (playing) "يتم تشغيل الفيديو الآن" else "اختر أغنية من القائمة لتشغيلها.", color = if (playerError.isNotBlank()) Color(0xFFFFB4AB) else Color(0xFF55D6BE), fontSize = 11.sp)
                            }
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("المكتبة", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                collections.forEach { item -> FilterChip(selected = collection == item, onClick = { collection = item; selected = "الكل"; scope.launch { reload("الكل", item, query) } }, label = { Text(item) }) }
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                (listOf("الكل") + if (collection == "الأغاني") regions else listOf("القرآن والأذكار")).forEach { region ->
                                    FilterChip(selected = selected == region, onClick = { selected = region; scope.launch { reload(region, collection, query) } }, label = { Text(region) })
                                }
                            }
                        }
                    }
                    item {
                        Text(if (collection == "الأغاني") "أغاني YouTube" else "القرآن والأذكار", color = Color(0xFFB99AFF), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        error?.let { Text(it, color = Color(0xFFFFB4AB), fontSize = 13.sp) }
                        Text("${tracks.size} نتيجة", color = Color.Gray, fontSize = 11.sp)
                    }
                    itemsIndexed(tracks, key = { _, track -> track.preview }) { _, track ->
                        Row(Modifier.fillMaxWidth().background(Color(0xFF191923), RoundedCornerShape(15.dp)).clickable { activeTrack = track }.padding(11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(54.dp).background(Color(0xFF302640), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.PlayCircle, null, tint = Color(0xFF55D6BE), modifier = Modifier.size(30.dp))
                            }
                            Spacer(Modifier.width(11.dp))
                            Column(Modifier.weight(1f)) {
                                Text(track.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2)
                                Text(track.artist, color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                            }
                            Icon(Icons.Default.PlayArrow, "تشغيل", tint = Color(0xFF55D6BE))
                        }
                    }
                    if (loadingMore) item { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
                    }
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
