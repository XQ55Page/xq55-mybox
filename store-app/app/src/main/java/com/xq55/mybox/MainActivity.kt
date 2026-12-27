package com.xq55.mybox

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.app.Activity
import android.app.UiModeManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.StrictMode
import android.os.SystemClock
import android.provider.Settings as SysSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme
import android.view.View
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.Coil
import coil.ImageLoader
import coil.compose.AsyncImage
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.IOException

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** The chosen look, light or dark, picks the colours and the system bars from the first frame. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        val night = if (Settings.darkTheme(base)) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val type = base.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        applyOverrideConfiguration(Configuration().apply { uiMode = type or night })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The full name outside the launcher icon: recent apps and screen readers.
        setTitle(R.string.app_name)
        @Suppress("DEPRECATION")
        setTaskDescription(android.app.ActivityManager.TaskDescription(getString(R.string.app_name)))
        tellSystemTheTheme(this)
        if (BuildConfig.DEBUG) {
            // Debug builds only: report disk and network work on the main thread in logcat.
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build()
            )
        }
        // Icon addresses change with the icon (?v=…), so a saved icon stays good without internet.
        val app = applicationContext
        Coil.setImageLoader { ImageLoader.Builder(app).respectCacheHeaders(false).build() }
        UpdateWorker.schedule(this)
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            // Arabic or English with its reading direction, light or dark, as chosen in the ⋮ menu.
            AppLanguage { XQ55Theme { StoreScreen(onInstall = { install(listOf(it)) }, onInstallAll = ::install) } }
        }
    }

    /** Installs or updates [apps]. Without the install permission it opens its settings screen once. */
    private fun install(apps: List<StoreApp>) {
        if (!packageManager.canRequestPackageInstalls()) {
            // Ask the user (once) to allow this store to install apps.
            try {
                startActivity(
                    Intent(SysSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                )
            } catch (e: ActivityNotFoundException) {
                XLog.w("store: install permission screen missing on this phone", e)
            }
            return
        }
        apps.forEach { Installer.start(applicationContext, it) }
    }
}

/** Android 12+: the opening screen, drawn before the app starts, uses the chosen look too. */
private fun tellSystemTheTheme(context: Context) {
    if (Build.VERSION.SDK_INT < 31) return
    context.getSystemService(UiModeManager::class.java).setApplicationNightMode(
        if (Settings.darkTheme(context)) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
    )
}

/** Saves the look and redraws the store in it. Installs under way are not touched. */
private fun chooseTheme(activity: Activity?, context: Context, dark: Boolean) {
    if (Settings.darkTheme(context) == dark) return
    Settings.setDarkTheme(context, dark)
    // On Android 12+ the system redraws the screen when told; before it, ask for that here.
    if (Build.VERSION.SDK_INT >= 31) tellSystemTheTheme(context) else activity?.recreate()
}

// XQ55 colours come from res/values/colors.xml (light) and res/values-night/colors.xml (dark),
// where each background has its own text colour.

/** The header's colours, the same in both themes. */
data class HeaderColors(
    val background: Color, val text: Color, val accent: Color, val glow: Color,
    val goldLight: Color, val goldMid: Color, val goldDark: Color,
)

internal val LocalHeaderColors = staticCompositionLocalOf<HeaderColors> { error("XQ55Theme missing") }

@Composable
private fun xq55ColorScheme(dark: Boolean): ColorScheme {
    val surface = colorResource(R.color.bg_surface)
    val onSurface = colorResource(R.color.text_on_surface)
    val onSurfaceVariant = colorResource(R.color.text_on_surface_variant)
    val muted = colorResource(R.color.bg_muted)
    val elevated = colorResource(R.color.bg_elevated)
    val primary = colorResource(R.color.bg_primary)
    val onPrimary = colorResource(R.color.text_on_primary)
    val secondary = colorResource(R.color.bg_secondary)
    val onSecondary = colorResource(R.color.text_on_secondary)
    val danger = colorResource(R.color.bg_danger)
    val onDanger = colorResource(R.color.text_on_danger)
    val outline = colorResource(R.color.outline)
    val outlineVariant = colorResource(R.color.outline_variant)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary, onPrimary = onPrimary,
        primaryContainer = secondary, onPrimaryContainer = onSecondary,
        secondary = primary, onSecondary = onPrimary,
        secondaryContainer = secondary, onSecondaryContainer = onSecondary,
        tertiary = primary, onTertiary = onPrimary,
        tertiaryContainer = secondary, onTertiaryContainer = onSecondary,
        background = surface, onBackground = onSurface,
        surface = surface, onSurface = onSurface,
        surfaceVariant = muted, onSurfaceVariant = onSurfaceVariant,
        surfaceTint = primary, inverseSurface = onSurface, inverseOnSurface = surface,
        inversePrimary = secondary,
        error = danger, onError = onDanger, errorContainer = danger, onErrorContainer = onDanger,
        outline = outline, outlineVariant = outlineVariant,
        surfaceBright = elevated, surfaceDim = surface,
        surfaceContainerLowest = surface, surfaceContainerLow = elevated,
        surfaceContainer = elevated, surfaceContainerHigh = elevated,
        surfaceContainerHighest = muted,
        scrim = colorResource(R.color.bg_header),
    )
}

/** Shows [content] in the language chosen in the app (or the phone's), with its reading direction. */
@Composable
fun AppLanguage(content: @Composable () -> Unit) {
    val base = LocalContext.current
    val lang by Settings.language(base).collectAsState()
    val ctx = remember(base, lang) { Settings.localized(base, lang) }
    val conf = ctx.resources.configuration
    val dir = if (conf.layoutDirection == View.LAYOUT_DIRECTION_RTL) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(
        LocalContext provides ctx,
        LocalConfiguration provides conf,
        LocalLayoutDirection provides dir,
        content = content,
    )
}

/** XQ55 corner rule: lightly rounded, 12dp for cards, boxes and dialogs, 8dp for buttons, fields and menus. */
val CardShape = RoundedCornerShape(12.dp)
val ControlShape = RoundedCornerShape(8.dp)
val XQ55Shapes = Shapes(
    extraSmall = ControlShape, small = ControlShape,
    medium = CardShape, large = CardShape, extraLarge = CardShape,
)

@Composable
fun XQ55Theme(content: @Composable () -> Unit) {
    val header = HeaderColors(
        background = colorResource(R.color.bg_header),
        text = colorResource(R.color.text_on_header),
        accent = colorResource(R.color.accent_on_header),
        glow = colorResource(R.color.header_glow),
        goldLight = colorResource(R.color.brand_gold_light),
        goldMid = colorResource(R.color.brand_gold_mid),
        goldDark = colorResource(R.color.brand_gold_dark),
    )
    CompositionLocalProvider(LocalHeaderColors provides header) {
        MaterialTheme(colorScheme = xq55ColorScheme(isSystemInDarkTheme()), shapes = XQ55Shapes, content = content)
    }
}

/** Coming back to the store reads the list again when the one shown is older than this. */
private const val STALE_AFTER_MS = 2 * 60_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreScreen(
    onInstall: (StoreApp) -> Unit,
    preview: List<StoreApp>? = null,
    onInstallAll: (List<StoreApp>) -> Unit = { apps -> apps.forEach(onInstall) },
    fetch: suspend (Context) -> List<StoreApp> = StoreRepository::fetchIndex,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf(preview ?: emptyList()) }
    var loading by remember { mutableStateOf(preview == null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val tasks by Installer.tasks.collectAsState()
    val installEvents by Installer.installEvents.collectAsState()
    var loadJob by remember { mutableStateOf<Job?>(null) }
    var lastLoad by remember { mutableLongStateOf(0L) }

    // The order is set when a list arrives, not while apps update: cards don't jump under a finger.
    suspend fun show(loaded: List<StoreApp>) {
        apps = StoreRepository.updatesFirst(context, loaded)
    }

    /** [quiet]: refreshes behind the list, without the loading sign. */
    fun reload(quiet: Boolean = false) {
        if (loadJob?.isActive == true) return
        loadJob = scope.launch {
            loading = !quiet
            error = null
            try {
                if (apps.isEmpty()) StoreRepository.savedIndex(context).let { if (it.isNotEmpty()) show(it) }
                val fetched = fetch(context)
            Settings.newApps(context, fetched) // seen in the list: no need to tell about them later
            show(fetched)
                lastLoad = SystemClock.elapsedRealtime()
            } catch (e: IOException) {
                XLog.w("store: index not loaded, network", e)
                error = context.getString(R.string.load_error, context.getString(R.string.load_reason_network))
            } catch (e: JSONException) {
                XLog.w("store: index not loaded, damaged", e)
                error = context.getString(R.string.load_error, context.getString(R.string.load_reason_data))
            } catch (e: CancellationException) {
                throw e // the screen is gone: not an error
            } catch (e: RuntimeException) {
                XLog.w("store: index not loaded, unexpected ${e.javaClass.simpleName}", e)
                error = context.getString(R.string.load_error, context.getString(R.string.load_reason_data))
            } finally {
                loading = false
            }
        }
    }

    // Re-read installed versions when returning to the app or after an install, and the list
    // itself when it is old. Not during installs: every confirmation leaves and comes back.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshTick++
        if (preview == null) {
            scope.launch { Installer.onStoreResumed(context.applicationContext) }
            val busy = tasks.values.any { it !is TaskState.Failed }
            when {
                lastLoad == 0L -> reload()
                !busy && SystemClock.elapsedRealtime() - lastLoad > STALE_AFTER_MS -> reload(quiet = true)
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { Installer.onStorePaused() }
    // Installed versions come from the package manager, so they are read off the main thread.
    val entries by produceState(
        initialValue = if (preview != null) StoreRepository.withStatus(context, preview) else emptyList(),
        apps, refreshTick, installEvents,
    ) { value = StoreRepository.withStatusInBackground(context, apps) }
    val updates = entries.filter { it.status == AppStatus.UPDATE_AVAILABLE }

    // The page of one app, over the list. It is remembered when the screen is drawn again.
    var pageOf by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val shown = entries.find { it.app.packageName == pageOf }
    BackHandler(enabled = shown != null) { pageOf = null }
    if (shown != null) {
        AppPage(shown, tasks[shown.app.packageName], onInstall, onBack = { pageOf = null })
        return
    }

    Scaffold(
        topBar = {
            XQ55Header(title = stringResource(R.string.store_title)) {
                IconButton(onClick = { reload() }) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh), tint = LocalHeaderColors.current.accent) }
                Spacer(Modifier.width(8.dp))
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.more_options), tint = LocalHeaderColors.current.accent)
                    }
                    DropdownMenu(
                        expanded = menu, onDismissRequest = { menu = false },
                        containerColor = colorResource(R.color.bg_elevated),
                    ) {
                        // A menu is a window of its own, which starts from the phone's language again.
                        AppLanguage { SettingsMenuItems() }
                    }
                }
            }
        },
    ) { pad ->
        PullToRefreshBox(isRefreshing = loading, onRefresh = { reload() }, modifier = Modifier.padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(12.dp)) {
                // One item that is always there: the list holds on to its first item, so whatever
                // appears here, or changes order below, stays in sight instead of above the edge.
                item(key = "top") {
                    Column(Modifier.fillMaxWidth().heightIn(min = 1.dp)) {
                        if (updates.size > 1) {
                            Button(
                                onClick = { onInstallAll(updates.map { it.app }) }, shape = ControlShape,
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                            ) { ButtonLabel(stringResource(R.string.update_all, updates.size)) }
                        }
                        error?.let { msg ->
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                // With a saved list on screen, say so instead of a bare error.
                                Text(
                                    if (apps.isEmpty()) msg else stringResource(R.string.saved_list),
                                    color = if (apps.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(8.dp))
                                Button(onClick = { reload() }, shape = ControlShape, modifier = Modifier.heightIn(min = 48.dp)) {
                                    ButtonLabel(stringResource(R.string.retry))
                                }
                            }
                        }
                    }
                }
                if (!loading && error == null && apps.isEmpty()) {
                    item { Text(stringResource(R.string.no_apps), modifier = Modifier.padding(16.dp)) }
                }
                items(entries, key = { it.app.packageName }) { entry ->
                    AppCard(entry, tasks[entry.app.packageName], onInstall, onDetails = { pageOf = entry.app.packageName })
                }
            }
        }
    }
}

@Composable
fun AppCard(entry: StoreEntry, task: TaskState?, onInstall: (StoreApp) -> Unit, onDetails: () -> Unit) {
    val context = LocalContext.current
    val app = entry.app
    val language = Settings.language(context).collectAsState().value
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = CardShape,
        colors = CardDefaults.cardColors(
            containerColor = colorResource(R.color.bg_muted),
            contentColor = colorResource(R.color.text_on_muted),
        ),
    ) {
        Column(Modifier.clickable(onClickLabel = stringResource(R.string.details), onClick = onDetails).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(app.name, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (app.beta) {
                            Spacer(Modifier.width(8.dp))
                            Badge(stringResource(R.string.beta))
                        }
                    }
                    val about = app.about[language].orEmpty()
                    if (about.isNotBlank()) {
                        Text(about, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    // Version and size stay on one line: numbers never break.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(versionAndSize(app), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                            Modifier.padding(start = 4.dp).size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.width(8.dp))
                ActionButton(entry, task, onInstall)
            }
            TaskProgress(task)
        }
    }
}

/** "Version 6.5 • 0.3 MB" */
@Composable
internal fun versionAndSize(app: StoreApp): String {
    val version = stringResource(R.string.version, app.versionName)
    if (app.size <= 0) return version
    return "$version • " + stringResource(R.string.size_mb, String.format(java.util.Locale.ROOT, "%.1f", app.size / 1_048_576.0))
}

/** How far the download or install is, or why it failed. */
@Composable
internal fun TaskProgress(task: TaskState?) {
    when (task) {
        is TaskState.Downloading -> LinearProgressIndicator(
            progress = { task.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
        TaskState.Waiting, TaskState.Installing -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        is TaskState.Failed -> Text(task.message, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp))
        null -> Unit
    }
}

@Composable
internal fun ActionButton(entry: StoreEntry, task: TaskState?, onInstall: (StoreApp) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val onOpen = {
        context.packageManager.getLaunchIntentForPackage(entry.app.packageName)?.let(context::startActivity)
        Unit
    }
    when {
        task is TaskState.Downloading || task == TaskState.Waiting ->
            OutlinedButton(onClick = { Installer.cancel(entry.app.packageName) }, shape = ControlShape, modifier = modifier) { ButtonLabel(stringResource(R.string.cancel)) }
        task == TaskState.Installing -> OutlinedButton(onClick = {}, enabled = false, shape = ControlShape, modifier = modifier) { ButtonLabel(stringResource(R.string.working)) }
        entry.status == AppStatus.COMING_SOON -> Badge(stringResource(R.string.coming_soon)) // a word, not a button: there is nothing to tap
        entry.status == AppStatus.INCOMPATIBLE -> OutlinedButton(onClick = {}, enabled = false, shape = ControlShape, modifier = modifier) { ButtonLabel(stringResource(R.string.incompatible)) }
        entry.status == AppStatus.NOT_INSTALLED -> Button(onClick = { onInstall(entry.app) }, shape = ControlShape, modifier = modifier) { ButtonLabel(stringResource(R.string.install)) }
        entry.status == AppStatus.UPDATE_AVAILABLE -> Button(onClick = { onInstall(entry.app) }, shape = ControlShape, modifier = modifier) { ButtonLabel(stringResource(R.string.update)) }
        else -> OutlinedButton(onClick = onOpen, shape = ControlShape, modifier = modifier) { ButtonLabel(stringResource(R.string.open)) }
    }
}

/** A word about an app: "Beta" for one still being finished, "Soon" for one that cannot be installed yet. */
@Composable
internal fun Badge(text: String) {
    Text(
        text,
        color = colorResource(R.color.text_on_secondary), fontSize = 11.sp, fontWeight = FontWeight.Bold,
        maxLines = 1, softWrap = false,
        modifier = Modifier
            .background(colorResource(R.color.bg_secondary), ControlShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** A button's label: always one line, and it shrinks to fit instead of breaking or being cut. */
@Composable
internal fun ButtonLabel(text: String) {
    val style = LocalTextStyle.current
    BasicText(
        text, style = style.copy(color = LocalContentColor.current), maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = style.fontSize),
    )
}

@Composable
internal fun AppIcon(app: StoreApp, size: Dp = 52.dp) {
    val mod = Modifier.size(size).clip(CardShape)
    var failed by remember(app.iconUrl) { mutableStateOf(false) }
    if (app.iconUrl != null && !failed) {
        AsyncImage(model = app.iconUrl, contentDescription = null, modifier = mod, onError = { failed = true })
    } else {
        Box(mod.background(colorResource(R.color.bg_secondary)), contentAlignment = Alignment.Center) {
            Text(app.name.take(1), color = colorResource(R.color.text_on_secondary), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * The site's black-and-gold header, as in XQ55 Website: near-black with a soft top glow,
 * the XQ55 logo as a faint gold watermark rising to the top edge, a gold thread underneath,
 * and the store's own icon beside the name, or the back arrow [onBack] on an app's page.
 * Reaches up behind the status bar.
 */
@Composable
fun XQ55Header(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    val logo = ImageBitmap.imageResource(R.drawable.xq55_logo)
    val c = LocalHeaderColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(c.background)
                drawRect(
                    Brush.radialGradient(
                        0f to c.glow, 0.65f to c.background,
                        center = Offset(size.width / 2f, 0f), radius = size.width * 0.6f,
                    )
                )
                val w = 180.dp.toPx()
                val h = w * logo.height / logo.width
                clipRect {
                    drawImage(
                        logo,
                        dstOffset = IntOffset(((size.width - w) / 2f).toInt(), 4.dp.toPx().toInt()),
                        dstSize = IntSize(w.toInt(), h.toInt()),
                        alpha = 0.05f,
                        colorFilter = ColorFilter.tint(c.goldMid, BlendMode.SrcIn),
                    )
                }
                val line = 2.dp.toPx()
                drawRect(
                    Brush.horizontalGradient(
                        0f to c.goldDark.copy(alpha = 0f), 0.15f to c.goldDark, 0.5f to c.goldLight,
                        0.85f to c.goldDark, 1f to c.goldDark.copy(alpha = 0f),
                    ),
                    topLeft = Offset(0f, size.height - line), size = Size(size.width, line),
                )
            }
            .statusBarsPadding()
            .heightIn(min = 66.dp)
            .padding(start = 8.dp, end = 4.dp, bottom = 2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The store's own icon, as on the home screen: both layers are 108 units with the
            // visible part in the middle 72, so they are drawn at 108/72 of the badge and cut to it.
            if (onBack != null) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = c.accent) }
            } else Box(Modifier.size(44.dp).clip(CardShape), contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.requiredSize(66.dp))
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(66.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(
                buildAnnotatedString {
                    // XQ<b>55</b> as in the site name: off-white with a gold 55.
                    val i = title.indexOf("55")
                    if (i < 0) append(title) else {
                        append(title.substring(0, i))
                        withStyle(SpanStyle(color = c.goldMid)) { append("55") }
                        append(title.substring(i + 2))
                    }
                },
                color = c.text, fontWeight = FontWeight.Bold, fontSize = 21.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            actions()
        }
    }
}

/** The ⋮ menu: auto-update on/off, light or dark, and the app language. */
@Composable
fun SettingsMenuItems() {
    val context = LocalContext.current
    var autoUpdate by remember { mutableStateOf(Settings.autoUpdate(context)) }
    val lang by Settings.language(context).collectAsState()
    val activity = LocalActivity.current
    val dark = isSystemInDarkTheme() // the store's own look: MainActivity sets it from the choice
    DropdownMenuItem(
        text = { Text(stringResource(R.string.auto_update)) },
        onClick = { autoUpdate = !autoUpdate; Settings.setAutoUpdate(context, autoUpdate) },
        trailingIcon = {
            Checkbox(checked = autoUpdate, onCheckedChange = { autoUpdate = it; Settings.setAutoUpdate(context, it) })
        },
    )
    HorizontalDivider()
    MenuTitle(stringResource(R.string.appearance))
    ChoiceItem(stringResource(R.string.theme_light), chosen = !dark) { chooseTheme(activity, context, false) }
    ChoiceItem(stringResource(R.string.theme_dark), chosen = dark) { chooseTheme(activity, context, true) }
    HorizontalDivider()
    MenuTitle(stringResource(R.string.language))
    // Language names are written in their own language, so each is readable whatever is chosen.
    listOf("ar" to "العربية", "en" to "English").forEach { (code, label) ->
        ChoiceItem(label, chosen = lang == code) { Settings.setLanguage(context, code) }
    }
}

@Composable
private fun MenuTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/** One of several choices. The check mark is at the end, under the checkbox, so all rows start at one edge. */
@Composable
private fun ChoiceItem(label: String, chosen: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        modifier = Modifier.semantics { selected = chosen },
        trailingIcon = {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (chosen) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
            }
        },
    )
}
