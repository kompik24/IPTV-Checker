package com.kompik.iptvscan

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

data class Channel(val name: String, val url: String, val group: String = "")

class MainActivity : ComponentActivity() {
    private var checkJob: Job? = null
    private var onPlaylistLoaded: ((String, String) -> Unit)? = null
    private val openPlaylist = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { selected ->
            lifecycleScope.launch {
                runCatching {
                    contentResolver.openInputStream(selected)?.bufferedReader()?.use { reader -> reader.readText() }.orEmpty()
                }.onSuccess { body ->
                    onPlaylistLoaded?.invoke(selected.lastPathSegment ?: "playlist.m3u", body)
                }.onFailure {
                    onPlaylistLoaded?.invoke("Ошибка чтения", "")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var url by remember { mutableStateOf("") }
            var channels by remember { mutableStateOf(emptyList<Channel>()) }
            var status by remember { mutableStateOf("Добавьте плейлист M3U или M3U8") }
            var checking by remember { mutableStateOf(false) }
            var checked by remember { mutableIntStateOf(0) }
            var working by remember { mutableIntStateOf(0) }
            var failed by remember { mutableIntStateOf(0) }
            var unknown by remember { mutableIntStateOf(0) }
            var results by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
            var parallelism by remember { mutableIntStateOf(8) }
            var selectedChannel by remember { mutableStateOf<Channel?>(null) }
            var scanStartedAt by remember { mutableLongStateOf(0L) }
            var scanSpeed by remember { mutableStateOf("—") }

            onPlaylistLoaded = { label, body ->
                channels = parseM3u(body)
                status = if (channels.isEmpty()) "Каналы не найдены" else label + " · " + channels.size + " каналов"
                checked = 0; working = 0; failed = 0; unknown = 0; results = emptyMap()
            }

            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFFF8A24),
                secondary = Color(0xFFFFB15C),
                background = Color(0xFF111318),
                surface = Color(0xFF1B1F26)
            )) {
                Surface(Modifier.fillMaxSize(), color = Color(0xFF111318)) {
                    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("IPTV scan", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFF922E))
                        Text("Проверка IPTV-плейлистов", color = Color.LightGray)
                        OutlinedTextField(
                            value = url, onValueChange = { url = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Ссылка на M3U / M3U8") },
                            leadingIcon = { Icon(Icons.Default.Link, null) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    loadFromUrl(url,
                                        { loaded -> channels = loaded; status = "Загружено каналов: " + loaded.size; checked=0; working=0; failed=0; unknown=0; results=emptyMap() },
                                        { message -> status = message })
                                },
                                enabled = url.startsWith("http"),
                                modifier = Modifier.weight(1f)
                            ) { Text("Загрузить") }
                            OutlinedButton(onClick = { openPlaylist.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("Из файла")
                            }
                        }
                        Text(status, color = Color(0xFFB8C0CC))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Одновременно: $parallelism", color = Color.LightGray)
                            Slider(value = parallelism.toFloat(), onValueChange = { parallelism = it.toInt().coerceIn(1, 20) }, valueRange = 1f..20f, steps = 18, modifier = Modifier.weight(1f), enabled = !checking)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatCard("Всего", channels.size.toString(), Modifier.weight(1f))
                            StatCard("Проверено", checked.toString(), Modifier.weight(1f))
                            StatCard("Рабочие", working.toString(), Modifier.weight(1f))
                            StatCard("Ошибки", failed.toString(), Modifier.weight(1f))
                            StatCard("Неясно", unknown.toString(), Modifier.weight(1f))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(
                                onClick = {
                                    if (!checking && channels.isNotEmpty()) {
                                        checking = true; checked=0; working=0; failed=0; unknown=0; results=emptyMap()
                                        scanStartedAt = SystemClock.elapsedRealtime()
                                        scanSpeed = "—"
                                        status = "Проверка выполняется"
                                        checkJob = lifecycleScope.launch {
                                            try {
                                                val snapshot = channels.toList()
                                                val gate = Semaphore(parallelism)
                                                coroutineScope {
                                                    snapshot.map { channel ->
                                                        async(Dispatchers.Default) {
                                                            gate.withPermit {
                                                                currentCoroutineContext().ensureActive()
                                                                val outcome = withTimeoutOrNull(12000) { probe(channel.url) } ?: "НЕ УДАЛОСЬ ПРОВЕРИТЬ"
                                                                withContext(Dispatchers.Main) {
                                                                    results = results + (channel.url to outcome)
                                                                    checked++
                                                                    val elapsed = (SystemClock.elapsedRealtime() - scanStartedAt).coerceAtLeast(1L) / 1000.0
                                                                    scanSpeed = String.format(java.util.Locale.US, "%.1f канал/с", checked / elapsed)
                                                                    when (outcome) {
                                                                        "РАБОТАЕТ" -> working++
                                                                        "НЕ ПОДДЕРЖИВАЕТСЯ", "НЕ УДАЛОСЬ ПРОВЕРИТЬ" -> unknown++
                                                                        else -> failed++
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }.awaitAll()
                                                }
                                                status = "Проверка завершена"
                                            } catch (_: CancellationException) {
                                                status = "Проверка остановлена · проверено $checked из ${channels.size}"
                                            } finally {
                                                checking = false
                                                checkJob = null
                                            }
                                        }
                                    }
                                },
                                enabled = channels.isNotEmpty() && !checking
                            ) { Text("Проверить") }
                            if (checking) {
                                OutlinedButton(onClick = { checkJob?.cancel() }) { Text("Остановить проверку") }
                                Text("Проверено " + checked + " из " + channels.size + " · " + scanSpeed, color = Color.LightGray)
                            }
                        }
                        if (checking) LinearProgressIndicator(
                            progress = { if (channels.isEmpty()) 0f else checked.toFloat()/channels.size },
                            modifier = Modifier.fillMaxWidth()
                        )
                        selectedChannel?.let { channel -> EmbeddedPlayer(channel = channel, onClose = { selectedChannel = null }) }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(channels) { channel ->
                                val result = results[channel.url]
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFF202630)),
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(channel.name, color = Color.White, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                            if (result != null) Text(result, color = when (result) {
                                                "РАБОТАЕТ" -> Color(0xFF6DD58C)
                                                "НЕ ПОДДЕРЖИВАЕТСЯ", "НЕ УДАЛОСЬ ПРОВЕРИТЬ" -> Color(0xFFFFB15C)
                                                else -> Color(0xFFFF6B6B)
                                            }, fontSize = 11.sp)
                                        }
                                        if (channel.group.isNotBlank()) Text(channel.group, color = Color(0xFFFFA64D), fontSize = 12.sp)
                                        Text(channel.url, color = Color.Gray, fontSize = 11.sp, maxLines = 1)
                                        if (result == "РАБОТАЕТ") TextButton(onClick = { selectedChannel = channel }) { Text("Смотреть", color = Color(0xFFFFA64D)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun loadFromUrl(value: String, done: (List<Channel>) -> Unit, error: (String) -> Unit) {
        lifecycleScope.launch {
            try {
                val body = withContext(Dispatchers.IO) {
                    val connection = URL(value).openConnection() as HttpURLConnection
                    connection.connectTimeout = 8000; connection.readTimeout = 12000
                    try { connection.inputStream.bufferedReader().use { it.readText() } }
                    finally { connection.disconnect() }
                }
                done(parseM3u(body))
            } catch (e: Exception) {
                error("Не удалось загрузить плейлист: " + (e.message ?: "ошибка сети"))
            }
        }
    }

    private suspend fun probe(address: String): String {
        val scheme = runCatching { Uri.parse(address).scheme?.lowercase() }.getOrNull()
        if (scheme in setOf("udp", "rtp", "rtmp", "mms")) return "НЕ ПОДДЕРЖИВАЕТСЯ"
        if (scheme !in setOf("http", "https", "rtsp")) return "НЕ ПОДДЕРЖИВАЕТСЯ"
        return withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                val player = ExoPlayer.Builder(applicationContext).build()
                val finished = AtomicBoolean(false)
                lateinit var listener: Player.Listener
                fun finish(result: String) {
                    if (finished.compareAndSet(false, true)) {
                        player.removeListener(listener)
                        player.release()
                        if (continuation.isActive) continuation.resume(result)
                    }
                }
                listener = object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) finish("РАБОТАЕТ")
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
                        val httpCode = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                            .firstOrNull()?.responseCode
                        val temporaryNetworkError = causes.any {
                            it is java.net.SocketTimeoutException ||
                            it is java.net.UnknownHostException ||
                            it is java.net.ConnectException
                        }
                        if (httpCode in listOf(401, 403, 404, 410)) {
                            finish("НЕ РАБОТАЕТ")
                        } else if (temporaryNetworkError || httpCode == null) {
                            finish("НЕ УДАЛОСЬ ПРОВЕРИТЬ")
                        } else {
                            finish("НЕ РАБОТАЕТ")
                        }
                    }
                }
                continuation.invokeOnCancellation {
                    if (finished.compareAndSet(false, true)) {
                        Handler(Looper.getMainLooper()).post { player.release() }
                    }
                }
                try {
                    player.addListener(listener)
                    player.setMediaItem(MediaItem.fromUri(address))
                    player.playWhenReady = true
                    player.prepare()
                } catch (_: Exception) {
                    finish("НЕ РАБОТАЕТ")
                }
            }
        }
    }
}


@Composable
private fun EmbeddedPlayer(channel: Channel, onClose: () -> Unit) {
    val context = LocalContext.current
    var fullscreen by remember { mutableStateOf(false) }
    val exoPlayer = remember(channel.url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(channel.url))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(exoPlayer) { onDispose { exoPlayer.release() } }
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF202630)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(channel.name, color = Color.White, modifier = Modifier.weight(1f), maxLines = 1)
                TextButton(onClick = { fullscreen = true }) { Text("На весь экран", color = Color(0xFFFFA64D)) }
                TextButton(onClick = onClose) { Text("Закрыть", color = Color(0xFFFFA64D)) }
            }
            AndroidView(
                factory = { viewContext -> PlayerView(viewContext).apply { player = exoPlayer; useController = true } },
                modifier = Modifier.fillMaxWidth().height(220.dp)
            )
        }
    }
    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    AndroidView(
                        factory = { viewContext -> PlayerView(viewContext).apply { player = exoPlayer; useController = true } },
                        modifier = Modifier.fillMaxSize()
                    )
                    TextButton(onClick = { fullscreen = false }, modifier = Modifier.align(Alignment.TopEnd)) {
                        Text("Закрыть", color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Color(0xFF202630)), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text(label, color = Color.LightGray, fontSize = 11.sp)
        }
    }
}

private fun parseM3u(text: String): List<Channel> {
    val result = mutableListOf<Channel>()
    var name = "Без названия"
    var group = ""
    text.lineSequence().forEach { raw ->
        val line = raw.trim()
        if (line.startsWith("#EXTINF", true)) {
            name = line.substringAfterLast(',', "Без названия").trim().ifBlank { "Без названия" }
            group = Regex("group-title=\"([^\"]*)\"").find(line)?.groupValues?.getOrNull(1).orEmpty()
        } else if (line.isNotBlank() && !line.startsWith("#") &&
            (line.startsWith("http://") || line.startsWith("https://"))) {
            result += Channel(name, line, group)
            name = "Без названия"
            group = ""
        }
    }
    return result
}
