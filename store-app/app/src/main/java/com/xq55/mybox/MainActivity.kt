package com.xq55.mybox

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.app.Activity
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
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import android.view.View
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.lifecycleScope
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
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.IOException

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** Tapped before the store was allowed to install apps; they go on once it is. */
    private var held = emptyList<StoreApp>()
    /** Their package names, kept with the screen: Android 11 closes the store when this permission changes. */
    private var heldNames = emptyList<String>()
    private val installPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val apps = held
        val names = heldNames
        held = emptyList()
        heldNames = emptyList()
        when {
            !packageManager.canRequestPackageInstalls() -> Unit
            apps.isNotEmpty() -> install(apps)
            names.isNotEmpty() -> lifecycleScope.launch {
                install(StoreRepository.savedIndex(applicationContext).filter { it.packageName in names })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Installer.storeVisible = true
    }

    override fun onStop() {
        Installer.storeVisible = false
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(HELD, ArrayList(heldNames))
    }

    /** Light or dark chosen in the store wins over the phone's from the first frame. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        val night = when (Settings.look(base).value) {
            Look.LIGHT -> Configuration.UI_MODE_NIGHT_NO
            Look.DARK -> Configuration.UI_MODE_NIGHT_YES
            Look.PHONE -> return
        }
        val type = base.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        applyOverrideConfiguration(Configuration().apply { uiMode = type or night })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(openingTheme(this))
        super.onCreate(savedInstanceState)
        heldNames = savedInstanceState?.getStringArrayList(HELD).orEmpty()
        // The full name outside the launcher icon: recent apps and screen readers.
        setTitle(R.string.app_name)
        @Suppress("DEPRECATION")
        setTaskDescription(android.app.ActivityManager.TaskDescription(getString(R.string.app_name)))
        tellSystemTheLook(this)
        tellSystemTheColours(this)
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
            AppLanguage { StoreTheme { StoreScreen(onInstall = { install(listOf(it)) }, onInstallAll = ::install) } }
        }
    }

    /** Installs or updates [apps]. Without the install permission it opens its settings screen once, and goes on after it. */
    internal fun install(apps: List<StoreApp>) {
        if (!packageManager.canRequestPackageInstalls()) {
            // Ask the user (once) to allow this store to install apps.
            try {
                held = apps
                heldNames = apps.map { it.packageName }
                installPermission.launch(
                    Intent(SysSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                )
            } catch (e: ActivityNotFoundException) {
                XLog.w("store: install permission screen missing on this phone", e)
            }
            return
        }
        Installer.start(applicationContext, apps)
    }

    private companion object {
        const val HELD = "held_apps"
    }
}

/** Shows [content] in the language chosen in the app (or the phone's), with its reading direction. */
@Composable
fun AppLanguage(content: @Composable () -> Unit) {
    val base = LocalContext.current
    val lang by Settings.language(base).collectAsStateWithLifecycle()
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

/** Coming back to the store reads the list again when the one shown is older than this. */
private const val STALE_AFTER_MS = 2 * 60_000L

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StoreScreen(
    onInstall: (StoreApp) -> Unit,
    preview: List<StoreApp>? = null,
    onInstallAll: (List<StoreApp>) -> Unit = { apps -> apps.forEach(onInstall) },
    fetch: suspend (Context) -> List<StoreApp> = StoreRepository::fetchIndex,
) {
    val context = LocalContext.current
    val texts = LocalResources.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf(preview ?: emptyList()) }
    var loading by remember { mutableStateOf(preview == null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val tasks by Installer.tasks.collectAsStateWithLifecycle()
    val installEvents by Installer.installEvents.collectAsStateWithLifecycle()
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
                error = texts.getString(R.string.load_error, texts.getString(R.string.load_reason_network))
            } catch (e: JSONException) {
                XLog.w("store: index not loaded, damaged", e)
                error = texts.getString(R.string.load_error, texts.getString(R.string.load_reason_data))
            } catch (e: CancellationException) {
                throw e // the screen is gone: not an error
            } catch (e: RuntimeException) {
                XLog.w("store: index not loaded, unexpected ${e.javaClass.simpleName}", e)
                error = texts.getString(R.string.load_error, texts.getString(R.string.load_reason_data))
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

    // The page of one app, over the list. It is remembered when the screen is drawn again.
    var pageOf by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val page = pageOf.takeIf { name -> entries.isEmpty() && loading || entries.any { it.app.packageName == name } }
    BackHandler(enabled = page != null) { pageOf = null }
    // A page comes in from the end side and leaves the same way; no motion when the phone has it off.
    val move = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val end = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    AnimatedContent(
        page, Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), label = "page",
        transitionSpec = {
            val side = if (targetState != null) end else -end
            (slideInHorizontally(move) { side * it / PAGE_SLIDE } + fadeIn(fade)) togetherWith
                (slideOutHorizontally(move) { -side * it / PAGE_SLIDE } + fadeOut(fade))
        },
    ) { name ->
        if (name != null) {
            entries.find { it.app.packageName == name }?.let { AppPage(it, tasks[name], onInstall, onBack = { pageOf = null }) }
        } else StoreList(entries, tasks, apps.isEmpty(), loading, error, listState, ::reload, onInstall, onInstallAll) { pageOf = it }
    }
}

/** How far a page slides while it fades in: this part of the screen's width. */
private const val PAGE_SLIDE = 6

/** The list of apps, under the header with the ⋮ menu. [nothing]: no list was ever read. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StoreList(
    entries: List<StoreEntry>, tasks: Map<String, TaskState>, nothing: Boolean, loading: Boolean, error: String?,
    listState: LazyListState, reload: () -> Unit, onInstall: (StoreApp) -> Unit, onInstallAll: (List<StoreApp>) -> Unit,
    onDetails: (String) -> Unit,
) {
    val updates = entries.filter { it.status == AppStatus.UPDATE_AVAILABLE }
    Scaffold(
        topBar = {
            XQ55Header(title = stringResource(R.string.store_title)) {
                IconButton(onClick = { reload() }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh), tint = LocalHeaderColors.current.accent) }
                Spacer(Modifier.width(8.dp))
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.more_options), tint = LocalHeaderColors.current.accent)
                    }
                    DropdownMenuPopup(
                        expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.verticalScroll(rememberScrollState()),
                    ) {
                        // A menu is a window of its own, which starts from the phone's language again.
                        AppLanguage { SettingsMenuItems() }
                    }
                }
            }
        },
    ) { pad ->
        val pull = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = loading, onRefresh = { reload() }, modifier = Modifier.padding(pad), state = pull,
            indicator = { PullToRefreshDefaults.LoadingIndicator(pull, loading, Modifier.align(Alignment.TopCenter)) },
        ) {
            LazyColumn(
                Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                // One item that is always there: the list holds on to its first item, so whatever
                // appears here, or changes order below, stays in sight instead of above the edge.
                item(key = "top") {
                    Column(Modifier.readingWidth().heightIn(min = 1.dp)) {
                        if (updates.size > 1) {
                            Button(onClick = { onInstallAll(updates.map { it.app }) }, shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                            ) { ButtonLabel(stringResource(R.string.update_all, updates.size)) }
                        }
                        error?.let { msg ->
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                // With a saved list on screen, say so instead of a bare error.
                                Text(
                                    if (nothing) msg else stringResource(R.string.saved_list),
                                    color = if (nothing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(8.dp))
                                Button(onClick = { reload() }, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                                    ButtonLabel(stringResource(R.string.retry))
                                }
                            }
                        }
                    }
                }
                if (!loading && error == null && nothing) {
                    item { Text(stringResource(R.string.no_apps), modifier = Modifier.padding(16.dp)) }
                }
                itemsIndexed(entries, key = { _, it -> it.app.packageName }) { i, entry ->
                    AppCard(entry, tasks[entry.app.packageName], onInstall, onDetails = { onDetails(entry.app.packageName) }, i, entries.size)
                }
            }
        }
    }
}

/** The whole width of a phone; on a large screen no wider than is easy to read, in the middle. */
internal fun Modifier.readingWidth() = fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 840.dp).fillMaxWidth()

/** One app, number [index] of [count]: the list is one block, rounder at its first and last app. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppCard(entry: StoreEntry, task: TaskState?, onInstall: (StoreApp) -> Unit, onDetails: () -> Unit, index: Int, count: Int) {
    val context = LocalContext.current
    val app = entry.app
    val language = Settings.language(context).collectAsStateWithLifecycle().value
    // With large text the button goes under the words, which then have the whole width.
    val large = LocalDensity.current.fontScale >= LARGE_TEXT
    val details = stringResource(R.string.details)
    SegmentedListItem(
        onClick = onDetails,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.readingWidth().semantics { onClick(details, null) },
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(16.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(app.name, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (app.beta) {
                            Spacer(Modifier.width(8.dp))
                            Badge(stringResource(R.string.beta))
                        }
                    }
                    val about = app.about[language].orEmpty()
                    if (about.isNotBlank()) {
                        Text(about, style = MaterialTheme.typography.bodyMedium, maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis)
                    }
                    // Version and size stay on one line: numbers never break.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(versionAndSize(app), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (large) 2 else 1, softWrap = large, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                            Modifier.padding(start = 4.dp).size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (!large) {
                    Spacer(Modifier.width(8.dp))
                    ActionButton(entry, task, onInstall)
                }
            }
            if (large) {
                Spacer(Modifier.height(8.dp))
                ActionButton(entry, task, onInstall, if (entry.status == AppStatus.COMING_SOON) Modifier else Modifier.fillMaxWidth())
            }
            TaskProgress(task)
        }
    }
}

/** From this text size on, a phone is too narrow for words and a button side by side. */
private const val LARGE_TEXT = 1.5f

/** "Version 6.5 • 0.3 MB". Where it needs two lines it breaks after the dot, never inside a part. */
@Composable
internal fun versionAndSize(app: StoreApp): String {
    val version = stringResource(R.string.version, app.versionName)
        .replace(' ', '\u00A0')
    if (app.size <= 0) return version
    val size = stringResource(R.string.size_mb, String.format(java.util.Locale.ROOT, "%.1f", app.size / 1_048_576.0)).replace(' ', '\u00A0')
    return "$version\u00A0• $size"
}

/** How far the download or install is, or why it failed. */
@Composable
internal fun TaskProgress(task: TaskState?) {
    when (task) {
        is TaskState.Downloading -> LinearWavyProgressIndicator(
            progress = { task.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
        TaskState.Waiting, TaskState.Installing -> LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        is TaskState.Failed -> Text(task.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp))
        null -> Unit
    }
}

/** What can be done with an app now. [height]: one of Material's button sizes, which brings its own text, space and shapes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ActionButton(
    entry: StoreEntry, task: TaskState?, onInstall: (StoreApp) -> Unit, modifier: Modifier = Modifier, height: Dp = ButtonDefaults.MinHeight,
) {
    val context = LocalContext.current
    val shapes = ButtonDefaults.shapesFor(height)
    val space = ButtonDefaults.contentPaddingFor(height)
    val sized = modifier.heightIn(min = height)
    val label: @Composable (Int) -> Unit = { text ->
        ProvideTextStyle(ButtonDefaults.textStyleFor(height)) { ButtonLabel(stringResource(text)) }
    }
    @Composable fun Main(text: Int, onClick: () -> Unit) = Button(onClick, shapes, sized, contentPadding = space) { label(text) }
    @Composable fun Second(text: Int, enabled: Boolean = true, onClick: () -> Unit = {}) =
        OutlinedButton(onClick, shapes, sized, enabled, contentPadding = space) { label(text) }
    when {
        task is TaskState.Downloading || task == TaskState.Waiting -> Second(R.string.cancel) { Installer.cancel(entry.app.packageName) }
        task == TaskState.Installing -> Second(R.string.working, enabled = false)
        entry.status == AppStatus.COMING_SOON -> Badge(stringResource(R.string.coming_soon)) // a word, not a button: there is nothing to tap
        entry.status == AppStatus.INCOMPATIBLE -> Second(R.string.incompatible, enabled = false)
        entry.status == AppStatus.NOT_INSTALLED -> Main(R.string.install) { onInstall(entry.app) }
        entry.status == AppStatus.UPDATE_AVAILABLE -> Main(R.string.update) { onInstall(entry.app) }
        else -> Second(R.string.open) {
            context.packageManager.getLaunchIntentForPackage(entry.app.packageName)?.let(context::startActivity)
        }
    }
}

/** A word about an app: "Beta" for one still being finished, "Soon" for one that cannot be installed yet. */
@Composable
internal fun Badge(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelMediumEmphasized,
        maxLines = 1, softWrap = false,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.small)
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
    val mod = Modifier.size(size).clip(MaterialTheme.shapes.medium)
    var failed by remember(app.iconUrl) { mutableStateOf(false) }
    if (app.iconUrl != null && !failed) {
        AsyncImage(model = app.iconUrl, contentDescription = null, modifier = mod, onError = { failed = true })
    } else {
        Box(mod.background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            Text(app.name.take(1), color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.titleLargeEmphasized)
        }
    }
}

/**
 * The header: plain, in the screen's colours. With the XQ55 colours chosen it is the site's
 * black-and-gold one, as in XQ55 Website: near-black with a soft top glow,
 * the XQ55 logo as a faint gold watermark rising to the top edge, a gold thread underneath,
 * and the store's own icon beside the name, or the back arrow [onBack] on an app's page.
 * Reaches up behind the status bar.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun XQ55Header(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    val logo = ImageBitmap.imageResource(R.drawable.xq55_logo)
    val c = LocalHeaderColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(c.background)
                if (!c.brand) return@drawBehind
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
                IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = c.accent) }
            } else Box(Modifier.size(44.dp).clip(MaterialTheme.shapes.medium), contentAlignment = Alignment.Center) {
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
                        withStyle(SpanStyle(color = if (c.brand) c.goldMid else c.accent)) { append("55") }
                        append(title.substring(i + 2))
                    }
                },
                color = c.text, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            actions()
        }
    }
}

/** The ⋮ menu in three groups: updates, the look and colours, and the app language. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsMenuItems() {
    val context = LocalContext.current
    var autoUpdate by remember { mutableStateOf(Settings.autoUpdate(context)) }
    var wifiOnly by remember { mutableStateOf(Settings.wifiOnly(context)) }
    var silent by remember { mutableStateOf(Settings.silentUpdate(context)) }
    val lang by Settings.language(context).collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val look by Settings.look(context).collectAsStateWithLifecycle()
    val brand by Settings.xq55Colors(context).collectAsStateWithLifecycle()
    val icons by Settings.colorIcons(context).collectAsStateWithLifecycle()
    MenuGroup(0) {
        // Before Android 12 every update asks first, so nothing is downloaded by itself or kept silent.
        val rows = if (autoUpdate && Build.VERSION.SDK_INT >= 31) 3 else 1
        SwitchItem(stringResource(R.string.auto_update), R.drawable.ic_color_update, autoUpdate, 0, rows) { autoUpdate = it; Settings.setAutoUpdate(context, it) }
        if (rows == 3) {
            SwitchItem(stringResource(R.string.wifi_only), R.drawable.ic_color_wifi, wifiOnly, 1, rows) { wifiOnly = it; Settings.setWifiOnly(context, it) }
            SwitchItem(stringResource(R.string.silent_update), R.drawable.ic_color_bell, silent, 2, rows) { silent = it; Settings.setSilentUpdate(context, it) }
        }
    }
    MenuGroup(1) {
        MenuTitle(stringResource(R.string.appearance))
        // Before Android 12 the phone has no colours of its own to offer: the store is always in XQ55's.
        val looks = listOf(
            Triple(Look.PHONE, R.string.theme_phone, R.drawable.ic_color_device), Triple(Look.LIGHT, R.string.theme_light, R.drawable.ic_color_light),
            Triple(Look.DARK, R.string.theme_dark, R.drawable.ic_color_dark),
        )
        val rows = looks.size + if (hasPhoneColors) 2 else 1
        looks.forEachIndexed { i, (value, name, icon) ->
            ChoiceItem(stringResource(name), RowIcon.picture(icon), chosen = look == value, i, rows) { chooseLook(activity, context, value) }
        }
        if (hasPhoneColors) SwitchItem(stringResource(R.string.xq55_colors), R.drawable.ic_color_palette, brand, rows - 2, rows) {
            Settings.setXq55Colors(context, it)
            tellSystemTheColours(activity)
        }
        SwitchItem(stringResource(R.string.color_icons), R.drawable.ic_color_image, icons, rows - 1, rows) { Settings.setColorIcons(context, it) }
    }
    MenuGroup(2) {
        MenuTitle(stringResource(R.string.language))
        // Language names are written in their own language, so each is readable whatever is chosen.
        listOf(Triple("ar", "العربية", "ع"), Triple("en", "English", "A")).forEachIndexed { i, (code, label, letter) ->
            ChoiceItem(label, RowIcon.letter(letter), chosen = lang == code, i, 2) { Settings.setLanguage(context, code) }
        }
    }
}

/** Group [index] of the menu's three. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MenuGroup(index: Int, content: @Composable ColumnScope.() -> Unit) {
    if (index > 0) Spacer(Modifier.height(MenuDefaults.GroupSpacing))
    DropdownMenuGroup(shapes = MenuDefaults.groupShape(index, 3), content = content)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MenuTitle(text: String) {
    // The same edge as the rows under it.
    MenuDefaults.DropdownMenuGroupLabel(padding = PaddingValues(horizontal = 16.dp)) { Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** The icon at the start of a menu row, or null while coloured icons are off: the row is then as it was without them. */
@Composable
private fun rowIcon(icon: RowIcon, onColour: Boolean = false): (@Composable () -> Unit)? =
    if (Settings.colorIcons(LocalContext.current).collectAsStateWithLifecycle().value) {
        // The piece under a chosen row's icon is 8dp from the row's edges, and 12dp from the text.
        { Box(Modifier.padding(end = 8.dp)) { ColorIcon(icon, onColour) } }
    } else null

/** Something that is on or off, row [index] of [count] in its group. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SwitchItem(label: String, @DrawableRes icon: Int, on: Boolean, index: Int, count: Int, onChange: (Boolean) -> Unit) {
    DropdownMenuItem(
        onClick = { onChange(!on) },
        text = { Text(label) },
        shape = MenuDefaults.itemShape(index, count).shape,
        modifier = Modifier.semantics { toggleableState = ToggleableState(on) },
        leadingIcon = rowIcon(RowIcon.picture(icon)),
        trailingContent = { Checkbox(checked = on, onCheckedChange = null) }, // the whole row is tapped
    )
}

/** One of several choices. The check mark is at the end, under the checkbox, so all rows start at one edge. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChoiceItem(label: String, icon: RowIcon, chosen: Boolean, index: Int, count: Int, onClick: () -> Unit) {
    SelectableDropdownMenuItem(
        selected = chosen,
        onClick = onClick,
        text = { Text(label) },
        shapes = MenuDefaults.itemShape(index, count),
        colors = MenuDefaults.selectableItemColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedTrailingContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        leadingIcon = rowIcon(icon, chosen),
        trailingContent = {
            Box(Modifier.size(24.dp)) { if (chosen) Icon(Icons.Default.Check, null) }
        },
    )
}
