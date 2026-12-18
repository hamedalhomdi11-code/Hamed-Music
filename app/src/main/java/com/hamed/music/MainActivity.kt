package com.hamed.music

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class Track(val title: String, val artist: String, val preview: String, val artwork: String)

class MainActivity : ComponentActivity() {
    private var player: ExoPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = ExoPlayer.Builder(this).build()
        setContent {
            HamedMusicApp(
                onPlay = { track -> player?.setMediaItem(MediaItem.fromUri(track.preview)); player?.prepare(); player?.play() },
                onPause = { player?.pause() }
            )
        }
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}

@Composable
private fun HamedMusicApp(onPlay: (Track) -> Unit, onPause: () -> Unit) {
    val regions = listOf("اليمني", "العراقي", "الخليجي", "العربي")
    var selected by remember { mutableStateOf(regions.first()) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFFB99AFF),
        secondary = Color(0xFF55D6BE),
        background = Color(0xFF0D0D12),
        surface = Color(0xFF191923)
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
                Spacer(Modifier.height(20.dp))
                Text("اكتشف صوتك", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                Text("اختَر منطقتك واكتشف الأغاني المتاحة للاستماع", color = Color.LightGray, fontSize = 13.sp)
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    regions.forEach { region ->
                        FilterChip(
                            selected = selected == region,
                            onClick = { selected = region },
                            label = { Text(region) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFFB99AFF),
                                selectedLabelColor = Color(0xFF15121C),
                                labelColor = Color.White
                            )
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("ابحث عن أغنية أو فنان") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp)
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        loading = true; error = null
                        scope.launch {
                            try { tracks = loadTracks(selected, query); if (tracks.isEmpty()) error = "لم تتوفر معاينات موسيقية لهذه المنطقة حالياً." }
                            catch (_: Exception) { error = "تعذر جلب الأغاني. تحقق من اتصال الإنترنت ثم حاول مجدداً." }
                            loading = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else {
                        Icon(Icons.Default.PlayArrow, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (query.isBlank()) "اكتشف الأغاني المتاحة" else "ابحث وشغّل", fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(16.dp))
                if (error != null) Text(error!!, color = Color(0xFFFFB4AB), fontSize = 13.sp)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(tracks) { track ->
                        Row(
                            Modifier.fillMaxWidth().background(Color(0xFF191923), RoundedCornerShape(16.dp))
                                .clickable { onPlay(track) }.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(46.dp).background(Color(0xFF302640), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.MusicNote, null, tint = Color(0xFFB99AFF))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(track.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(track.artist, color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                            }
                            IconButton(onClick = { onPlay(track) }) { Icon(Icons.Default.PlayCircle, null, tint = Color(0xFF55D6BE)) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Hamed Music", color = Color.Gray, fontSize = 11.sp)
                    Text("المعاينات المتاحة عبر Apple Music", color = Color.Gray, fontSize = 10.sp)
                }
            }
        }
    }
}

private suspend fun loadTracks(region: String, query: String): List<Track> = withContext(Dispatchers.IO) {
    val country = when (region) {
        "العراقي" -> "iq"
        "الخليجي" -> "sa"
        "اليمني" -> "sa"
        else -> "sa"
    }
    val term = if (query.isBlank()) "top songs" else query
    val url = "https://itunes.apple.com/search?term=" + java.net.URLEncoder.encode(term, "UTF-8") +
        "&country=$country&media=music&entity=song&limit=30"
    val request = Request.Builder().url(url).header("User-Agent", "HamedMusic/1.0").build()
    OkHttpClient().newCall(request).execute().use { response ->
        if (!response.isSuccessful) error("HTTP ${response.code}")
        val root = JSONObject(response.body?.string() ?: "{}")
        val array = root.optJSONArray("results") ?: return@withContext emptyList()
        (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val preview = item.optString("previewUrl")
            if (preview.isBlank() || preview == "null") null else Track(
                item.optString("trackName", "بدون عنوان"),
                item.optString("artistName", "فنان غير معروف"),
                preview,
                item.optString("artworkUrl100", "")
            )
        }
    }
}
