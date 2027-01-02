package app.rogertts.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.rogertts.BuildConfig
import app.rogertts.R
import app.rogertts.model.DownloadState
import app.rogertts.model.ModelSource
import app.rogertts.voice.Language
import app.rogertts.voice.TtsVoice
import app.rogertts.voice.VoicePack
import app.rogertts.voice.VoiceTune
import app.rogertts.voice.VoiceTuneDefaults
import app.rogertts.ui.IosFloatSliderRow
import app.rogertts.ui.Ios
import app.rogertts.ui.IosBadge
import app.rogertts.ui.IosBarButton
import app.rogertts.ui.IosButton
import app.rogertts.ui.IosButtonKind
import app.rogertts.ui.IosCard
import app.rogertts.ui.IosCheckbox
import app.rogertts.ui.IosDivider
import app.rogertts.ui.IosHint
import app.rogertts.ui.IosListItem
import app.rogertts.ui.IosPage
import app.rogertts.ui.IosPixelChart
import app.rogertts.ui.IosRadioButton
import app.rogertts.ui.IosSectionFooter
import app.rogertts.ui.IosSectionHeader
import app.rogertts.ui.IosSliderRow
import app.rogertts.ui.IosSwitchRow
import app.rogertts.ui.IosText
import app.rogertts.ui.IosTextField
import app.rogertts.ui.LocalIosColors
import app.rogertts.ui.LocalIosType
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** The pages of the settings: the main list and the one sub-page open at a time. */
private sealed interface Page {
    data object Main : Page
    data object Model : Page
    data class Voice(val language: Language) : Page
    /** The per-voice tune page (voice list's 调参 button), keyed by voice id. */
    data class VoiceTune(val voiceId: String) : Page
    data object Speech : Page
    data object Npu : Page
    data object Background : Page
    data object Audition : Page
    data object Pack : Page
    data object About : Page
    data object Log : Page
    data object Advanced : Page
}

/**
 * Keeps the open page across an activity rebuild (rotation): without it the screen jumps back to
 * the main list and the user pays for entering the voice list again.
 */
private val PageSaver = Saver<Page, String>(
    save = { p ->
        when (p) {
            Page.Main -> "main"
            Page.Model -> "model"
            is Page.Voice -> "voice:" + p.language.name
            is Page.VoiceTune -> "tune:" + p.voiceId
            Page.Speech -> "speech"
            Page.Npu -> "npu"
            Page.Background -> "background"
            Page.Audition -> "audition"
            Page.Pack -> "pack"
            Page.About -> "about"
            Page.Log -> "log"
            Page.Advanced -> "advanced"
        }
    },
    restore = { s ->
        when {
            s.startsWith("voice:") ->
                Page.Voice(Language.entries.firstOrNull { it.name == s.removePrefix("voice:") } ?: Language.ZH)
            s.startsWith("tune:") -> Page.VoiceTune(s.removePrefix("tune:"))
            s == "model" -> Page.Model
            s == "speech" -> Page.Speech
            s == "npu" -> Page.Npu
            s == "background" -> Page.Background
            s == "audition" -> Page.Audition
            s == "pack" -> Page.Pack
            s == "about" -> Page.About
            s == "log" -> Page.Log
            s == "advanced" -> Page.Advanced
            else -> Page.Main
        }
    },
)

/**
 * One row of the voice list as the UI needs it: no `java.io.File`, so the type is immutable and
 * Compose can skip rows (the store's [TtsVoice] holds two Files and can never be skipped).
 */
@Immutable
data class VoiceItem(
    val id: String,
    val label: String,
    val desc: String,
    val language: Language,
    val builtin: Boolean,
)

/** The voice page's whole input, immutable so an unrelated settings change does not redraw it. */
@Immutable
data class VoicePageData(
    val items: List<VoiceItem>,
    val preferredId: String,
) {
    val hasImported: Boolean get() = items.any { !it.builtin }
}

@Composable
fun SettingsScreen(vm: SettingsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val previewing by vm.previewing.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var page by rememberSaveable(stateSaver = PageSaver) { mutableStateOf<Page>(Page.Main) }
    var voiceSelecting by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.message) {
        state.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.clearMessage()
        }
    }
    // Debug hook for scripted testing: `am start -n app.rogertts/.MainActivity --es import_zip <path>`.
    LaunchedEffect(Unit) {
        val activity = context as? android.app.Activity
        val path = activity?.intent?.getStringExtra("import_zip")
        if (BuildConfig.DEBUG && !path.isNullOrBlank()) {
            activity.intent.removeExtra("import_zip")
            vm.importPackFile(path)
        }
    }
    BackHandler(enabled = page != Page.Main) {
        voiceSelecting = false
        page = Page.Main
    }

    when (val p = page) {
        Page.Main -> MainPage(
            state = state,
            onOpen = { page = it },
            onOpenTtsSettings = { openSystemTtsSettings(context) },
        )
        Page.Model -> IosPage(stringResource(R.string.section_model), { page = Page.Main }) {
            ModelPage(state, vm)
        }
        is Page.Voice -> {
            // Built here, not in the page: the list only changes when a voice is added, removed or
            // made default, so typing or a preview flip does not rebuild 700 items.
            val data = remember(state.voices, state.defaultZh, state.defaultEn, p.language) {
                voicePageData(state.voices, state.defaultZh, state.defaultEn, p.language)
            }
            IosPage(
                title = stringResource(if (p.language == Language.ZH) R.string.section_voice_zh else R.string.section_voice_en),
                onBack = { voiceSelecting = false; page = Page.Main },
                scrollable = false,
                action = {
                    IosBarButton(
                        text = stringResource(if (voiceSelecting) R.string.voice_select_done else R.string.voice_select),
                        onClick = { voiceSelecting = !voiceSelecting },
                        enabled = voiceSelecting || data.hasImported,
                    )
                },
            ) {
                VoicePage(
                    data, vm, voiceSelecting, { voiceSelecting = it }, previewing,
                    onTune = { page = Page.VoiceTune(it) },
                )
            }
        }
        is Page.VoiceTune -> {
            val voice = state.voices.firstOrNull { it.id == p.voiceId }
            if (voice == null) {
                // The voice was deleted while its tune page was open (rotation restored it).
                LaunchedEffect(p.voiceId) { page = Page.Main }
            } else {
                val tunes by vm.tunes.collectAsStateWithLifecycle()
                IosPage(
                    title = voice.label,
                    onBack = { page = Page.Voice(voice.language) },
                ) {
                    VoiceTunePage(voice, state, tunes[voice.id] ?: VoiceTune(), vm, previewing)
                }
            }
        }
        Page.Speech -> IosPage(stringResource(R.string.section_speech), { page = Page.Main }) {
            SpeechPage(state, vm)
        }
        Page.Npu -> IosPage(stringResource(R.string.section_npu), { page = Page.Main }) {
            NpuPage(vm)
        }
        Page.Background -> IosPage(stringResource(R.string.section_background), { page = Page.Main }) {
            BackgroundPage(state, vm)
        }
        Page.Audition -> IosPage(stringResource(R.string.section_audition), { page = Page.Main }) {
            AuditionPage(state, vm)
        }
        Page.Pack -> IosPage(stringResource(R.string.section_pack), { page = Page.Main }) {
            PackPage(state, vm)
        }
        Page.About -> IosPage(stringResource(R.string.section_about), { page = Page.Main }) {
            AboutPage()
        }
        Page.Log -> IosPage(stringResource(R.string.section_log), { page = Page.Main }) {
            LogPage(vm)
        }
        Page.Advanced -> IosPage(stringResource(R.string.section_advanced), { page = Page.Main }) {
            AdvancedPage(state, vm)
        }
    }
}

private fun voicePageData(
    voices: List<TtsVoice>,
    defaultZh: String,
    defaultEn: String,
    language: Language,
): VoicePageData {
    val items = voices.filter { it.language == language }
        .map { VoiceItem(it.id, it.label, it.desc, it.language, it.builtin) }
    val preferred = if (language == Language.ZH) defaultZh else defaultEn
    return VoicePageData(items, preferred.takeIf { id -> items.any { it.id == id } }.orEmpty())
}

private fun openSystemTtsSettings(context: android.content.Context) {
    val intent = Intent("com.android.settings.TTS_SETTINGS").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        runCatching {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

@Composable
private fun MainPage(
    state: SettingsViewModel.UiState,
    onOpen: (Page) -> Unit,
    onOpenTtsSettings: () -> Unit,
) {
    val c = LocalIosColors.current
    val zhVoice = defaultVoiceLabel(state.voices, state.defaultZh, Language.ZH)
    val enVoice = defaultVoiceLabel(state.voices, state.defaultEn, Language.EN)
    val modelText = when (val model = state.model) {
        DownloadState.Missing -> stringResource(R.string.model_missing)
        is DownloadState.Downloading -> stringResource(R.string.model_downloading, model.percent)
        DownloadState.Verifying -> stringResource(R.string.model_verifying)
        DownloadState.Ready -> stringResource(R.string.model_ready)
        DownloadState.Failed -> stringResource(R.string.model_failed)
    }
    val modelBad = state.model == DownloadState.Missing || state.model == DownloadState.Failed
    val npuText = when {
        !state.npu.supported -> stringResource(R.string.npu_unsupported)
        state.npu.failed -> stringResource(R.string.npu_failed)
        state.npu.on -> stringResource(R.string.npu_on)
        else -> stringResource(R.string.npu_off)
    }
    val npuBad = state.npu.supported && state.npu.failed
    val bgBad = !state.batteryExempt
    IosPage(stringResource(R.string.settings_title)) {
        IosSectionHeader(stringResource(R.string.main_section_engine))
        IosCard {
            IosListItem(
                title = stringResource(R.string.open_tts_settings),
                onClick = onOpenTtsSettings,
            )
            IosDivider()
            IosListItem(
                title = stringResource(R.string.section_model),
                value = modelText,
                valueColor = if (modelBad) c.danger else null,
            ) { onOpen(Page.Model) }
            IosDivider()
            IosListItem(stringResource(R.string.section_voice_zh), value = zhVoice) { onOpen(Page.Voice(Language.ZH)) }
            IosDivider()
            IosListItem(stringResource(R.string.section_voice_en), value = enVoice) { onOpen(Page.Voice(Language.EN)) }
            IosDivider()
            IosListItem(
                title = stringResource(R.string.section_speech),
                value = stringResource(R.string.speech_summary, state.speedPercent, state.pitchPercent),
            ) { onOpen(Page.Speech) }
            IosDivider()
            IosListItem(
                title = stringResource(R.string.section_npu),
                value = npuText,
                valueColor = if (npuBad) c.danger else null,
            ) { onOpen(Page.Npu) }
        }
        IosSectionFooter(stringResource(R.string.engine_hint))
        IosSectionHeader(stringResource(R.string.main_section_reading))
        IosCard {
            IosListItem(
                title = stringResource(R.string.bg_title_short),
                value = stringResource(if (state.batteryExempt) R.string.bg_badge_allowed else R.string.bg_badge_restricted),
                valueColor = if (bgBad) c.danger else null,
            ) { onOpen(Page.Background) }
            IosDivider()
            IosListItem(stringResource(R.string.section_audition), value = auditionSummary(state)) {
                onOpen(Page.Audition)
            }
            IosDivider()
            IosListItem(
                title = stringResource(R.string.section_pack),
                value = stringResource(R.string.pack_count, state.voices.size),
            ) { onOpen(Page.Pack) }
        }
        IosSectionHeader(stringResource(R.string.main_section_more))
        IosCard {
            IosListItem(title = stringResource(R.string.section_log)) { onOpen(Page.Log) }
            IosDivider()
            IosListItem(title = stringResource(R.string.section_advanced)) { onOpen(Page.Advanced) }
            IosDivider()
            IosListItem(stringResource(R.string.section_about), value = BuildConfig.VERSION_NAME) {
                onOpen(Page.About)
            }
        }
    }
}

@Composable
private fun defaultVoiceLabel(voices: List<TtsVoice>, preferred: String, language: Language): String {
    val v = voices.firstOrNull { it.id == preferred && it.language == language }
        ?: voices.firstOrNull { it.language == language }
    return v?.label ?: "—"
}

@Composable
private fun auditionSummary(state: SettingsViewModel.UiState): String {
    val custom = state.auditionZh.isNotBlank() || state.auditionEn.isNotBlank()
    return stringResource(if (custom) R.string.audition_custom else R.string.audition_default)
}

@Composable
private fun ModelPage(state: SettingsViewModel.UiState, vm: SettingsViewModel) {
    val model = state.model
    val speeds by vm.speeds.collectAsStateWithLifecycle()
    val statusText = when (model) {
        DownloadState.Missing -> stringResource(R.string.model_missing)
        is DownloadState.Downloading -> stringResource(R.string.model_downloading, model.percent)
        DownloadState.Verifying -> stringResource(R.string.model_verifying)
        DownloadState.Ready -> stringResource(R.string.model_ready)
        DownloadState.Failed -> stringResource(R.string.model_failed)
    }
    IosCard {
        IosListItem(stringResource(R.string.model_speech), value = statusText)
    }
    if (model == DownloadState.Ready) {
        Row { IosButton(stringResource(R.string.model_remeasure), { vm.measureSources() }, IosButtonKind.Default) }
    } else {
        IosSectionHeader(stringResource(R.string.model_source_title))
        IosCard {
            for (source in ModelSource.entries) {
                val speed = speeds[source]
                val sub = when {
                    speed == null -> stringResource(R.string.source_measuring)
                    speed <= 0L -> stringResource(R.string.source_no_answer)
                    else -> stringResource(R.string.source_speed, formatSpeed(speed))
                }
                IosListItem(
                    title = stringResource(source.label),
                    subtitle = sub,
                    trailing = {
                        IosButton(
                            text = stringResource(
                                if (model == DownloadState.Failed) R.string.model_retry else R.string.model_download,
                            ),
                            onClick = { vm.download(source) },
                            kind = IosButtonKind.Default,
                        )
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoicePage(
    data: VoicePageData,
    vm: SettingsViewModel,
    selecting: Boolean,
    onSelecting: (Boolean) -> Unit,
    previewing: Boolean,
    onTune: (String) -> Unit,
) {
    val items = data.items
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var confirming by remember { mutableStateOf(false) }

    // Filtering the list and intersecting the selection used to run on every recomposition; the
    // answer only changes when the query, the voices or the selection does.
    val list = remember(items, query) {
        val q = query.trim()
        if (q.isEmpty()) items else items.filter {
            it.label.contains(q, true) || it.id.contains(q, true) || it.desc.contains(q, true)
        }
    }
    val listIds = remember(list) { list.mapTo(HashSet()) { it.id } }
    val importedIds = remember(list) { list.filterTo(ArrayList()) { !it.builtin }.mapTo(HashSet()) { it.id } }
    // A hash lookup per picked id, instead of the O(picked × imported) `filter { imported.any {} }`.
    val pickedHere = remember(picked, listIds) { picked.filterTo(HashSet()) { it in listIds } }
    val allPicked = importedIds.isNotEmpty() && pickedHere.size == importedIds.size
    val chosen = data.preferredId.ifEmpty { items.firstOrNull()?.id }

    val onSelect = remember(vm) { { id: String -> vm.setVoice(id) } }
    val onPreview = remember(vm) { { id: String -> vm.preview(id) } }
    val onToggle = remember {
        { id: String ->
            confirming = false
            picked = if (id in picked) picked - id else picked + id
        }
    }

    LaunchedEffect(selecting) {
        if (!selecting) {
            picked = emptySet()
            confirming = false
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        item(key = "hint", contentType = "hint") {
            IosSectionFooter(stringResource(R.string.voice_pick_hint))
        }
        item(key = "search", contentType = "search") {
            Box(Modifier.padding(top = 10.dp)) {
                IosTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.voice_search_hint),
                )
            }
        }
        if (selecting && confirming) {
            // Deleting voices is irreversible without re-importing the pack, so ask once.
            item(key = "confirm", contentType = "confirm") {
                Box(Modifier.padding(top = 10.dp)) {
                    IosCard {
                        IosText(
                            text = stringResource(R.string.voice_delete_confirm, pickedHere.size),
                            style = LocalIosType.current.body,
                            color = LocalIosColors.current.text,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
            }
            item(key = "confirm-buttons", contentType = "confirm-buttons") {
                Box(Modifier.padding(top = 10.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IosButton(
                            text = stringResource(R.string.voice_delete_confirm_yes),
                            onClick = {
                                vm.deleteVoices(pickedHere.toList())
                                picked = emptySet()
                                onSelecting(false)
                                confirming = false
                            },
                            kind = IosButtonKind.Danger,
                        )
                        IosButton(
                            text = stringResource(R.string.voice_delete_confirm_no),
                            onClick = { confirming = false },
                            kind = IosButtonKind.Subtle,
                        )
                    }
                }
            }
        } else if (selecting) {
            item(key = "selected-count", contentType = "selected-count") {
                Box(Modifier.padding(top = 10.dp)) {
                    IosText(
                        text = stringResource(R.string.voice_selected_count, pickedHere.size),
                        style = LocalIosType.current.body,
                        color = LocalIosColors.current.textSecondary,
                    )
                }
            }
            item(key = "select-buttons", contentType = "select-buttons") {
                Box(Modifier.padding(top = 10.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IosButton(
                            text = stringResource(if (allPicked) R.string.voice_clear_all else R.string.voice_select_all),
                            onClick = { picked = if (allPicked) emptySet() else importedIds },
                            kind = IosButtonKind.Default,
                            enabled = importedIds.isNotEmpty(),
                        )
                        IosButton(
                            text = stringResource(R.string.voice_delete_selected, pickedHere.size),
                            onClick = { confirming = true },
                            kind = IosButtonKind.Danger,
                            enabled = pickedHere.isNotEmpty(),
                        )
                    }
                }
            }
        }
        if (list.isEmpty()) {
            item(key = "empty", contentType = "empty") {
                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                    IosText(
                        text = stringResource(
                            if (query.trim().isEmpty()) R.string.voice_none else R.string.voice_search_none,
                        ),
                        style = LocalIosType.current.body,
                        color = LocalIosColors.current.textSecondary,
                    )
                }
            }
        } else {
            val lastIndex = list.lastIndex
            // One lazy item per voice: only the rows on screen are composed, measured and drawn.
            // Rounding only the ends of the data keeps it looking like the single card it replaced.
            itemsIndexed(
                items = list,
                key = { _, item -> "voice:" + item.id },
                contentType = { _, _ -> if (selecting) "voice-select" else "voice" },
            ) { index, item ->
                VoiceCardItem(
                    item = item,
                    first = index == 0,
                    last = index == lastIndex,
                    selecting = selecting,
                    checked = item.id in pickedHere,
                    selected = item.id == chosen,
                    previewing = previewing,
                    onToggle = onToggle,
                    onSelect = onSelect,
                    onPreview = onPreview,
                    onTune = onTune,
                )
            }
            item(key = "pack-hint", contentType = "hint") {
                Box(Modifier.padding(top = 10.dp)) {
                    IosSectionFooter(stringResource(R.string.voice_pack_hint_short))
                }
            }
        }
    }
}

/** One row of the voice list, drawn as a segment of the card so lazy scrolling keeps the look. */
@Composable
private fun VoiceCardItem(
    item: VoiceItem,
    first: Boolean,
    last: Boolean,
    selecting: Boolean,
    checked: Boolean,
    selected: Boolean,
    previewing: Boolean,
    onToggle: (String) -> Unit,
    onSelect: (String) -> Unit,
    onPreview: (String) -> Unit,
    onTune: (String) -> Unit,
) {
    val c = LocalIosColors.current
    val shape = RoundedCornerShape(
        topStart = if (first) Ios.radiusCard else 0.dp,
        topEnd = if (first) Ios.radiusCard else 0.dp,
        bottomStart = if (last) Ios.radiusCard else 0.dp,
        bottomEnd = if (last) Ios.radiusCard else 0.dp,
    )
    val origin = stringResource(if (item.builtin) R.string.voice_builtin else R.string.voice_imported)
    Box(Modifier.padding(top = if (first) 10.dp else 0.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(c.layer),
        ) {
            if (selecting) {
                // Built-in voices are never deletable, so they get no checkbox and are not clickable.
                IosListItem(
                    title = item.label,
                    subtitle = origin,
                    titleColor = if (item.builtin) c.textTertiary else null,
                    selected = checked,
                    onClick = if (item.builtin) null else ({ onToggle(item.id) }),
                    leading = if (item.builtin) {
                        null
                    } else {
                        { IosCheckbox(checked = checked, onClick = { onToggle(item.id) }, enabled = true) }
                    },
                    trailing = {},
                )
            } else {
                IosListItem(
                    title = item.label,
                    subtitle = origin,
                    onClick = { onSelect(item.id) },
                    selected = selected,
                    leading = { IosRadioButton(selected = selected, onClick = { onSelect(item.id) }) },
                    trailing = {
                        // Two separate buttons in the row's trailing slot: tapping them must
                        // not select the voice (they consume the tap), while tapping anywhere
                        // else on the row still picks it as the default.
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IosButton(
                                text = stringResource(R.string.voice_tune),
                                onClick = { onTune(item.id) },
                                kind = IosButtonKind.Subtle,
                                compact = true,
                            )
                            IosButton(
                                text = stringResource(R.string.voice_preview),
                                onClick = { onPreview(item.id) },
                                kind = IosButtonKind.Subtle,
                                enabled = !previewing,
                                compact = true,
                            )
                        }
                    },
                )
            }
            if (!last) IosDivider(startIndent = 50.dp)
        }
    }
}

private fun fmt2(v: Float): String = String.format(Locale.US, "%.2f", v)

private fun fmt1(v: Float): String = String.format(Locale.US, "%.1f", v)

/** Snaps a slider's continuous value onto its step so the stored tune stays clean (0.75, 0.69...). */
private fun snap(v: Float, step: Float): Float = (v / step).roundToInt() * step

/**
 * The per-voice tune page: every synthesis parameter of one voice, each slider either
 * following the global setting / model default or overriding it for this voice only.
 * Edits are stored on commit (slider release, switch flip, a valid number) so "试听"
 * right below always synthesizes with exactly what the page shows.
 */
@Composable
private fun VoiceTunePage(
    voice: TtsVoice,
    state: SettingsViewModel.UiState,
    tune: VoiceTune,
    vm: SettingsViewModel,
    previewing: Boolean,
) {
    val id = voice.id
    val edit: ((VoiceTune) -> VoiceTune) -> Unit = { block -> vm.updateTune(id, block) }
    val c = LocalIosColors.current
    val hasCodes = voice.codes?.isFile == true
    // Mirrors VoiceTune.resolve: a reference override only holds when the voice has codes.
    val useReference = when (tune.mode) {
        VoicePack.MODE_REFERENCE -> hasCodes
        VoicePack.MODE_EMBEDDING -> false
        else -> voice.usesCodes
    }

    if (!tune.isEmpty()) {
        IosSectionFooter(stringResource(R.string.tune_overrides, tune.overrideCount()))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IosButton(
            text = stringResource(R.string.voice_preview),
            onClick = { vm.preview(id) },
            kind = IosButtonKind.Accent,
            enabled = !previewing,
        )
        IosButton(
            text = stringResource(R.string.tune_reset),
            onClick = { vm.clearTune(id) },
            kind = IosButtonKind.Danger,
            enabled = !tune.isEmpty(),
        )
    }

    IosSectionHeader(stringResource(R.string.tune_section_basic))
    IosCard {
        IosSliderRow(
            label = stringResource(R.string.section_speed),
            value = (tune.speedPercent ?: state.speedPercent).coerceIn(
                VoiceTuneDefaults.SPEED_MIN, VoiceTuneDefaults.SPEED_MAX,
            ),
            valueText = { v ->
                val s = stringResource(R.string.speed_value, v)
                if (tune.speedPercent == null) stringResource(R.string.tune_follow_global, s) else s
            },
            range = 50f..200f,
            onCommit = { v -> edit { it.copy(speedPercent = v) } },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.section_pitch),
            value = (tune.pitchPercent ?: state.pitchPercent).coerceIn(
                VoiceTuneDefaults.PITCH_MIN, VoiceTuneDefaults.PITCH_MAX,
            ),
            valueText = { v ->
                val s = stringResource(R.string.speed_value, v)
                if (tune.pitchPercent == null) stringResource(R.string.tune_follow_global, s) else s
            },
            range = 70f..130f,
            onCommit = { v -> edit { it.copy(pitchPercent = v) } },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.section_max_sentence),
            value = (tune.maxSentenceLength ?: state.maxSentenceLength).coerceIn(
                VoiceTuneDefaults.MAX_SENTENCE_MIN, VoiceTuneDefaults.MAX_SENTENCE_MAX,
            ),
            valueText = { v ->
                val s = stringResource(R.string.max_sentence_value, v)
                if (tune.maxSentenceLength == null) stringResource(R.string.tune_follow_global, s) else s
            },
            range = 32f..256f,
            onCommit = { v -> edit { it.copy(maxSentenceLength = v) } },
        )
        IosDivider()
        IosFloatSliderRow(
            label = stringResource(R.string.tune_cfg),
            value = (tune.cfgScale ?: voice.cfgScale).coerceIn(0f, 5f),
            valueText = { v ->
                val s = fmt2(v)
                if (tune.cfgScale == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0f..5f,
            onCommit = { v -> edit { it.copy(cfgScale = snap(v, 0.05f)) } },
        )
        IosDivider()
        Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            TuneSeedRow(
                voiceSeed = voice.seed,
                override = tune.seed,
                onValue = { value -> edit { it.copy(seed = value) } },
            )
        }
        IosDivider()
        IosListItem(
            title = stringResource(R.string.tune_mode_embedding),
            subtitle = stringResource(R.string.tune_mode_embedding_desc),
            selected = !useReference,
            leading = {
                IosRadioButton(
                    selected = !useReference,
                    onClick = { edit { it.copy(mode = VoicePack.MODE_EMBEDDING) } },
                )
            },
            trailing = {},
            onClick = { edit { it.copy(mode = VoicePack.MODE_EMBEDDING) } },
        )
        IosDivider()
        IosListItem(
            title = stringResource(R.string.tune_mode_reference),
            subtitle = stringResource(
                if (hasCodes) R.string.tune_mode_reference_desc else R.string.tune_mode_no_codes,
            ),
            titleColor = if (hasCodes) null else c.textTertiary,
            selected = useReference,
            leading = {
                IosRadioButton(
                    selected = useReference,
                    onClick = { if (hasCodes) edit { it.copy(mode = VoicePack.MODE_REFERENCE) } },
                )
            },
            trailing = {},
            onClick = if (hasCodes) ({ edit { it.copy(mode = VoicePack.MODE_REFERENCE) } }) else null,
        )
    }

    IosSectionHeader(stringResource(R.string.tune_section_sampling))
    IosCard {
        IosFloatSliderRow(
            label = stringResource(R.string.tune_temperature),
            value = (tune.temperature ?: VoiceTuneDefaults.TEMPERATURE).coerceIn(0.1f, 2f),
            valueText = { v ->
                val s = fmt2(v)
                if (tune.temperature == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0.1f..2f,
            onCommit = { v -> edit { it.copy(temperature = snap(v, 0.01f)) } },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.tune_top_k),
            value = (tune.topK ?: VoiceTuneDefaults.TOP_K).coerceIn(0, 200),
            valueText = { v ->
                val s = v.toString()
                if (tune.topK == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0f..200f,
            onCommit = { v -> edit { it.copy(topK = v) } },
        )
        IosDivider()
        IosFloatSliderRow(
            label = stringResource(R.string.tune_top_p),
            value = (tune.topP ?: VoiceTuneDefaults.TOP_P).coerceIn(0f, 1f),
            valueText = { v ->
                val s = fmt2(v)
                if (tune.topP == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0f..1f,
            onCommit = { v -> edit { it.copy(topP = snap(v, 0.01f)) } },
        )
        IosDivider()
        IosFloatSliderRow(
            label = stringResource(R.string.tune_min_p),
            value = (tune.minP ?: VoiceTuneDefaults.MIN_P).coerceIn(0f, 1f),
            valueText = { v ->
                val s = fmt2(v)
                if (tune.minP == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0f..1f,
            onCommit = { v -> edit { it.copy(minP = snap(v, 0.01f)) } },
        )
        IosDivider()
        IosFloatSliderRow(
            label = stringResource(R.string.tune_rep_penalty),
            value = (tune.repPenalty ?: VoiceTuneDefaults.REP_PENALTY).coerceIn(1f, 3f),
            valueText = { v ->
                val s = fmt2(v)
                if (tune.repPenalty == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 1f..3f,
            onCommit = { v -> edit { it.copy(repPenalty = snap(v, 0.05f)) } },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.tune_rep_window),
            value = (tune.repWindow ?: VoiceTuneDefaults.REP_WINDOW).coerceIn(0, 256),
            valueText = { v ->
                val s = v.toString()
                if (tune.repWindow == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0f..256f,
            onCommit = { v -> edit { it.copy(repWindow = v) } },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.tune_rep_codebooks),
            value = (tune.repCodebooks ?: VoiceTuneDefaults.REP_CODEBOOKS).coerceIn(0, 10),
            valueText = { v ->
                val s = v.toString()
                if (tune.repCodebooks == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0f..10f,
            onCommit = { v -> edit { it.copy(repCodebooks = v) } },
        )
        IosDivider()
        IosSwitchRow(
            title = stringResource(R.string.tune_greedy),
            desc = stringResource(R.string.tune_greedy_desc),
            checked = tune.greedy ?: VoiceTuneDefaults.GREEDY,
            onChange = { on ->
                edit { it.copy(greedy = if (on == VoiceTuneDefaults.GREEDY) null else on) }
            },
        )
    }

    IosSectionHeader(stringResource(R.string.tune_section_silence))
    IosCard {
        IosSliderRow(
            label = stringResource(R.string.tune_lead),
            value = (tune.leadFrames ?: VoiceTuneDefaults.LEAD_FRAMES).coerceIn(0, 30),
            valueText = { v ->
                val s = stringResource(R.string.tune_frames_value, v)
                if (tune.leadFrames == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0f..30f,
            onCommit = { v -> edit { it.copy(leadFrames = v) } },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.tune_tail),
            value = (tune.tailFrames ?: VoiceTuneDefaults.TAIL_FRAMES).coerceIn(0, 30),
            valueText = { v ->
                val s = stringResource(R.string.tune_frames_value, v)
                if (tune.tailFrames == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 0f..30f,
            onCommit = { v -> edit { it.copy(tailFrames = v) } },
        )
    }

    IosSectionHeader(stringResource(R.string.tune_section_loudness))
    IosCard {
        IosFloatSliderRow(
            label = stringResource(R.string.tune_loudness),
            value = (tune.loudnessLufs ?: VoiceTuneDefaults.LOUDNESS_LUFS).coerceIn(-30f, -10f),
            valueText = { v ->
                val s = stringResource(R.string.tune_lufs_value, fmt1(v))
                if (tune.loudnessLufs == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = -30f..-10f,
            onCommit = { v -> edit { it.copy(loudnessLufs = snap(v, 0.5f)) } },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.tune_fmax),
            value = (tune.fmaxHz?.roundToInt() ?: VoiceTuneDefaults.FMAX_HZ.roundToInt()).coerceIn(4000, 22000),
            valueText = { v ->
                val s = stringResource(R.string.tune_hz_value, v)
                if (tune.fmaxHz == null) stringResource(R.string.tune_follow_default, s) else s
            },
            range = 4000f..22000f,
            onCommit = { v -> edit { it.copy(fmaxHz = v.toFloat()) } },
        )
    }
    IosSectionFooter(stringResource(R.string.tune_hint))
}

/**
 * Seed-offset field. Kept as local text so "-" or an empty field can be typed; every
 * valid number is stored immediately and an empty field clears the override (the voice
 * pack's own seed applies again). Text is only cleared when the override is reset from
 * outside (恢复默认), never while the user is halfway through typing a number.
 */
@Composable
private fun TuneSeedRow(voiceSeed: Long, override: Long?, onValue: (Long?) -> Unit) {
    var text by remember { mutableStateOf(override?.toString() ?: "") }
    LaunchedEffect(override) {
        if (override == null && text.toLongOrNull() != null) text = ""
    }
    val effective = override ?: voiceSeed
    IosTextField(
        value = text,
        onValueChange = { raw ->
            val filtered = raw.filterIndexed { i, ch -> ch.isDigit() || (i == 0 && ch == '-') }.take(19)
            text = filtered
            onValue(filtered.toLongOrNull())
        },
        label = stringResource(R.string.tune_seed_label, voiceSeed),
        placeholder = effective.toString(),
    )
}

@Composable
private fun SpeechPage(state: SettingsViewModel.UiState, vm: SettingsViewModel) {
    IosCard {
        IosSliderRow(
            label = stringResource(R.string.section_speed),
            value = state.speedPercent,
            valueText = { v -> stringResource(R.string.speed_value, v) },
            range = 50f..200f,
            onCommit = { vm.setSpeed(it) },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.section_pitch),
            value = state.pitchPercent,
            valueText = { v -> stringResource(R.string.speed_value, v) },
            range = 70f..130f,
            onCommit = { vm.setPitch(it) },
        )
        IosDivider()
        IosSliderRow(
            label = stringResource(R.string.section_max_sentence),
            value = state.maxSentenceLength,
            valueText = { v -> stringResource(R.string.max_sentence_value, v) },
            range = 32f..256f,
            onCommit = { vm.setMaxSentenceLength(it) },
        )
    }
    IosSectionFooter(stringResource(R.string.desc_max_sentence))
    IosCard {
        val switches = listOf(
            Triple(
                stringResource(R.string.switch_separate_english),
                stringResource(R.string.desc_separate_english),
                state.separateEnglish,
            ) to vm::setSeparateEnglish,
            Triple(
                stringResource(R.string.switch_random_seed),
                stringResource(R.string.desc_random_seed),
                state.randomSeed,
            ) to vm::setRandomSeed,
            Triple(
                stringResource(R.string.switch_drop_brackets),
                stringResource(R.string.desc_drop_brackets),
                state.dropBrackets,
            ) to vm::setDropBrackets,
            Triple(
                stringResource(R.string.switch_strip_emoji),
                stringResource(R.string.desc_strip_emoji),
                state.stripEmoji,
            ) to vm::setStripEmoji,
            Triple(
                stringResource(R.string.switch_keep_model),
                stringResource(R.string.desc_keep_model),
                state.keepModel,
            ) to vm::setKeepModel,
        )
        switches.forEachIndexed { index, (row, setter) ->
            IosSwitchRow(title = row.first, desc = row.second, checked = row.third, onChange = setter)
            if (index != switches.lastIndex) IosDivider()
        }
    }
}

@Composable
private fun NpuPage(vm: SettingsViewModel) {
    val stats by vm.stats.collectAsStateWithLifecycle()
    val npuUtil by vm.npuUtil.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Only tick while the page is actually in front: without this the 1 Hz sampler kept reading
    // /proc with the screen off, and it now also stops when the activity is merely stopped.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                vm.tickNpuPage()
                delay(1000)
            }
        }
    }
    val npu = stats.npu
    val npuText = when {
        !npu.supported -> stringResource(R.string.npu_unsupported)
        npu.failed -> stringResource(R.string.npu_failed)
        npu.on -> stringResource(R.string.npu_on)
        else -> stringResource(R.string.npu_off)
    }
    IosCard {
        if (npu.supported) {
            IosSwitchRow(
                title = npuText,
                desc = stringResource(R.string.npu_hint),
                checked = npu.on,
                onChange = { vm.toggleNpu() },
            )
        } else {
            IosListItem(title = npuText, subtitle = stringResource(R.string.npu_hint))
        }
    }
    IosSectionHeader(stringResource(R.string.npu_dash_title))
    IosCard {
        if (npu.supported) {
            IosListItem(stringResource(R.string.npu_program, stats.program))
            IosDivider()
        }
        IosListItem(
            stringResource(
                R.string.npu_actual,
                when (stats.timing?.npu ?: stats.actual) {
                    null -> stringResource(R.string.npu_actual_none)
                    true -> "NPU"
                    false -> "CPU"
                },
            ),
        )
        val t = stats.timing
        if (t != null) {
            val total = t.backboneMs + t.codecMs
            val share = if (total > 0) t.codecMs * 100.0 / total else 0.0
            IosDivider()
            IosListItem(
                stringResource(
                    R.string.npu_timing,
                    // Locale.US: the default locale can render these digits in another script.
                    String.format(Locale.US, "%.0f", t.backboneMs),
                    String.format(Locale.US, "%.0f", t.codecMs),
                    String.format(Locale.US, "%.0f", share),
                ),
            )
        }
        IosDivider()
        IosListItem(
            stringResource(
                R.string.mem_line,
                stats.pssMb,
                String.format(Locale.US, "%.1f", stats.availMb / 1024.0),
                String.format(Locale.US, "%.1f", stats.totalMb / 1024.0),
            ),
        )
        IosDivider()
        IosListItem(stringResource(R.string.model_line, stats.modelMb))
    }
    // Live pixel-block utilization: one square-cell column per second over the last 24 s.
    IosSectionHeader(stringResource(R.string.npu_util_title))
    IosCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val last = npuUtil.lastOrNull() ?: 0f
            IosText(
                text = stringResource(R.string.npu_util_current, (last * 100).roundToInt()),
                style = LocalIosType.current.body,
                color = LocalIosColors.current.textSecondary,
            )
            IosPixelChart(npuUtil)
        }
    }
}

@Composable
private fun AdvancedPage(state: SettingsViewModel.UiState, vm: SettingsViewModel) {
    val debugText by vm.debugText.collectAsStateWithLifecycle()
    val t = LocalIosType.current
    // Hoisted: the styles are constant, and the block can be thousands of characters long.
    val debugStyle = remember(t) { t.bodySmall.copy(fontFamily = FontFamily.Monospace) }
    LaunchedEffect(Unit) { vm.refreshDebug() }
    IosCard {
        IosSwitchRow(
            title = stringResource(R.string.switch_debug_log),
            desc = stringResource(R.string.desc_debug_log),
            checked = state.debugLog,
            onChange = vm::setDebugLog,
        )
    }
    IosSectionFooter(stringResource(R.string.adv_hint))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IosButton(stringResource(R.string.adv_copy), { vm.copyDebug() })
        IosButton(stringResource(R.string.adv_refresh), { vm.refreshDebug() }, IosButtonKind.Default)
    }
    Row { IosButton(stringResource(R.string.adv_clear), { vm.clearDebug() }, IosButtonKind.Danger) }
    val c = LocalIosColors.current
    IosCard {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp)) {
                IosText(
                    text = debugText,
                    style = debugStyle,
                    color = c.text,
                )
            }
            // Soft fade on the right so a clipped line reads as scrollable, not as an overflow bug.
            Box(Modifier.matchParentSize()) {
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(24.dp)
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, c.layer))),
                )
            }
        }
    }
}

@Composable
private fun BackgroundPage(state: SettingsViewModel.UiState, vm: SettingsViewModel) {
    val context = LocalContext.current
    val c = LocalIosColors.current
    LaunchedEffect(Unit) { vm.refreshBattery() }
    DisposableEffect(Unit) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, i: android.content.Intent?) { vm.refreshBattery() }
        }
        runCatching {
            context.registerReceiver(receiver, android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    IosCard {
        IosListItem(
            title = stringResource(R.string.bg_title_short),
            subtitle = stringResource(if (state.batteryExempt) R.string.bg_exempt else R.string.bg_restricted),
            subtitleColor = if (!state.batteryExempt) c.danger else null,
            trailing = if (!state.batteryExempt) {
                { IosButton(stringResource(R.string.bg_request), { vm.requestBatteryExemption() }, IosButtonKind.Default) }
            } else {
                { IosBadge(stringResource(R.string.bg_badge_allowed)) }
            },
        )
    }
    IosSectionFooter(stringResource(R.string.bg_hint))
    IosCard {
        IosSwitchRow(
            title = stringResource(R.string.bg_keep_awake),
            desc = stringResource(R.string.bg_keep_awake_desc),
            checked = state.keepAwake,
            onChange = vm::setKeepAwake,
        )
        IosDivider()
        IosSwitchRow(
            title = stringResource(R.string.bg_notify),
            desc = stringResource(R.string.bg_notify_desc),
            checked = state.keepAliveNotification,
            onChange = vm::setKeepAliveNotification,
        )
    }
    IosSectionFooter(stringResource(R.string.bg_wakelock_hint))
}

@Composable
private fun AuditionPage(state: SettingsViewModel.UiState, vm: SettingsViewModel) {
    // The text field writes to prefs on a debounce; leaving the page must not lose the last keys.
    DisposableEffect(vm) { onDispose { vm.flushAuditionText() } }
    IosCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            IosTextField(
                value = state.auditionZh,
                onValueChange = { vm.setAuditionText(Language.ZH, it) },
                label = stringResource(R.string.audition_zh_label),
                placeholder = stringResource(R.string.audition_hint),
            )
            IosTextField(
                value = state.auditionEn,
                onValueChange = { vm.setAuditionText(Language.EN, it) },
                label = stringResource(R.string.audition_en_label),
                placeholder = stringResource(R.string.audition_hint),
            )
        }
    }
}

@Composable
private fun PackPage(state: SettingsViewModel.UiState, vm: SettingsViewModel) {
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let(vm::importPack)
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? -> uri?.let(vm::exportPack) }

    IosCard {
        IosListItem(stringResource(R.string.section_pack), value = stringResource(R.string.pack_count, state.voices.size))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IosButton(
            stringResource(R.string.pack_import),
            { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
        )
        IosButton(
            stringResource(R.string.pack_export),
            { exportLauncher.launch("roger-voices.zip") },
            IosButtonKind.Default,
        )
    }
    IosSectionFooter(stringResource(R.string.pack_hint))
    IosSectionFooter(stringResource(R.string.pack_import_hint))
}

@Composable
private fun AboutPage() {
    IosCard {
        IosListItem(stringResource(R.string.about_version, BuildConfig.VERSION_NAME))
        IosDivider()
        IosListItem(title = stringResource(R.string.app_name), subtitle = stringResource(R.string.about_desc))
    }
}

private fun formatSpeed(bytesPerSecond: Long): String {
    val mb = bytesPerSecond / 1024.0 / 1024.0
    return if (mb >= 1) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        String.format(Locale.US, "%.0f KB", bytesPerSecond / 1024.0)
    }
}

@Composable
private fun LogPage(vm: SettingsViewModel) {
    val ttsLog by vm.ttsLog.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshLog() }
    if (ttsLog.isEmpty()) {
        Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
            IosText(
                text = stringResource(R.string.log_empty),
                style = LocalIosType.current.body,
                color = LocalIosColors.current.textSecondary,
            )
        }
    } else {
        IosCard {
            ttsLog.forEachIndexed { index, line ->
                IosText(
                    text = line,
                    style = LocalIosType.current.bodySmall,
                    color = LocalIosColors.current.text,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                if (index != ttsLog.lastIndex) IosDivider()
            }
        }
        Row { IosButton(stringResource(R.string.log_clear), { vm.clearLog() }, IosButtonKind.Danger) }
    }
    IosSectionFooter(stringResource(R.string.log_hint))
}
