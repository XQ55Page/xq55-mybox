package com.xq55.mybox

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Patterns
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalUncontainedCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage

private const val CONTACT_PAGE = "https://xq55.com/contact/"

/** Width over height of the pictures in repo/pictures: a tall phone screen. */
private const val PICTURE_SHAPE = 540f / 1200f
private val PICTURE_HEIGHT = 320.dp

/** One app: what it does, how it looks, what it asks for and why, and a quick note about it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppPage(entry: StoreEntry, task: TaskState?, onInstall: (StoreApp) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = entry.app
    val language = Settings.language(context).collectAsStateWithLifecycle().value
    val news = app.whatsNew(language)
    val features = app.page.features.mapNotNull { it[language]?.takeIf(String::isNotBlank) }
    val pictures = app.page.pictures[language].orEmpty()
    var writing by rememberSaveable { mutableStateOf(false) }

    Scaffold(topBar = { XQ55Header(title = app.name, onBack = onBack) }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).readingWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app, 72.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.about[language].orEmpty(), style = MaterialTheme.typography.titleMediumEmphasized)
                    val facts = listOfNotNull(
                        versionAndSize(app),
                        app.releaseDay(language)?.let { stringResource(R.string.released, it) },
                        entry.installedName?.takeIf { entry.status == AppStatus.UPDATE_AVAILABLE }?.let { stringResource(R.string.installed_now, it) },
                    )
                    facts.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (app.beta) Badge(stringResource(R.string.beta))
                }
            }
            Column {
                ActionButton(entry, task, onInstall, if (entry.status == AppStatus.COMING_SOON) Modifier else Modifier.fillMaxWidth(),
                    ButtonDefaults.MediumContainerHeight)
                TaskProgress(task)
            }
            if (features.isNotEmpty()) Part(stringResource(R.string.features), R.drawable.ic_color_star) { features.forEach { Point(it) } }
            if (pictures.isNotEmpty()) Pictures(pictures)
            // A release without Arabic text shows the English one: each reads in its own direction.
            if (news.isNotEmpty()) Part(stringResource(R.string.whats_new), R.drawable.ic_color_update) { Point(news) }
            app.page.access?.let { access ->
                Part(stringResource(R.string.access), R.drawable.ic_color_privacy) {
                    if (access.isEmpty()) Point(stringResource(R.string.access_none))
                    access.forEach { Point(it[language].orEmpty()) }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                app.page.article?.let { WideButton(stringResource(R.string.article)) { openLink(context, it) } }
                WideButton(stringResource(R.string.note)) { writing = true }
            }
        }
    }
    if (writing) NoteDialog(app) { writing = false }
}

/** A titled box of short lines. */
@Composable
private fun Part(title: String, @DrawableRes icon: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PartTitle(title, icon, onCard = true)
        content()
    }
}

/** A part's title, after its icon when coloured icons are on. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PartTitle(title: String, @DrawableRes icon: Int, onCard: Boolean = false) {
    val icons by Settings.colorIcons(LocalContext.current).collectAsStateWithLifecycle()
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icons) Box(Modifier.padding(if (onCard) 4.dp else 0.dp)) { ColorIcon(RowIcon.picture(icon), onCard) }
        Text(title, Modifier.semantics { heading() }, MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}

/** Arabic reads right to left even when its first word is Latin, as in "NFC: ..."; the rest goes by its first letter. */
internal fun directionOf(text: String): TextDirection =
    if (text.any { it in '\u0600'..'\u06FF' }) TextDirection.Rtl else TextDirection.Content

@Composable
private fun Point(text: String) {
    Text(
        text, Modifier.fillMaxWidth(), MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyMedium.copy(textDirection = directionOf(text)),
    )
}

@Composable
private fun WideButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick, ButtonDefaults.shapes(), Modifier.fillMaxWidth().heightIn(min = 48.dp)) { ButtonLabel(label) }
}

/** The pictures side by side; a tapped one fills the screen until it is tapped again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Pictures(addresses: List<String>) {
    var large by rememberSaveable { mutableStateOf<String?>(null) }
    val background = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PartTitle(stringResource(R.string.pictures), R.drawable.ic_color_image)
        // The place is kept while a picture loads: nothing below it moves.
        HorizontalUncontainedCarousel(
            rememberCarouselState { addresses.size }, itemWidth = PICTURE_HEIGHT * PICTURE_SHAPE,
            modifier = Modifier.fillMaxWidth().height(PICTURE_HEIGHT), itemSpacing = 12.dp,
        ) { i ->
            AsyncImage(
                model = addresses[i], contentDescription = stringResource(R.string.picture_of, i + 1, addresses.size),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().maskClip(MaterialTheme.shapes.large).background(background).clickable { large = addresses[i] },
            )
        }
    }
    large?.let { address ->
        Dialog(onDismissRequest = { large = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            AsyncImage(
                model = address, contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().clickable { large = null }.padding(16.dp),
            )
        }
    }
}

/** A note about [app]: what is written here and the details under it are sent when Send is tapped, and nothing else. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NoteDialog(app: StoreApp, onClose: () -> Unit) {
    val state by QuickNote.state.collectAsStateWithLifecycle()
    val draft = remember(app.name) { QuickNote.open(app.name) }
    val note = rememberTextFieldState(draft?.note.orEmpty())
    val email = rememberTextFieldState(draft?.email.orEmpty())
    var wrongEmail by rememberSaveable { mutableStateOf(false) }
    val sending = state == NoteState.SENDING
    val close = { QuickNote.close(); onClose() }
    val leave = { QuickNote.leave(app.name, note.text.toString(), email.text.toString()); onClose() }
    LaunchedEffect(Unit) { QuickNote.prepare() }
    // A tap beside the dialog must not lose what was written.
    Dialog(onDismissRequest = leave, properties = DialogProperties(dismissOnClickOutside = false)) {
        // A dialog is a window of its own, which starts from the phone's language again.
        AppLanguage {
            val context = LocalContext.current
            val report = remember(app) { reportText(context, app) }
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.note), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized)
                    if (state == NoteState.SENT) {
                        Text(stringResource(R.string.note_sent), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyLarge)
                        WideButton(stringResource(R.string.close), close)
                        return@Column
                    }
                    val typed = LocalTextStyle.current.copy(textDirection = TextDirection.Content)
                    OutlinedTextField(
                        note, Modifier.fillMaxWidth(), enabled = !sending, textStyle = typed, label = { Text(stringResource(R.string.note_text)) },
                        inputTransformation = InputTransformation.maxLength(QuickNote.MAX_NOTE), lineLimits = TextFieldLineLimits.MultiLine(3, 6),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    )
                    OutlinedTextField(
                        email, Modifier.fillMaxWidth(), enabled = !sending, textStyle = typed, label = { Text(stringResource(R.string.note_email)) },
                        isError = wrongEmail, supportingText = if (wrongEmail) { { Text(stringResource(R.string.note_email_wrong)) } } else null,
                        lineLimits = TextFieldLineLimits.SingleLine, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    )
                    Text(stringResource(R.string.note_with), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        report, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(12.dp),
                        MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium,
                    )
                    val failed = state == NoteState.FAILED || state == NoteState.BUSY
                    if (failed) Text(
                        stringResource(if (state == NoteState.BUSY) R.string.note_busy else R.string.note_failed),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = {
                            val address = email.text.trim().toString()
                            wrongEmail = address.isNotEmpty() && !Patterns.EMAIL_ADDRESS.matcher(address).matches()
                            if (!wrongEmail) QuickNote.send(app.name, note.text.trim().toString(), address, report)
                        },
                        shapes = ButtonDefaults.shapes(), enabled = !sending && note.text.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { ButtonLabel(stringResource(if (sending) R.string.note_sending else R.string.note_send)) }
                    // The way that always works: the note is copied, to paste on the contact page.
                    if (failed) {
                        val title = stringResource(R.string.note)
                        WideButton(stringResource(R.string.note_copy)) {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText(title, "${note.text.trim()}\n\n$report"))
                            openLink(context, CONTACT_PAGE)
                        }
                    }
                    WideButton(stringResource(if (sending) R.string.close else R.string.cancel), close)
                }
            }
        }
    }
}

/** The app and its version on this phone, the phone's model, and the Android and store versions. Nothing else. */
internal fun reportText(context: Context, app: StoreApp): String {
    val installed = try {
        context.packageManager.getPackageInfo(app.packageName, 0).versionName
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
    val name = if (installed == null) context.getString(R.string.report_not_installed, app.name) else "${app.name} $installed"
    return listOf(
        context.getString(R.string.report_app, name),
        context.getString(R.string.report_device, "${Build.MANUFACTURER} ${Build.MODEL}"),
        context.getString(R.string.report_android, Build.VERSION.RELEASE),
        context.getString(R.string.report_store, BuildConfig.VERSION_NAME),
    ).joinToString("\n")
}

private fun openLink(context: Context, address: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        XLog.w("page: no browser on this phone", e)
        Toast.makeText(context, R.string.no_browser, Toast.LENGTH_LONG).show()
    }
}
