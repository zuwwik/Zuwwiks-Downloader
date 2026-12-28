package com.zuwwiks.downloader

import android.Manifest
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.HttpURLConnection
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val sharedLink = MutableStateFlow("")
    private val sharedCookies = MutableStateFlow<Uri?>(null)
    private val core get() = (application as DownloaderApplication).core

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        accept(intent)
        setContent {
            val state by core.state.collectAsState()
            val link by sharedLink.collectAsState()
            val cookies by sharedCookies.collectAsState()
            val ready by core.ready.collectAsState()
            LaunchedEffect(cookies, ready) {
                if (ready) cookies?.let {
                    core.importCookies(it)
                    sharedCookies.value = null
                }
            }
            AppLanguage(state.obj("settings").text("language")) {
                DownloaderTheme(state.obj("settings"), core) {
                    DownloaderScreen(core, state, link) { sharedLink.value = "" }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        accept(intent)
    }

    private fun accept(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val url = Regex("https?://[^\\s<>]+").find(text)?.value
            if (url != null) {
                sharedLink.value = url
                return
            }
            @Suppress("DEPRECATION")
            val file = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (file != null) sharedCookies.value = file
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DownloaderTheme(settings: JSONObject, core: CoreRepository, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val dark = when (settings.text("theme")) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val accent = settings.text("accent").ifBlank { "system" }
    val systemAccent = accent == "system"
    val base = remember(context, configuration, dark, systemAccent) {
        if (Build.VERSION.SDK_INT >= 31 && systemAccent) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark) darkColorScheme(primary = Color(0xFFD1C2FF))
        else lightColorScheme(primary = Color(0xFF6556A6))
    }
    val colorScheme by produceState(base, base, accent, dark) {
        if (accent == "system") {
            value = base
        } else {
            val palette = core.command("palette", "color" to accent, "dark" to dark).obj("value")
            fun color(name: String, fallback: Color): Color =
                runCatching { Color(android.graphics.Color.parseColor(palette.text(name))) }.getOrDefault(fallback)
            value = base.copy(
                primary = color("primary", base.primary), onPrimary = color("on_primary", base.onPrimary),
                primaryContainer = color("primary_container", base.primaryContainer),
                onPrimaryContainer = color("on_primary_container", base.onPrimaryContainer),
                secondary = color("secondary", base.secondary), onSecondary = color("on_secondary", base.onSecondary),
                secondaryContainer = color("secondary_container", base.secondaryContainer),
                onSecondaryContainer = color("on_secondary_container", base.onSecondaryContainer),
                tertiary = color("tertiary", base.tertiary), onTertiary = color("on_tertiary", base.onTertiary),
                tertiaryContainer = color("tertiary_container", base.tertiaryContainer),
                surface = color("surface", base.surface), onSurface = color("on_surface", base.onSurface),
                surfaceVariant = color("surface_variant", base.surfaceVariant),
                onSurfaceVariant = color("on_surface_variant", base.onSurfaceVariant),
                surfaceContainer = color("surface_container", base.surfaceContainer),
                surfaceContainerLow = color("surface_container_low", base.surfaceContainerLow),
                surfaceContainerHigh = color("surface_container_high", base.surfaceContainerHigh),
                surfaceContainerHighest = color("surface_container_highest", base.surfaceContainerHighest),
                outline = color("outline", base.outline), outlineVariant = color("outline_variant", base.outlineVariant),
                error = color("error", base.error), errorContainer = color("error_container", base.errorContainer),
            )
        }
    }
    LaunchedEffect(context, dark) {
        (context as? ComponentActivity)?.let { activity ->
            WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val motion = remember { MotionScheme.expressive() }
    MaterialExpressiveTheme(colorScheme = colorScheme, motionScheme = motion, content = content)
}

private val pageIcons = listOf(R.drawable.ic_home, R.drawable.ic_downloads, R.drawable.ic_history,
    R.drawable.ic_settings, R.drawable.ic_logs)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloaderScreen(core: CoreRepository, state: JSONObject, sharedLink: String, onLinkUsed: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val ready by core.ready.collectAsState()
    val startupError by core.startupError.collectAsState()
    val error by core.error.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var direction by remember { mutableIntStateOf(0) }
    val pageStates = rememberSaveableStateHolder()
    val slide = remember(page) { Animatable(direction.toFloat()) }
    val navigate: (Int) -> Unit = { target ->
        if (target != page) {
            direction = target.compareTo(page)
            page = target
        }
    }
    LaunchedEffect(slide) {
        if (slide.value != 0f) slide.animateTo(0f, tween(150, easing = FastOutSlowInEasing))
    }
    var link by rememberSaveable { mutableStateOf("") }
    var auth by rememberSaveable { mutableStateOf(false) }
    val jobRecords = state.optJSONArray("jobs")
    val jobs = remember(jobRecords) { jobRecords?.objects().orEmpty() }
    val activeCount = remember(jobs) {
        jobs.count { job ->
            when (job.text("status")) {
                "queued", "downloading", "processing" -> true
                else -> false
            }
        }
    }
    val pageNames = listOf(tr("Главная"), tr("Загрузки"), tr("История"), tr("Настройки"), tr("Логи"))
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val requestNotificationPermission = {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(state.optBoolean("connected")) {
        if (!state.optBoolean("connected")) auth = false
    }
    LaunchedEffect(error) {
        if (error.isNotBlank()) {
            snackbar.showSnackbar(error)
            core.clearError()
        }
    }
    LaunchedEffect(sharedLink, ready) {
        if (sharedLink.isNotBlank() && ready) {
            link = sharedLink
            navigate(0)
            core.command("probe", "url" to link, "auth" to auth)
            onLinkUsed()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tablet = maxWidth >= 700.dp
        val showLabels = maxWidth >= 490.dp && LocalDensity.current.fontScale <= 1.15f
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(if (page == 0) "Zuwwiks Downloader" else pageNames[page],
                            modifier = Modifier.graphicsLayer { translationX = slide.value * 18.dp.toPx() },
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    actions = {
                        IconButton(onClick = { navigate(1) }) {
                            BadgedBox(badge = {
                                if (activeCount > 0) Badge { Text(activeCount.toString()) }
                            }) {
                                Icon(painterResource(R.drawable.ic_downloads), tr("Активные загрузки"))
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (!tablet) NavigationBar {
                    pageNames.forEachIndexed { index, label ->
                        NavigationBarItem(selected = page == index, onClick = { navigate(index) },
                            icon = { Icon(painterResource(pageIcons[index]), if (showLabels) null else label) },
                            label = if (showLabels) {{ Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }} else null)
                    }
                }
            }
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (tablet) NavigationRail {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        pageNames.forEachIndexed { index, label ->
                            NavigationRailItem(selected = page == index, onClick = { navigate(index) },
                                icon = { Icon(painterResource(pageIcons[index]), if (showLabels) null else label) },
                                label = if (showLabels) {{ Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }} else null)
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (!ready) {
                        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            if (startupError.isBlank()) {
                                CircularProgressIndicator()
                                Text(tr("Подготовка загрузчика…"))
                            } else {
                                Text(tr("Не удалось запустить загрузчик"), style = MaterialTheme.typography.titleLarge)
                                Text(startupError)
                            }
                        }
                    } else pageStates.SaveableStateProvider(page) {
                        when (page) {
                            0 -> HomePage(
                                state, jobs, link, auth, onLink = {
                                    link = it
                                    if (state.obj("probe").text("state") != "idle")
                                        scope.launch { core.command("clear_probe") }
                                }, onAuth = { auth = it },
                                analyze = { scope.launch { core.command("probe", "url" to link, "auth" to auth) } },
                                clear = { scope.launch { core.command("clear_probe") } },
                                clearRecent = { scope.launch { core.command("clear_recent") } },
                                enqueue = { options ->
                                    requestNotificationPermission()
                                    scope.launch {
                                        if (core.command("enqueue", "url" to state.obj("probe").obj("media").text("url"),
                                                "options" to options).optBoolean("ok")) {
                                            core.startBackground()
                                            navigate(1)
                                        }
                                    }
                                }
                            )
                            1, 2 -> DownloadsPage(core, jobs, page == 2)
                            3 -> SettingsPage(core, state.obj("settings"), state.optJSONArray("sources"), state.optJSONArray("accounts"))
                            4 -> LogsPage(core, state.optLong("log_revision"), state.obj("settings").text("language"))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HomePage(
    state: JSONObject, jobs: List<JSONObject>, link: String, auth: Boolean, onLink: (String) -> Unit, onAuth: (Boolean) -> Unit,
    analyze: () -> Unit, clear: () -> Unit, clearRecent: () -> Unit, enqueue: (JSONObject) -> Unit
) {
    val context = LocalContext.current
    val probe = state.obj("probe")
    val colors = MaterialTheme.colorScheme
    val recentAfter = state.obj("settings").optLong("recent_after")
    val recent = remember(jobs, recentAfter) {
        jobs.asSequence().filter { it.optLong("id") > recentAfter }.take(5).toList()
    }
    LazyColumn(contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxSize()) {
        item {
            Surface(color = colors.primaryContainer, shape = RoundedCornerShape(32.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(tr("Медиа по ссылке"), style = MaterialTheme.typography.headlineMedium,
                        color = colors.onPrimaryContainer, fontWeight = FontWeight.SemiBold)
                    Text(tr("Видео, музыка и фотографии из любимых сервисов"), color = colors.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextField(value = link, onValueChange = onLink, modifier = Modifier.weight(1f),
                            placeholder = { Text("https://…") }, singleLine = true,
                            shape = RoundedCornerShape(22.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = colors.surface, unfocusedContainerColor = colors.surface,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                        FilledTonalIconButton(onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            onLink(Regex("https?://[^\\s<>]+").find(text)?.value ?: text.trim())
                        }) { Icon(painterResource(R.drawable.ic_copy), tr("Вставить ссылку")) }
                    }
                    if (state.optBoolean("connected")) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = auth, onCheckedChange = onAuth)
                            Text(tr("С аккаунтом"), color = colors.onPrimaryContainer)
                        }
                    }
                    Button(onClick = analyze, enabled = link.isNotBlank() && probe.text("state") != "loading",
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text(if (probe.text("state") == "loading") tr("Анализ…") else tr("Анализировать"))
                    }
                }
            }
        }
        when (probe.text("state")) {
            "loading" -> item {
                Surface(shape = RoundedCornerShape(26.dp), color = colors.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LoadingIndicator()
                        Text(tr("Получаем информацию…"), Modifier.weight(1f))
                        TextButton(onClick = clear) { Text(tr("Отмена")) }
                    }
                }
            }
            "error" -> item {
                Surface(color = colors.errorContainer, shape = RoundedCornerShape(24.dp)) {
                    Text(probe.text("error"), Modifier.fillMaxWidth().padding(18.dp), color = colors.onErrorContainer)
                }
            }
            "ready" -> item {
                val media = probe.obj("media")
                key(media.text("url")) { MediaOptions(media, auth, enqueue) }
            }
        }
        if (recent.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Недавние"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = clearRecent) { Text(tr("Очистить")) }
                }
            }
            items(recent, key = { it.optLong("id") }, contentType = { "recent" }) { job ->
                Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Thumbnail(job.obj("media").text("thumbnail"), job.obj("options").text("mode"), 50.dp)
                        Column(Modifier.weight(1f)) {
                            Text(job.obj("media").text("title"), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                            Text(statusLabel(job), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaOptions(media: JSONObject, auth: Boolean, enqueue: (JSONObject) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val kind = media.text("kind")
    var mode by rememberSaveable { mutableStateOf(if (kind in listOf("audio", "image")) kind else "video") }
    var format by rememberSaveable { mutableStateOf("original") }
    var quality by rememberSaveable { mutableIntStateOf(0) }
    var imageWidth by rememberSaveable { mutableIntStateOf(0) }
    var bitrate by rememberSaveable { mutableIntStateOf(0) }
    var codec by rememberSaveable { mutableStateOf("auto") }
    var fps by rememberSaveable { mutableIntStateOf(0) }
    var subtitles by rememberSaveable { mutableStateOf(false) }
    var metadata by rememberSaveable { mutableStateOf(true) }
    var cover by rememberSaveable { mutableStateOf(mode == "audio") }
    var separateCover by rememberSaveable { mutableStateOf(false) }
    var collection by rememberSaveable { mutableStateOf(true) }
    val canSaveCover = kind != "image" && kind != "spotify" &&
        (media.text("thumbnail").isNotBlank() || media.optInt("count") > 1 || kind == "playlist")
    val audioPreviewOnly = media.optBoolean("audio_preview_only")
    val canEmbed = !media.optBoolean("gallery_video") && format !in listOf("aac", "wav", "webm")
    fun download(previewOnly: Boolean) {
        enqueue(JSONObject().put("mode", if (previewOnly) "thumbnail" else mode)
            .put("format", if (previewOnly) "original" else format).put("height", quality)
            .put("image_width", imageWidth).put("fps", fps).put("codec", codec).put("bitrate", bitrate)
            .put("subtitles", subtitles).put("metadata", metadata).put("cover", cover && canEmbed)
            .put("separate_cover", separateCover).put("playlist", collection).put("auth", auth))
    }
    val heights = media.objects("formats").map { it.optInt("height") }.filter { it > 0 }.distinct().sortedDescending()
    val available = listOf(0) + heights.ifEmpty { listOf(4320, 2160, 1440, 1080, 720, 480, 360, 240, 144) }
    val formats = when (mode) {
        "audio" -> listOf("original", "mp3", "m4a", "opus", "flac", "aac", "wav")
        "image" -> listOf("original", "jpeg", "png", "webp")
        else -> listOf("original", "mp4", "mkv", "webm")
    }
    Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(19.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) {
                val thumbnailWidth = if (LocalConfiguration.current.screenWidthDp < 350) 64.dp else 100.dp
                Thumbnail(media.text("thumbnail"), mode, thumbnailWidth, 80.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(media.text("source"), style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    Text(media.text("title"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    val detail = listOf(media.text("author"),
                        if (media.optDouble("duration", 0.0) > 0) duration(media.optDouble("duration")) else "",
                        if (media.optInt("count") > 1) tr("%1 элементов", media.optInt("count")) else "").filter { it.isNotBlank() }.joinToString(" · ")
                    if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    val streams = media.objects("formats")
                    val qualityInfo = when (kind) {
                        "image" -> streams.firstOrNull()?.let { if (it.optInt("width") > 0) "${it.optInt("width")} × ${it.optInt("height")}" else "" }.orEmpty()
                        "audio" -> streams.maxOfOrNull { it.optDouble("abr", 0.0) }?.takeIf { it > 0 }?.let { tr("До %1 kbps", it.toInt()) }.orEmpty()
                        else -> streams.maxOfOrNull { it.optInt("height") }?.takeIf { it > 0 }?.let { tr("До %1p", it) }.orEmpty()
                    }
                    if (qualityInfo.isNotBlank()) Text(qualityInfo, style = MaterialTheme.typography.labelSmall, color = colors.primary)
                }
            }
            if (kind == "spotify") {
                Text(tr("Офлайн-прослушивание музыки доступно в приложении Spotify с Premium."), color = colors.onSurfaceVariant)
                OutlinedButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(media.text("url")))) },
                    modifier = Modifier.fillMaxWidth()) { Text(tr("Открыть Spotify")) }
            } else if (audioPreviewOnly) {
                Text(tr("SoundCloud предоставляет только отрывок этого трека."), color = colors.onSurfaceVariant)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val modes = when (kind) { "image" -> listOf("image" to tr("Фото")); "audio" -> listOf("audio" to tr("Аудио")); else -> listOf("video" to tr("Видео"), "audio" to tr("Аудио")) }
                    modes.forEach { (value, label) ->
                        FilterChip(selected = mode == value, onClick = { mode = value; format = "original"; bitrate = 0; cover = value == "audio" },
                            label = { Text(label) }, modifier = Modifier.weight(1f))
                    }
                }
                ChoiceGroup {
                    Choice(tr("Формат"), formats.map { if (it == "original") tr("Оригинал") else it.uppercase() },
                        formats.indexOf(format).coerceAtLeast(0), Modifier.weight(1f)) { format = formats[it]; bitrate = 0 }
                    when (mode) {
                        "video" -> Choice(tr("Разрешение"), available.map { if (it == 0) tr("Лучшее") else "${it}p" },
                            available.indexOf(quality).coerceAtLeast(0), Modifier.weight(1f)) { quality = available[it] }
                        "audio" -> {
                            val rates = if (format in listOf("original", "flac", "wav")) listOf(0)
                                else listOf(0, 96, 128, 192, 256, 320)
                            Choice(tr("Битрейт"), rates.map { if (it == 0) tr("Исходный") else "$it kbps" },
                                rates.indexOf(bitrate).coerceAtLeast(0), Modifier.weight(1f)) { bitrate = rates[it] }
                        }
                        else -> {
                            val widths = listOf(0, 2048, 1080, 720, 480)
                            Choice(tr("Ширина"), widths.map { if (it == 0) tr("Оригинал") else "$it px" },
                                widths.indexOf(imageWidth), Modifier.weight(1f)) { imageWidth = widths[it] }
                        }
                    }
                }
                if (mode == "video") {
                    val codecs = listOf("auto", "h264", "hevc", "av1", "vp9")
                    val rates = listOf(0, 30, 60)
                    ChoiceGroup {
                        Choice(tr("Кодек"), listOf(tr("Авто"), "H.264", "H.265", "AV1", "VP9"),
                            codecs.indexOf(codec), Modifier.weight(1f)) { codec = codecs[it] }
                        Choice(tr("Частота кадров"), listOf(tr("Авто"), "30 FPS", "60 FPS"),
                            rates.indexOf(fps), Modifier.weight(1f)) { fps = rates[it] }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (mode == "video") FilterChip(selected = subtitles, onClick = { subtitles = !subtitles }, label = { Text(tr("Субтитры")) })
                    if (mode != "image") {
                        FilterChip(selected = metadata, onClick = { metadata = !metadata }, label = { Text(tr("Метаданные")) })
                        FilterChip(selected = cover, onClick = { cover = !cover }, enabled = canEmbed,
                            label = { Text(tr("Встроить обложку")) })
                    }
                    if (canSaveCover) FilterChip(selected = separateCover, onClick = { separateCover = !separateCover },
                        label = { Text(tr("Сохранить обложку отдельно")) })
                    if (media.optInt("count") > 1 || kind == "playlist") FilterChip(selected = collection, onClick = { collection = !collection }, label = { Text(tr("Весь плейлист / коллекция")) })
                }
                Button(onClick = { download(false) }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
                    Icon(painterResource(R.drawable.ic_downloads), null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Скачать"))
                }
            }
            if (canSaveCover) {
                FilledTonalButton(onClick = { download(true) }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("Скачать только обложку"))
                }
            }
        }
    }
}

@Composable
private fun ChoiceGroup(content: @Composable FlowRowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 280.dp || LocalDensity.current.fontScale > 1.25f) 1 else 2
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            maxItemsInEachRow = columns, content = content)
    }
}

@Composable
private fun Choice(label: String, values: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            FilledTonalButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Text(values.getOrElse(selected) { values.firstOrNull().orEmpty() }, modifier = Modifier.weight(1f))
                Text("⌄")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                values.forEachIndexed { index, value ->
                    DropdownMenuItem(text = { Text(value) }, onClick = { expanded = false; onSelect(index) })
                }
            }
        }
    }
}

private data class ThumbnailKey(val url: String, val pixels: Int)

private val thumbnails = object : android.util.LruCache<ThumbnailKey, ImageBitmap>(4 * 1024 * 1024) {
    override fun sizeOf(key: ThumbnailKey, value: ImageBitmap): Int = value.width * value.height * 4
}
private val thumbnailRequests = Semaphore(2)

@Composable
private fun Thumbnail(url: String, mode: String, width: Dp, height: Dp = width) {
    val pixels = with(LocalDensity.current) { maxOf(width, height, 64.dp).roundToPx().coerceAtLeast(1) }
    val key = remember(url, pixels) { ThumbnailKey(url, pixels) }
    var bitmap by remember(key) { mutableStateOf(thumbnails.get(key)) }
    LaunchedEffect(key) {
        if (bitmap == null && (url.startsWith("https://") || url.startsWith("http://"))) {
            bitmap = withContext(Dispatchers.IO) {
                thumbnailRequests.withPermit {
                    thumbnails.get(key) ?: loadThumbnail(key)?.also { thumbnails.put(key, it) }
                }
            }
        }
    }
    Box(Modifier.size(width, height).clip(RoundedCornerShape(19.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(painterResource(when (mode) { "audio" -> R.drawable.ic_audio; "image" -> R.drawable.ic_image; else -> R.drawable.ic_play }),
            null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

private fun loadThumbnail(key: ThumbnailKey): ImageBitmap? = runCatching {
    val connection = URL(key.url).openConnection() as HttpURLConnection
    connection.connectTimeout = 8000
    connection.readTimeout = 8000
    try {
        val bytes = connection.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                check(output.size() + count <= 8 * 1024 * 1024)
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > key.pixels * 2) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    } finally { connection.disconnect() }
}.getOrNull()

@Composable
private fun statusLabel(job: JSONObject): String = when (job.text("status")) {
    "queued" -> tr("В очереди")
    "downloading" -> job.obj("progress").optDouble("speed", 0.0).let { if (it > 0) tr("%1/с", bytes(it)) else tr("Загрузка") }
    "processing" -> tr("Обработка")
    "pausing" -> tr("Приостановка")
    "paused" -> tr("На паузе")
    "cancelling" -> tr("Отмена")
    "cancelled" -> tr("Отменено")
    "failed" -> tr("Ошибка")
    "completed" -> tr("Готово")
    else -> job.text("status")
}

@Composable
private fun bytes(size: Double): String {
    val units = listOf(tr("Б"), tr("КБ"), tr("МБ"), tr("ГБ"), tr("ТБ"))
    var value = size
    var index = 0
    while (value >= 1024 && index < units.lastIndex) { value /= 1024; index++ }
    return String.format(Locale.getDefault(), if (index == 0) "%.0f %s" else "%.1f %s", value, units[index])
}

private fun duration(seconds: Double): String {
    val time = seconds.toInt().coerceAtLeast(0)
    return if (time >= 3600) "%d:%02d:%02d".format(time / 3600, time / 60 % 60, time % 60)
    else "%d:%02d".format(time / 60, time % 60)
}

@Composable
private fun DownloadsPage(core: CoreRepository, jobs: List<JSONObject>, history: Boolean) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var fileJobId by rememberSaveable { mutableLongStateOf(0L) }
    val fileJob = remember(jobs, fileJobId) {
        if (fileJobId == 0L) null else jobs.firstOrNull { it.optLong("id") == fileJobId }
    }
    if (fileJob != null) FilesDialog(core, fileJob) { fileJobId = 0 }
    var deleteJob by rememberSaveable { mutableLongStateOf(0L) }
    var deletePath by rememberSaveable { mutableStateOf("") }
    if (deletePath.isNotBlank()) {
        ConfirmFileDeletion(onDismiss = { deletePath = "" }, onConfirm = {
            val id = deleteJob
            val path = deletePath
            deletePath = ""
            scope.launch { core.deleteFile(id, path) }
        })
    }

    val filtered = remember(jobs, history, query) {
        jobs.filter { job ->
            val show = when (job.text("status")) {
                "completed", "cancelled" -> history
                "failed" -> true
                else -> !history
            }
            show && (!history || job.obj("media").text("title").contains(query, ignoreCase = true))
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (history) item {
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(tr("Поиск по истории")) }, shape = RoundedCornerShape(24.dp), singleLine = true)
        }
        if (filtered.isEmpty()) item {
            Box(Modifier.fillMaxWidth().height(210.dp), contentAlignment = Alignment.Center) {
                Text(if (history) tr("История пуста") else tr("Нет активных загрузок"),
                    style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(filtered, key = { it.optLong("id") }, contentType = { it.text("status") }) { job ->
            JobCard(job, action = { action ->
                scope.launch {
                    if (core.command("control", "id" to job.optLong("id"), "action" to action).optBoolean("ok") && action == "resume")
                        core.startBackground()
                }
            }, onFiles = { fileJobId = job.optLong("id") },
                showFile = { file -> context.startActivity(core.outputStorage.showIntent(job, file)) },
                deleteFile = { file -> deleteJob = job.optLong("id"); deletePath = file.text("path") },
                copyLink = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("URL", job.obj("media").text("url")))
                }, export = { scope.launch { core.exportCompleted() } })
        }
    }
}

@Composable
private fun JobCard(job: JSONObject, action: (String) -> Unit, onFiles: () -> Unit,
    showFile: (JSONObject) -> Unit, deleteFile: (JSONObject) -> Unit, copyLink: () -> Unit, export: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val status = job.text("status")
    val active = status in listOf("queued", "downloading", "processing", "pausing", "cancelling")
    val progress = job.obj("progress")
    val total = progress.optLong("total")
    val fraction = if (total > 0) (progress.optLong("bytes").toFloat() / total).coerceIn(0f, 1f) else 0f
    val animatedFraction = animateFloatAsState(fraction, tween(240), label = "download progress")
    Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Thumbnail(job.obj("media").text("thumbnail"), job.obj("options").text("mode"), 64.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(job.obj("media").text("title"), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${job.obj("media").text("source")} · ${statusLabel(job)}",
                        color = if (status == "failed") colors.error else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
                val itemCount = progress.optInt("count")
                if (active && (total > 0 || itemCount > 1))
                    Text(if (itemCount > 1) "${progress.optInt("index")}/$itemCount" else "${(fraction * 100).toInt()}%",
                        color = colors.primary, fontWeight = FontWeight.SemiBold)
            }
            if (active || status == "paused") {
                if (total > 0) LinearProgressIndicator(progress = { animatedFraction.value }, modifier = Modifier.fillMaxWidth())
                else if (active) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (total > 0) Text(tr("%1 / %2", bytes(progress.optDouble("bytes")), bytes(total.toDouble())),
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            if (status == "failed") Text(job.text("error"), color = colors.error, style = MaterialTheme.typography.bodySmall)
            if (job.text("warning").isNotBlank()) Text(tr("Некоторые элементы плейлиста не удалось скачать"),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (status in listOf("queued", "downloading", "processing"))
                    FilledTonalButton(onClick = { action("pause") }) { Text(tr("Пауза")) }
                if (status in listOf("paused", "failed"))
                    FilledTonalButton(onClick = { action("resume") }) { Text(if (status == "failed") tr("Повторить") else tr("Продолжить")) }
                if (active || status == "paused") TextButton(onClick = { action("cancel") }, enabled = status != "cancelling") { Text(tr("Отменить")) }
                if (status == "completed") {
                    val files = job.objects("files")
                    if (files.isNotEmpty()) FilledTonalButton(onClick = onFiles) {
                        Text(if (files.size > 1) "${tr("Файлы")} · ${files.size}" else tr("Файлы"))
                    }
                    files.singleOrNull()?.let { file ->
                        if (file.text("uri").isNotBlank()) TextButton(onClick = { showFile(file) }) { Text(tr("Показать файл")) }
                        TextButton(onClick = { deleteFile(file) }) { Text(tr("Удалить файл")) }
                    }
                    if (files.any { it.text("uri").isBlank() }) FilledTonalButton(onClick = export) { Text(tr("Сохранить")) }
                }
                if (!active) TextButton(onClick = copyLink) { Text(tr("Копировать ссылку")) }
                if (!active && status in listOf("completed", "failed", "cancelled"))
                    TextButton(onClick = { action("remove") }) { Text(tr("Убрать из списка")) }
            }
        }
    }
}

@Composable
private fun FilesDialog(core: CoreRepository, job: JSONObject, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingDelete by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val files = remember(job) { job.objects("files") }
    val filtered = remember(files, query) { files.filter { it.text("name").contains(query, ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("${tr("Файлы загрузки")} · ${files.size}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (files.size > 1) OutlinedTextField(query, { query = it },
                    Modifier.fillMaxWidth(), placeholder = { Text(tr("Поиск по файлам")) }, singleLine = true)
                if (filtered.isEmpty()) Text(tr("Файлы не найдены"))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 390.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(filtered, key = { it.text("path") }) { file ->
                        val uri = file.text("uri").takeIf { it.isNotBlank() }?.let(Uri::parse)
                        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(file.text("name"), maxLines = 3, overflow = TextOverflow.Ellipsis)
                                Text("${fileType(file)} · ${bytes(file.optDouble("size", 0.0))}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (uri != null) {
                                        TextButton(onClick = {
                                            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri).apply {
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }, null))
                                        }) { Text(tr("Открыть")) }
                                        TextButton(onClick = { context.startActivity(core.outputStorage.showIntent(job, file)) }) {
                                            Text(tr("Показать файл"))
                                        }
                                        TextButton(onClick = {
                                            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                                type = context.contentResolver.getType(uri) ?: "application/octet-stream"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                clipData = ClipData.newUri(context.contentResolver, file.text("name"), uri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }, null))
                                        }) { Text(tr("Поделиться")) }
                                    } else {
                                        TextButton(onClick = { scope.launch { core.exportFile(job.optLong("id"), file.text("path")) } }) {
                                            Text(tr("Сохранить"))
                                        }
                                    }
                                    TextButton(onClick = { pendingDelete = file.text("path") }) { Text(tr("Удалить файл")) }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(tr("Закрыть")) } },
    )
    if (pendingDelete.isNotEmpty()) {
        ConfirmFileDeletion(
            onDismiss = { pendingDelete = "" },
            onConfirm = {
                val path = pendingDelete
                pendingDelete = ""
                scope.launch { core.deleteFile(job.optLong("id"), path) }
            },
            name = files.firstOrNull { it.text("path") == pendingDelete }?.text("name").orEmpty(),
        )
    }
}

@Composable
private fun fileType(file: JSONObject): String = when (file.text("kind")) {
    "video" -> tr("Видео")
    "audio" -> tr("Аудио")
    "image" -> tr("Фото")
    "thumbnail" -> tr("Обложка")
    "subtitle" -> tr("Субтитры")
    else -> tr("Файл")
}

@Composable
private fun ConfirmFileDeletion(onDismiss: () -> Unit, onConfirm: () -> Unit, name: String = "") {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Удалить файл?")) },
        text = { if (name.isNotBlank()) Text(name) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(tr("Удалить файл")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Отмена")) } },
    )
}

@Composable
private fun SettingsPage(core: CoreRepository, settings: JSONObject, sourceArray: JSONArray?, accountArray: JSONArray?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sources = remember(sourceArray) {
        (0 until (sourceArray?.length() ?: 0)).mapNotNull { index ->
            sourceArray?.optJSONArray(index)?.let { it.optString(0) to it.optString(1) }
        }
    }
    var sourceIndex by rememberSaveable { mutableIntStateOf(0) }
    var kindIndex by rememberSaveable { mutableIntStateOf(0) }
    val source = sources.getOrNull(sourceIndex - 1)?.first
    val kind = listOf("", "video", "audio", "image")[kindIndex]
    val folderKey = when {
        source != null -> "source/$source" + if (kind.isNotEmpty()) "/$kind" else ""
        kind.isNotEmpty() -> "kind/$kind"
        else -> "default"
    }
    var pendingRule by rememberSaveable { mutableStateOf("") }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && pendingRule.isNotBlank()) {
            val rule = pendingRule
            scope.launch { core.chooseFolder(rule, uri) }
        }
        pendingRule = ""
    }
    val colors = MaterialTheme.colorScheme
    val accounts = remember(accountArray) { accountArray?.objects().orEmpty() }
    var accountIndex by rememberSaveable { mutableIntStateOf(0) }
    val account = accounts.getOrNull(accountIndex)
    var pendingAccount by rememberSaveable { mutableStateOf("") }
    val cookiePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val source = pendingAccount
        pendingAccount = ""
        if (uri != null && source.isNotEmpty()) scope.launch { core.importCookies(uri, source) }
    }
    fun update(vararg values: Pair<String, Any>) {
        val objectValue = JSONObject()
        values.forEach { (key, value) -> objectValue.put(key, value) }
        scope.launch { core.command("settings", "values" to objectValue) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(15.dp)) {
        Text(tr("Внешний вид"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr("Тема"), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf("system" to tr("Система"), "light" to tr("Светлая"), "dark" to tr("Тёмная")).forEach { (key, value) ->
                        FilterChip(settings.text("theme") == key, { update("theme" to key) }, { Text(value) })
                    }
                }
                val languages = listOf("system", "en", "ru", "uk")
                Choice(tr("Язык приложения"), listOf(tr("Системный"), "English", "Русский", "Українська"),
                    languages.indexOf(settings.text("language")).coerceAtLeast(0), Modifier.fillMaxWidth()) {
                    update("language" to languages[it])
                }
                Text(tr("Monet · цветовая палитра"), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf("system" to tr("Обои"), "#6556a6" to tr("Лаванда"), "#386a58" to tr("Мята"), "#a55732" to tr("Персик"), "#3f6590" to tr("Океан")).forEach { (key, label) ->
                        FilterChip(settings.text("accent") == key, { update("accent" to key) }, { Text(label) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(colors.primary, colors.secondary, colors.tertiary, colors.primaryContainer, colors.surfaceContainerHighest).forEach {
                        Box(Modifier.size(39.dp).clip(RoundedCornerShape(15.dp)).background(it))
                    }
                }
            }
        }
        Text(tr("Загрузки"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Только Wi-Fi"), style = MaterialTheme.typography.titleMedium)
                        Text(tr("Ожидать беспроводную сеть"), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Switch(settings.optBoolean("wifi_only"), { update("wifi_only" to it) })
                }
                Choice(tr("Параллельные загрузки"), listOf("1", "2", "3"), settings.optInt("parallel", 2) - 1, Modifier.fillMaxWidth()) { update("parallel" to it + 1) }
                val rates = listOf(0, 512, 1024, 2048, 5120, 10240)
                Choice(tr("Ограничение скорости"), rates.map { if (it == 0) tr("Без ограничения") else tr("%1 КБ/с", it) },
                    rates.indexOf(settings.optInt("rate")).coerceAtLeast(0), Modifier.fillMaxWidth()) { update("rate" to rates[it]) }
                Text(tr("Папки сохранения"), style = MaterialTheme.typography.titleMedium)
                ChoiceGroup {
                    Choice(tr("Источник"), listOf(tr("Все источники")) + sources.map { it.second }, sourceIndex, Modifier.weight(1f)) { sourceIndex = it }
                    Choice(tr("Тип"), listOf(tr("Все типы"), tr("Видео"), tr("Аудио"), tr("Фото")), kindIndex, Modifier.weight(1f)) { kindIndex = it }
                }
                val folder = settings.obj("folders").text(folderKey)
                val folderLabel = if (folder.isBlank()) {
                    if (folderKey == "default") "Downloads/Zuwwiks Downloader" else tr("По общему правилу")
                } else runCatching { android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(folder)) }.getOrDefault(folder)
                Text(folderLabel, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { pendingRule = folderKey; treePicker.launch(null) }) { Text(tr("Выбрать папку")) }
                    if (folder.isNotBlank()) TextButton(onClick = {
                        scope.launch { core.command("folder", "key" to folderKey, "path" to "") }
                    }) { Text(tr("Сбросить")) }
                }
                Text(tr("Приоритет папок: источник и тип, источник, тип, общая папка."),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        Text(tr("Аккаунты"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Choice(tr("Источник"), accounts.map { it.text("label") }, accountIndex, Modifier.fillMaxWidth()) { accountIndex = it }
                val connected = account?.optBoolean("connected") == true
                Text(if (connected) tr("Сессия добавлена") else tr("Без аккаунта"),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(tr("Войдите на сайте и импортируйте cookies.txt выбранного сервиса."),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { account?.let { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it.text("url")))) } },
                    enabled = account != null, modifier = Modifier.fillMaxWidth()) { Text(tr("Открыть сайт")) }
                TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/yt-dlp/yt-dlp/wiki/Extractors#exporting-youtube-cookies"))) }) { Text(tr("Как экспортировать cookies")) }
                FilledTonalButton(onClick = {
                    pendingAccount = account?.text("id").orEmpty()
                    cookiePicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
                }, enabled = account != null, modifier = Modifier.fillMaxWidth()) { Text(tr("Импорт cookies")) }
                if (connected) TextButton(onClick = {
                    scope.launch { core.command("remove_cookies", "source" to account.text("id")) }
                }) { Text(tr("Отключить")) }
            }
        }
        Text(tr("Поддерживаемые источники"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerLow) {
            FlowRow(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sources.forEach { (_, name) ->
                    Surface(color = colors.surfaceContainerHigh, shape = RoundedCornerShape(16.dp)) {
                        Text(name, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
        }
        Text("Zuwwiks Downloader  •  ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
    }
}
