package com.ankibackground.ui

import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ankibackground.audio.PrepProgress
import com.ankibackground.audio.TtsState
import com.ankibackground.data.AppSettings
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.VolumeKeyAction
import com.ankibackground.data.VolumeKeyGesture
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: AppViewModel, onBack: () -> Unit) {
    val settings = viewModel.settings.collectAsStateWithLifecycle()
    val prep = viewModel.prepProgress.collectAsStateWithLifecycle()
    val library = viewModel.library.collectAsStateWithLifecycle()
    val decks = viewModel.decks.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeDeck = remember(library) {
        derivedStateOf(structuralEqualityPolicy()) { library.value.deck }
    }
    val showActiveDeck by remember(activeDeck, decks) {
        derivedStateOf(structuralEqualityPolicy()) { activeDeck.value != null || decks.value.size > 1 }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() }
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (showActiveDeck) {
                    item(key = "active-deck") {
                        ActiveDeckSettings(viewModel, activeDeck.value, decks.value, library, prep)
                    }
                }
                item(key = "study") {
                    val deck = activeDeck.value
                    SettingsSection(
                        title = "Study",
                        summary = if (deck == null) "Review ratings" else "New cards, retention and review ratings",
                        icon = Icons.Outlined.Book,
                        contentKey = deck?.id ?: "no-deck"
                    ) {
                        if (deck != null) {
                            SettingsLabel("Deck schedule")
                            DeckStudySettings(
                                deck = deck,
                                defaultNewLimit = settings.value.dailyNewLimit,
                                onSaveStudySettings = { limit, retention ->
                                    viewModel.setStudySettings(deck.id, limit, retention)
                                }
                            )
                            SettingsDivider()
                        }
                        SettingToggle(
                            title = "Enable Hard and Easy",
                            summary = "Add two grades to the answer screen and the volume-key choices.",
                            checked = settings.value.fourRatingsEnabled,
                            onCheckedChange = viewModel::setFourRatingsEnabled
                        )
                        if (deck != null) {
                            SettingsDetails("Advanced scheduling") {
                                DeckSchedulerSettings(
                                    deck = deck,
                                    onQueueOptions = { learning, relearning, ahead, order ->
                                        viewModel.setQueueOptions(deck.id, learning, relearning, ahead, order)
                                    },
                                    onSaveWeights = { viewModel.setFsrsWeights(deck.id, it) }
                                )
                            }
                        }
                    }
                }
                item(key = "audio") {
                    SettingsSection(
                        title = "Audio",
                        summary = "Pronunciation, playback and offline audio",
                        icon = Icons.Outlined.Headphones
                    ) {
                        AudioSettings(viewModel, settings, activeDeck, library, prep)
                    }
                }
                item(key = "volume-keys") {
                    SettingsSection(
                        title = "Hardware volume keys",
                        summary = "Control a session with your phone’s buttons",
                        icon = Icons.Outlined.VolumeUp
                    ) {
                        HardwareKeySettings(viewModel, settings.value)
                    }
                }
                item(key = "backup") {
                    SettingsSection(
                        title = "Backup and restore",
                        summary = "Export or restore your study data",
                        icon = Icons.Outlined.SaveAlt
                    ) {
                        BackupControls(viewModel)
                    }
                }
                item(key = "about") {
                    SettingsSection(
                        title = "About",
                        summary = "Anki Background and the FSRS-6 scheduler",
                        icon = Icons.Outlined.Info
                    ) {
                        SettingsLabel("Scheduler · FSRS-6")
                        SettingsNote(
                            "“Remembered” maps to Good and “Forgot” maps to Again. " +
                                "Fuzzing is disabled so scheduling is deterministic."
                        )
                        SettingsNote("Implementation · io.github.open-spaced-repetition:fsrs:1.0.0")
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveDeckSettings(
    viewModel: AppViewModel,
    deck: DeckEntity?,
    decks: List<DeckEntity>,
    library: State<LibraryUi>,
    prep: State<PrepProgress>
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Outlined.Style, contentDescription = null)
                Column(Modifier.weight(1f)) {
                    Text("Active deck", style = MaterialTheme.typography.labelMedium)
                    deck?.let { Text(it.name, style = MaterialTheme.typography.titleLarge) }
                }
            }
            if (decks.size > 1) {
                val selectionEnabled by remember(library, prep) {
                    derivedStateOf(structuralEqualityPolicy()) {
                        !library.value.sessionActive && !library.value.importing && !prep.value.status.working
                    }
                }
                DeckSelector(
                    decks = decks,
                    activeDeckId = deck?.id,
                    enabled = selectionEnabled,
                    onSelect = { viewModel.selectDeck(it) }
                )
            }
        }
    }
}

@Composable
private fun AudioSettings(
    viewModel: AppViewModel,
    settings: State<AppSettings>,
    activeDeck: State<DeckEntity?>,
    library: State<LibraryUi>,
    prep: State<PrepProgress>
) {
    val audioSettings = settings.value

    SettingToggle(
        title = "Play example sentences by default",
        summary = "Applies to decks using their default playback order.",
        checked = audioSettings.playExamples,
        onCheckedChange = viewModel::setPlayExamples
    )
    SettingsDivider()
    VoiceSettings(viewModel)

    SpeechRateSetting(audioSettings.ttsRate, viewModel::setTtsRate)
    MediaVolumeSetting(audioSettings.volumePercent, viewModel::setVolumePercent)

    SettingsDivider()
    SettingsLabel("Offline audio")
    AudioPreparationControls(
        prep = prep,
        library = library,
        onPrepare = viewModel::prepareAudio,
        onPause = viewModel::pauseAudioPreparation,
        onRetryFailed = viewModel::retryFailedAudio
    )
    DeckPlaybackOrderSettings(viewModel, activeDeck, library)
    SettingsDetails("Audio storage") { AudioStorageControls(viewModel, library.value, prep.value) }
}

@Composable
private fun SpeechRateSetting(savedRate: Float, onSaveRate: (Float) -> Unit) {
    var rate by remember(savedRate) { mutableFloatStateOf(savedRate) }
    SettingsLabel("Speech rate · ${"%.2f".format(rate)}×")
    Slider(
        value = rate,
        onValueChange = { rate = it },
        onValueChangeFinished = { onSaveRate(rate) },
        modifier = Modifier.semantics { contentDescription = "Speech rate" },
        valueRange = 0.5f..2.0f,
        steps = 14
    )
}

@Composable
private fun MediaVolumeSetting(savedVolume: Int, onSaveVolume: (Int) -> Unit) {
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val maxVolume = remember(audioManager) { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
    var volume by remember(savedVolume) { mutableFloatStateOf(savedVolume.toFloat()) }
    var appliedIndex by remember(audioManager) { mutableIntStateOf(-1) }
    SettingsLabel("Media volume before session · ${volume.roundToInt()}%")
    Slider(
        value = volume,
        onValueChange = {
            volume = it
            val index = (maxVolume * (it / 100f)).toInt().coerceIn(0, maxVolume)
            if (index != appliedIndex) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
                appliedIndex = index
            }
        },
        onValueChangeFinished = {
            appliedIndex = -1
            onSaveVolume(volume.roundToInt())
        },
        modifier = Modifier.semantics { contentDescription = "Media volume before session" },
        valueRange = 0f..100f
    )
}

@Composable
private fun DeckPlaybackOrderSettings(
    viewModel: AppViewModel,
    activeDeck: State<DeckEntity?>,
    library: State<LibraryUi>
) {
    activeDeck.value?.let { deck ->
        key(deck.id) {
            val sourceLanguage by remember(viewModel, deck.id) { viewModel.observeDeckSourceLanguage(deck.id) }
                .collectAsStateWithLifecycle(null)
            if (sourceLanguage != null) {
                SettingsDetails("Deck playback order") {
                    val enabled by remember(library) {
                        derivedStateOf(structuralEqualityPolicy()) {
                            !library.value.importing && !library.value.sessionActive
                        }
                    }
                    PlaybackOrderSettings(
                        deck = deck,
                        sourceLanguage = sourceLanguage,
                        enabled = enabled,
                        onApply = { viewModel.setPlaybackOrder(deck.id, it) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceSettings(viewModel: AppViewModel) {
    val tts = viewModel.ttsState.collectAsStateWithLifecycle().value
    val voiceCheckStatus by viewModel.voiceCheckStatus.collectAsStateWithLifecycle()
    SettingsLabel("English text-to-speech")
    val checkingVoices = voiceCheckStatus == VoiceCheckStatus.Checking
    when (tts) {
        is TtsState.Ready -> {
            var expanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it && !checkingVoices }
            ) {
                OutlinedTextField(
                    value = tts.englishVoice.label,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Voice") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                    modifier = Modifier.menuAnchor().fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    tts.englishVoices.forEach { voice ->
                        DropdownMenuItem(
                            text = { Text(voice.label) },
                            onClick = {
                                viewModel.setTtsVoice(voice.name)
                                expanded = false
                            }
                        )
                    }
                }
            }
            SettingsNote("After changing the voice or speed, prepare synthesized audio again.")
            if (voiceCheckStatus == VoiceCheckStatus.Finished) {
                val count = tts.englishVoices.size
                SettingsNote(if (count == 1) "Found 1 offline English voice." else "Found $count offline English voices.")
            }
        }
        is TtsState.MissingLanguage -> if (!checkingVoices) SettingsNote(tts.message, error = true)
        is TtsState.Error -> if (!checkingVoices) SettingsNote(tts.message, error = true)
        TtsState.Initializing -> SettingsNote("Starting text-to-speech…")
    }
    OutlinedButton(onClick = viewModel::refreshTts, enabled = !checkingVoices && tts != TtsState.Initializing) {
        if (checkingVoices) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.size(8.dp))
        }
        Text(if (checkingVoices) "Checking voices…" else "Check voices")
    }
}

@Composable
private fun HardwareKeySettings(viewModel: AppViewModel, settings: AppSettings) {
    val context = LocalContext.current
    val serviceEnabled = volumeKeyServiceEnabled()
    val openAccessibilitySettings = {
        context.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
    SettingToggle(
        title = "Use volume keys during sessions",
        summary = "The accessibility service listens for button presses during study. " +
            "It leaves the volume keys available outside sessions and keeps screen content private.",
        checked = settings.sideButtonsEnabled,
        onCheckedChange = { enabled ->
            viewModel.setSideButtonsEnabled(enabled)
            if (enabled) openAccessibilitySettings()
        }
    )
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (serviceEnabled) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            contentColor = if (serviceEnabled) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Outlined.Accessibility, contentDescription = null)
            Text(
                if (serviceEnabled) "Accessibility service is enabled."
                else "Enable “Anki Background volume keys” in Android accessibility settings.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
    OutlinedButton(onClick = openAccessibilitySettings, modifier = Modifier.fillMaxWidth()) {
        Text("Open accessibility settings")
    }
    SettingsDivider()
    SettingsLabel("Button actions")
    VolumeKeyGesture.entries.forEach { gesture ->
        VolumeKeyActionMenu(gesture, settings.volumeKeys[gesture], settings.fourRatingsEnabled) { action ->
            viewModel.setVolumeKeyAction(gesture, action)
        }
    }
    SettingsNote("Button presses with the screen off depend on your phone. Test this with your phone locked.")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VolumeKeyActionMenu(
    gesture: VolumeKeyGesture,
    selected: VolumeKeyAction,
    fourRatingsEnabled: Boolean,
    onSelect: (VolumeKeyAction) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = if (!fourRatingsEnabled && (selected == VolumeKeyAction.HARD || selected == VolumeKeyAction.EASY)) {
                "${selected.label} (disabled)"
            } else {
                selected.label
            },
            onValueChange = {},
            readOnly = true,
            label = { Text(gesture.label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            VolumeKeyAction.entries.filter { action ->
                fourRatingsEnabled || (action != VolumeKeyAction.HARD && action != VolumeKeyAction.EASY)
            }.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    onClick = {
                        onSelect(action)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    summary: String,
    icon: ImageVector,
    contentKey: Any = "section",
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .disclosure(expanded) { expanded = !expanded }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.small
            ) {
                Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                SettingsNote(summary)
            }
            DisclosureIcon(expanded)
        }
        SettingsDisclosureContent(expanded, contentKey) {
            Column {
                SettingsDivider()
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun SettingsDetails(title: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column {
        SettingsDivider()
        Row(
            modifier = Modifier.fillMaxWidth()
                .disclosure(expanded) { expanded = !expanded }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            DisclosureIcon(expanded)
        }
        SettingsDisclosureContent(expanded, "details") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

@Composable
private fun SettingsDisclosureContent(expanded: Boolean, contentKey: Any, content: @Composable () -> Unit) {
    val savedContent = rememberSaveableStateHolder()
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(
            animationSpec = tween(SettingsDisclosureDurationMillis),
            expandFrom = Alignment.Top
        ),
        exit = ExitTransition.None
    ) {
        // Dispose the controls as soon as the section closes to release focus and dismiss popups.
        if (expanded) {
            savedContent.SaveableStateProvider(contentKey, content)
        }
    }
}

private const val SettingsDisclosureDurationMillis = 180

private fun Modifier.disclosure(expanded: Boolean, onClick: () -> Unit): Modifier = this
    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
    .clickable(role = Role.Button, onClick = onClick)

@Composable
private fun DisclosureIcon(expanded: Boolean) {
    val rotation = animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(SettingsDisclosureDurationMillis),
        label = "Settings disclosure"
    )
    Icon(
        imageVector = Icons.Outlined.ExpandMore,
        contentDescription = null,
        modifier = Modifier.graphicsLayer { rotationZ = rotation.value },
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun SettingToggle(title: String, summary: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsLabel(title)
            SettingsNote(summary)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SettingsLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun SettingsNote(text: String, error: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
