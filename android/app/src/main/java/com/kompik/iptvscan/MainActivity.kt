package com.kompik.iptvscan

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13) IPTVChecker/1.1"
private const val PROBE_TIMEOUT_MS = 12_000L
private val PROBE_SCHEMES = setOf("http", "https", "rtsp")

private val GROUP_RE = Regex("group-title=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
private val TVG_NAME_RE = Regex("tvg-name=\"([^\"]*)\"", RegexOption.IGNORE_CASE)

/** Результат проверки одного канала. */
enum class Outcome(val label: String) {
    WORKING("РАБОТАЕТ"),
    FAILED("НЕ РАБОТАЕТ"),
    UNKNOWN("НЕ УДАЛОСЬ ПРОВЕРИТЬ"),
    UNSUPPORTED("НЕ ПОДДЕРЖИВАЕТСЯ")
}

enum class ResultFilter(val label: String) {
    ALL("Все"),
    WORKING("Рабочие"),
    FAILED("Ошибки"),
    UNCLEAR("Неясно")
}

/** Минимальная высота кадра для фильтра по качеству. */
enum class QualityFilter(val label: String, val minHeight: Int) {
    ANY("Любое", 0),
    HD("HD 720+", 720),
    FHD("FHD 1080+", 1080),
    UHD("4K", 2160)
}

/** Параметры потока, прочитанные из выбранных дорожек плеера. */
data class StreamInfo(
    val width: Int = 0,
    val height: Int = 0,
    val bitrate: Int = 0,          // бит/с, 0 — неизвестно
    val videoCodec: String? = null,
    val fps: Float = 0f,
    val hasVideo: Boolean = true
) {
    val quality: String
        get() = when {
            height >= 2160 -> "4K"
            height >= 1080 -> "FHD"
            height >= 720 -> "HD"
            height > 0 -> "SD"
            else -> ""
        }

    fun describe(): String {
        val parts = ArrayList<String>()
        if (!hasVideo) parts += "только аудио"
        if (height > 0) parts += "${width}×${height}"
        if (quality.isNotEmpty()) parts += quality
        if (bitrate > 0) {
            parts += if (bitrate >= 1_000_000) {
                String.format(Locale.US, "%.1f Мбит/с", bitrate / 1_000_000.0)
            } else {
                "${bitrate / 1000} кбит/с"
            }
        }
        videoCodec?.let { parts += it }
        if (fps > 0f) parts += String.format(Locale.US, "%.0f fps", fps)
        return parts.joinToString(" · ")
    }
}

class ProbeResult(val outcome: Outcome, val info: StreamInfo? = null)

private fun codecName(mime: String?): String? = when (mime) {
    null -> null
    "video/avc" -> "H.264"
    "video/hevc" -> "H.265"
    "video/av01" -> "AV1"
    "video/x-vnd.on2.vp9" -> "VP9"
    "video/mpeg2" -> "MPEG-2"
    "video/mp4v-es" -> "MPEG-4"
    else -> mime?.substringAfter('/')?.uppercase()
}

private fun selectedFormat(player: ExoPlayer, trackType: Int) =
    player.currentTracks.groups
        .firstOrNull { it.type == trackType && it.isSelected }
        ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }

private fun readInfo(player: ExoPlayer): StreamInfo {
    val video = selectedFormat(player, C.TRACK_TYPE_VIDEO)
    val audio = selectedFormat(player, C.TRACK_TYPE_AUDIO)
    val size = player.videoSize
    val w = if (video != null && video.width > 0) video.width else size.width
    val h = if (video != null && video.height > 0) video.height else size.height
    val vBitrate = video?.bitrate?.takeIf { it > 0 } ?: 0
    val aBitrate = audio?.bitrate?.takeIf { it > 0 } ?: 0
    return StreamInfo(
        width = w,
        height = h,
        bitrate = if (vBitrate > 0) vBitrate + aBitrate else 0,
        videoCodec = codecName(video?.sampleMimeType),
        fps = video?.frameRate?.takeIf { it > 0f } ?: 0f,
        hasVideo = video != null
    )
}

/** id уникален в рамках плейлиста: одинаковые URL больше не склеиваются. */
data class Channel(
    val id: Int,
    val name: String,
    val url: String,
    val group: String = "",
    val extinf: String = "",
    val extra: List<String> = emptyList()
)

// ---------------------------------------------------------------------------
// ViewModel: состояние переживает поворот экрана, проверка не прерывается.
// ---------------------------------------------------------------------------
class ScanViewModel(app: Application) : AndroidViewModel(app) {
    var channels by mutableStateOf(emptyList<Channel>())
        private set
    var status by mutableStateOf("Добавьте плейлист M3U или M3U8")
        private set
    var scanning by mutableStateOf(false)
        private set
    var checked by mutableIntStateOf(0)
        private set
    var working by mutableIntStateOf(0)
        private set
    var failed by mutableIntStateOf(0)
        private set
    var unclear by mutableIntStateOf(0)
        private set
    var scanSpeed by mutableStateOf("—")
        private set

    var parallelism by mutableIntStateOf(8)
    var filter by mutableStateOf(ResultFilter.ALL)
    var quality by mutableStateOf(QualityFilter.ANY)
    var query by mutableStateOf("")
    var selected by mutableStateOf<Channel?>(null)

    val results = mutableStateMapOf<Int, Outcome>()
    val details = mutableStateMapOf<Int, StreamInfo>()

    private var scanJob: Job? = null
    private var loadJob: Job? = null
    private var scanGen = 0

    // ExoPlayer.release() блокирует вызывающий поток, поэтому все проверочные плееры
    // живут на отдельном потоке — иначе «Стоп» замораживает интерфейс.
    private val probeThread = HandlerThread("iptv-probe").apply { start() }
    private val probeHandler = Handler(probeThread.looper)
    private val probeDispatcher = probeHandler.asCoroutineDispatcher("iptv-probe")

    override fun onCleared() {
        super.onCleared()
        probeThread.quitSafely()
    }

    fun computeVisible(): List<Channel> {
        val q = query.trim()
        val f = filter
        val minHeight = quality.minHeight
        if (f == ResultFilter.ALL && q.isEmpty() && minHeight == 0) return channels
        return channels.filter { ch ->
            val matchesFilter = when (f) {
                ResultFilter.ALL -> true
                ResultFilter.WORKING -> results[ch.id] == Outcome.WORKING
                ResultFilter.FAILED -> results[ch.id] == Outcome.FAILED
                ResultFilter.UNCLEAR -> {
                    val o = results[ch.id]
                    o == Outcome.UNKNOWN || o == Outcome.UNSUPPORTED
                }
            }
            val matchesQuality = minHeight == 0 || (details[ch.id]?.height ?: 0) >= minHeight
            matchesFilter && matchesQuality && (q.isEmpty() ||
                ch.name.contains(q, ignoreCase = true) ||
                ch.group.contains(q, ignoreCase = true))
        }
    }

    // --- загрузка плейлиста -------------------------------------------------
    fun loadFromUrl(value: String) {
        loadJob?.cancel()
        status = "Загрузка…"
        loadJob = viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) { download(value.trim()) }
                applyPlaylist(text, "Загружено")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Не удалось загрузить плейлист: " + (e.message ?: "ошибка сети")
            }
        }
    }

    fun loadFromUri(uri: Uri) {
        loadJob?.cancel()
        status = "Чтение файла…"
        loadJob = viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.use { it.readText() }
                        ?: throw IOException("файл недоступен")
                }
                val label = uri.lastPathSegment?.substringAfterLast('/') ?: "playlist.m3u"
                applyPlaylist(text, label)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Не удалось прочитать файл: " + (e.message ?: "ошибка")
            }
        }
    }

    private suspend fun applyPlaylist(text: String, label: String) {
        val parsed = withContext(Dispatchers.Default) { parseM3u(text) }
        resetScan()
        channels = parsed
        selected = null
        status = if (parsed.isEmpty()) "Каналы не найдены" else "$label · ${parsed.size} каналов"
    }

    private fun download(start: String): String {
        var current = start
        repeat(6) {
            val c = URL(current).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 15000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", USER_AGENT)
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val location = c.getHeaderField("Location")
                        ?: throw IOException("перенаправление без адреса")
                    current = URL(URL(current), location).toString()
                } else if (code in 200..299) {
                    return c.inputStream.bufferedReader().use { it.readText() }
                } else {
                    throw IOException("HTTP $code")
                }
            } finally {
                c.disconnect()
            }
        }
        throw IOException("слишком много перенаправлений")
    }

    // --- экспорт ------------------------------------------------------------
    fun exportWorking(uri: Uri) {
        val good = channels.filter { results[it.id] == Outcome.WORKING }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                        ?.bufferedWriter(Charsets.UTF_8)?.use { it.write(buildM3u(good)) }
                        ?: throw IOException("файл недоступен для записи")
                }
                status = "Сохранено рабочих каналов: ${good.size}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Не удалось сохранить: " + (e.message ?: "ошибка")
            }
        }
    }

    // --- проверка -----------------------------------------------------------
    private fun resetScan() {
        scanGen++
        scanJob?.cancel()
        scanJob = null
        scanning = false
        results.clear()
        details.clear()
        checked = 0; working = 0; failed = 0; unclear = 0
        scanSpeed = "—"
    }

    fun startScan() {
        if (scanning || channels.isEmpty()) return
        resetScan()
        scanning = true
        status = "Проверка выполняется"
        val snapshot = channels
        val workers = parallelism
        val next = AtomicInteger(0)
        val startedAt = SystemClock.elapsedRealtime()
        // Поколение проверки: устаревшая (отменённая при перезагрузке плейлиста)
        // проверка не трогает состояние новой. Сравнение с Job ненадёжно: корутина
        // на Main.immediate может завершиться раньше, чем присвоится scanJob.
        val gen = scanGen
        scanJob = viewModelScope.launch {
            try {
                coroutineScope {
                    repeat(workers) {
                        launch {
                            while (true) {
                                // yield: каналы без проверки (udp, rtmp…) не должны
                                // занимать главный поток целиком.
                                yield()
                                val i = next.getAndIncrement()
                                if (i >= snapshot.size) break
                                val channel = snapshot[i]
                                val result = withTimeoutOrNull(PROBE_TIMEOUT_MS) { probe(channel.url) }
                                    ?: ProbeResult(Outcome.UNKNOWN)
                                ensureActive()
                                record(channel.id, result, startedAt)
                            }
                        }
                    }
                }
                status = "Проверка завершена · рабочих: $working из ${snapshot.size}"
            } catch (e: CancellationException) {
                if (gen == scanGen) {
                    status = "Проверка остановлена · проверено $checked из ${snapshot.size}"
                }
                throw e
            } finally {
                if (gen == scanGen) {
                    scanning = false
                    scanJob = null
                }
            }
        }
    }

    fun stopScan() {
        if (scanJob?.isActive == true) status = "Останавливаю проверку…"
        scanJob?.cancel()
    }

    private fun record(id: Int, result: ProbeResult, startedAt: Long) {
        results[id] = result.outcome
        result.info?.let { details[id] = it }
        checked++
        when (result.outcome) {
            Outcome.WORKING -> working++
            Outcome.FAILED -> failed++
            else -> unclear++
        }
        val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1L) / 1000.0
        scanSpeed = String.format(Locale.US, "%.1f канал/с", checked / elapsed)
    }

    private suspend fun probe(address: String): ProbeResult {
        val scheme = runCatching { Uri.parse(address).scheme?.lowercase() }.getOrNull()
        if (scheme !in PROBE_SCHEMES) return ProbeResult(Outcome.UNSUPPORTED)
        return withContext(probeDispatcher) {
            suspendCancellableCoroutine<ProbeResult> { continuation ->
                val player = ExoPlayer.Builder(getApplication<Application>())
                    .setLooper(probeThread.looper)
                    .build()
                // Проверка не должна быть слышна.
                player.volume = 0f
                val finished = AtomicBoolean(false)
                var waitingForSize = false
                var sizeTimeout: Runnable? = null
                lateinit var listener: Player.Listener
                fun finish(result: Outcome, info: StreamInfo? = null) {
                    if (finished.compareAndSet(false, true)) {
                        sizeTimeout?.let { probeHandler.removeCallbacks(it) }
                        player.removeListener(listener)
                        player.release()
                        if (continuation.isActive) continuation.resume(ProbeResult(result, info))
                    }
                }
                listener = object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState != Player.STATE_READY || waitingForSize) return
                        val info = readInfo(player)
                        if (info.hasVideo && info.height <= 0) {
                            // Разрешение приходит чуть позже готовности: ждём до 1,5 с.
                            waitingForSize = true
                            val timeout = Runnable {
                                if (!finished.get()) finish(Outcome.WORKING, readInfo(player))
                            }
                            sizeTimeout = timeout
                            probeHandler.postDelayed(timeout, 1500)
                        } else {
                            finish(Outcome.WORKING, info)
                        }
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (waitingForSize && videoSize.height > 0) {
                            finish(Outcome.WORKING, readInfo(player))
                        }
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
                            finish(Outcome.FAILED)
                        } else if (temporaryNetworkError || httpCode == null) {
                            finish(Outcome.UNKNOWN)
                        } else {
                            finish(Outcome.FAILED)
                        }
                    }
                }
                continuation.invokeOnCancellation {
                    // Выполняется на потоке, отменившем корутину (главный): освобождение
                    // плеера уходит на поток проверки, UI не блокируется.
                    probeHandler.post {
                        if (finished.compareAndSet(false, true)) {
                            sizeTimeout?.let { probeHandler.removeCallbacks(it) }
                            player.removeListener(listener)
                            player.release()
                        }
                    }
                }
                try {
                    player.addListener(listener)
                    player.setMediaItem(MediaItem.fromUri(address))
                    player.playWhenReady = true
                    player.prepare()
                } catch (_: Exception) {
                    finish(Outcome.FAILED)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Activity
// ---------------------------------------------------------------------------
class MainActivity : ComponentActivity() {
    private val vm: ScanViewModel by viewModels()

    private val openPlaylist =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri?.let { vm.loadFromUri(it) }
        }

    private val savePlaylist =
        registerForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri: Uri? ->
            uri?.let { vm.exportWorking(it) }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFFF8A24),
                    secondary = Color(0xFFFFB15C),
                    background = Color(0xFF111318),
                    surface = Color(0xFF1B1F26)
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = Color(0xFF111318)) {
                    ScannerScreen(
                        vm = vm,
                        onPickFile = { openPlaylist.launch(arrayOf("*/*")) },
                        onExport = { savePlaylist.launch("working.m3u") }
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// UI
// ---------------------------------------------------------------------------
@Composable
private fun ScannerScreen(vm: ScanViewModel, onPickFile: () -> Unit, onExport: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val visible by remember(vm) { derivedStateOf { vm.computeVisible() } }

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp)
    ) {
        vm.selected?.let { channel ->
            Spacer(Modifier.height(8.dp))
            EmbeddedPlayer(channel = channel, onClose = { vm.selected = null })
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("IPTV scan", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFF922E))
                    Text("Проверка IPTV-плейлистов", color = Color.LightGray)
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Ссылка на M3U / M3U8") },
                        leadingIcon = { Icon(Icons.Default.Link, null) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { vm.loadFromUrl(url) },
                            enabled = url.trim().startsWith("http"),
                            modifier = Modifier.weight(1f)
                        ) { Text("Загрузить") }
                        OutlinedButton(onClick = onPickFile, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.FolderOpen, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Из файла")
                        }
                    }
                    Text(vm.status, color = Color(0xFFB8C0CC))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Одновременно: ${vm.parallelism}", color = Color.LightGray)
                        Slider(
                            value = vm.parallelism.toFloat(),
                            onValueChange = { vm.parallelism = it.toInt().coerceIn(1, 20) },
                            valueRange = 1f..20f,
                            steps = 18,
                            modifier = Modifier.weight(1f),
                            enabled = !vm.scanning
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatCard("Всего", vm.channels.size.toString(), Modifier.weight(1f))
                        StatCard("Проверено", vm.checked.toString(), Modifier.weight(1f))
                        StatCard("Рабочие", vm.working.toString(), Modifier.weight(1f))
                        StatCard("Ошибки", vm.failed.toString(), Modifier.weight(1f))
                        StatCard("Неясно", vm.unclear.toString(), Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { vm.startScan() },
                            enabled = vm.channels.isNotEmpty() && !vm.scanning
                        ) { Text("Проверить") }
                        if (vm.scanning) {
                            OutlinedButton(onClick = { vm.stopScan() }) { Text("Остановить") }
                            Text("${vm.checked} из ${vm.channels.size} · ${vm.scanSpeed}", color = Color.LightGray, fontSize = 13.sp)
                        } else {
                            OutlinedButton(onClick = onExport, enabled = vm.working > 0) {
                                Icon(Icons.Default.Save, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Сохранить рабочие (${vm.working})")
                            }
                        }
                    }
                    if (vm.scanning) {
                        LinearProgressIndicator(
                            progress = {
                                if (vm.channels.isEmpty()) 0f else vm.checked.toFloat() / vm.channels.size
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = vm.query,
                        onValueChange = { vm.query = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Поиск по названию или группе") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        trailingIcon = {
                            if (vm.query.isNotEmpty()) {
                                IconButton(onClick = { vm.query = "" }) { Icon(Icons.Default.Close, null) }
                            }
                        },
                        singleLine = true
                    )
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ResultFilter.values().forEach { option ->
                            FilterChip(
                                selected = vm.filter == option,
                                onClick = { vm.filter = option },
                                label = { Text(option.label) }
                            )
                        }
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Качество:", color = Color.LightGray, fontSize = 13.sp)
                        QualityFilter.values().forEach { option ->
                            FilterChip(
                                selected = vm.quality == option,
                                onClick = { vm.quality = option },
                                label = { Text(option.label) }
                            )
                        }
                    }
                    if (vm.channels.isNotEmpty()) {
                        Text("Показано: ${visible.size} из ${vm.channels.size}", color = Color.Gray, fontSize = 12.sp)
                    }
                }
            }
            items(visible, key = { it.id }) { channel ->
                ChannelCard(
                    channel = channel,
                    outcome = vm.results[channel.id],
                    info = vm.details[channel.id],
                    onWatch = { vm.selected = channel },
                    onCopy = { clipboard.setText(AnnotatedString(channel.url)) }
                )
            }
        }
    }
}

@Composable
private fun ChannelCard(channel: Channel, outcome: Outcome?, info: StreamInfo?, onWatch: () -> Unit, onCopy: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF202630)),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(channel.name, color = Color.White, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (outcome != null) {
                    Text(
                        outcome.label,
                        fontSize = 11.sp,
                        color = when (outcome) {
                            Outcome.WORKING -> Color(0xFF6DD58C)
                            Outcome.UNKNOWN, Outcome.UNSUPPORTED -> Color(0xFFFFB15C)
                            Outcome.FAILED -> Color(0xFFFF6B6B)
                        }
                    )
                }
            }
            if (channel.group.isNotBlank()) Text(channel.group, color = Color(0xFFFFA64D), fontSize = 12.sp)
            info?.describe()?.takeIf { it.isNotEmpty() }?.let {
                Text(it, color = Color(0xFF8FB8E8), fontSize = 12.sp)
            }
            Text(channel.url, color = Color.Gray, fontSize = 11.sp, maxLines = 1)
            Row {
                if (outcome == Outcome.WORKING || outcome == null) {
                    TextButton(onClick = onWatch) { Text("Смотреть", color = Color(0xFFFFA64D)) }
                }
                TextButton(onClick = onCopy) { Text("Копировать URL", color = Color(0xFFFFA64D)) }
            }
        }
    }
}

@Composable
private fun EmbeddedPlayer(channel: Channel, onClose: () -> Unit) {
    val context = LocalContext.current
    var fullscreen by remember { mutableStateOf(false) }
    var error by remember(channel.id) { mutableStateOf<String?>(null) }
    val exoPlayer = remember(channel.id) {
        ExoPlayer.Builder(context).build().apply {
            addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    error = "Не удалось воспроизвести: " + e.errorCodeName
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) error = null
                }
            })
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
            error?.let { Text(it, color = Color(0xFFFF6B6B), fontSize = 12.sp) }
            AndroidView(
                factory = { viewContext -> PlayerView(viewContext).apply { useController = true } },
                update = { view -> view.player = if (fullscreen) null else exoPlayer },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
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
                        factory = { viewContext ->
                            PlayerView(viewContext).apply {
                                player = exoPlayer
                                useController = true
                            }
                        },
                        onRelease = { view -> view.player = null },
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

// ---------------------------------------------------------------------------
// M3U
// ---------------------------------------------------------------------------
/** Разбирает M3U/M3U8. Сохраняет все протоколы (http, https, rtsp, udp, rtmp…). */
internal fun parseM3u(text: String): List<Channel> {
    val result = ArrayList<Channel>()
    var extinf = ""
    var name = ""
    var group = ""
    var extra = ArrayList<String>()
    var index = 0
    text.removePrefix("﻿").lineSequence().forEach { raw ->
        val line = raw.trim()
        if (line.isEmpty()) return@forEach
        if (line.startsWith("#EXTINF", ignoreCase = true)) {
            extinf = line
            // Название — после запятой, следующей за последней кавычкой атрибутов:
            // запятая внутри group-title="A, B" больше не ломает имя.
            val lastQuote = line.lastIndexOf('"')
            val comma = line.indexOf(',', if (lastQuote >= 0) lastQuote else 0)
            name = if (comma >= 0) line.substring(comma + 1).trim() else ""
            if (name.isEmpty()) name = TVG_NAME_RE.find(line)?.groupValues?.get(1).orEmpty()
            group = GROUP_RE.find(line)?.groupValues?.get(1).orEmpty()
        } else if (line.startsWith("#")) {
            if (extinf.isNotEmpty() && !line.startsWith("#EXTM3U", ignoreCase = true)) extra.add(line)
        } else if ("://" in line) {
            val finalName = name.ifBlank { line.substringAfterLast('/').ifBlank { "Без названия" } }
            result += Channel(
                id = index++,
                name = finalName,
                url = line,
                group = group,
                extinf = extinf.ifEmpty { "#EXTINF:-1,$finalName" },
                extra = extra.toList()
            )
            extinf = ""
            name = ""
            group = ""
            extra = ArrayList()
        }
    }
    return result
}

private fun buildM3u(list: List<Channel>): String = buildString {
    append("#EXTM3U\n")
    for (c in list) {
        append(c.extinf).append('\n')
        c.extra.forEach { append(it).append('\n') }
        append(c.url).append('\n')
    }
}
