package com.ankibackground.ui

import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ankibackground.audio.TtsState
import com.ankibackground.data.VolumeKeyAction
import com.ankibackground.data.VolumeKeyGesture
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: AppViewModel, onBack: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val tts by viewModel.ttsState.collectAsStateWithLifecycle()
    val voiceCheckStatus by viewModel.voiceCheckStatus.collectAsStateWithLifecycle()
    val prep by viewModel.prepProgress.collectAsStateWithLifecycle()
    val library by viewModel.library.collectAsStateWithLifecycle()
    val decks by viewModel.decks.collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current

    val serviceEnabled = volumeKeyServiceEnabled()

    var rate by remember { mutableFloatStateOf(settings.ttsRate) }
    LaunchedEffect(settings.ttsRate) { rate = settings.ttsRate }
    val audioManager = remember { context.getSystemService(AudioManager::class.java) }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
    var volume by remember { mutableFloatStateOf(settings.volumePercent.toFloat()) }
    LaunchedEffect(settings.volumePercent) { volume = settings.volumePercent.toFloat() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "deck-selector") {
                if (decks.size > 1) {
                    DeckSelector(
                        decks, library.deck?.id,
                        enabled = !library.sessionActive && !library.importing && !prep.status.working,
                        onSelect = { viewModel.selectDeck(it) }
                    )
                }
            }
            library.deck?.let { deck ->
                item(key = "deck-${deck.id}") {
                    SettingsSection("Study · ${deck.name}") {
                        DeckStudySettings(
                            deck = deck,
                            defaultNewLimit = settings.dailyNewLimit,
                            onSaveStudySettings = { limit, retention ->
                                viewModel.setStudySettings(deck.id, limit, retention)
                            },
                            onQueueOptions = { l, r, a, o -> viewModel.setQueueOptions(deck.id, l, r, a, o) },
                            onSaveWeights = { viewModel.setFsrsWeights(deck.id, it) }
                        )
                        val sourceLanguage by remember(deck.id) {
                            viewModel.observeDeckSourceLanguage(deck.id)
                        }.collectAsStateWithLifecycle(null)
                        PlaybackOrderSettings(
                            deck = deck,
                            sourceLanguage = sourceLanguage,
                            enabled = !library.importing && !library.sessionActive,
                            onApply = { viewModel.setPlaybackOrder(deck.id, it) }
                        )
                    }
                }
            }
            item {
                SettingsSection("Review ratings") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Enable Hard and Easy", fontWeight = FontWeight.Medium)
                            Text(
                                "Add two grades to the answer screen and the volume-key choices.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.fourRatingsEnabled,
                            onCheckedChange = viewModel::setFourRatingsEnabled
                        )
                    }
                }
            }
            item {
                SettingsSection("Audio") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Play example sentences by default", fontWeight = FontWeight.Medium)
                            Text(
                                "Applies to decks using their default playback order.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.playExamples,
                            onCheckedChange = { viewModel.setPlayExamples(it) }
                        )
                    }

                    Text("English TTS voice", fontWeight = FontWeight.Medium)
                    val checkingVoices = voiceCheckStatus == VoiceCheckStatus.Checking
                    when (val state = tts) {
                        is TtsState.Ready -> {
                            var expanded by remember { mutableStateOf(false) }
                            ExposedDropdownMenuBox(
                                expanded = expanded,
                                onExpandedChange = { expanded = it && !checkingVoices }
                            ) {
                                OutlinedTextField(
                                    value = state.englishVoice.label,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("Voice") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded)
                                    },
                                    modifier = Modifier
                                        .menuAnchor()
                                        .fillMaxWidth()
                                )
                                ExposedDropdownMenu(
                                    expanded = expanded,
                                    onDismissRequest = { expanded = false }
                                ) {
                                    state.englishVoices.forEach { voice ->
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
                            Text(
                                "After changing the voice or speed, prepare synthesized audio again.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (voiceCheckStatus == VoiceCheckStatus.Finished) {
                                val count = state.englishVoices.size
                                Text(
                                    if (count == 1) "Found 1 offline English voice."
                                    else "Found $count offline English voices.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        is TtsState.MissingLanguage -> if (!checkingVoices) Text(
                            state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        is TtsState.Error -> if (!checkingVoices) Text(
                            state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        TtsState.Initializing -> Text(
                            "Starting text-to-speech…",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    OutlinedButton(
                        onClick = viewModel::refreshTts,
                        enabled = !checkingVoices && tts != TtsState.Initializing
                    ) {
                        if (checkingVoices) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(8.dp))
                        }
                        Text(if (checkingVoices) "Checking voices…" else "Check voices")
                    }

                    Text("Speech rate: ${"%.2f".format(rate)}×", fontWeight = FontWeight.Medium)
                    Slider(
                        value = rate,
                        onValueChange = { rate = it },
                        onValueChangeFinished = { viewModel.setTtsRate(rate) },
                        valueRange = 0.5f..2.0f,
                        steps = 14
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.VolumeUp, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text("Media volume before session: ${volume.roundToInt()}%")
                    }
                    Slider(
                        value = volume,
                        onValueChange = {
                            volume = it
                            val index = (maxVolume * (it / 100f)).toInt().coerceIn(0, maxVolume)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
                        },
                        onValueChangeFinished = {
                            viewModel.setVolumePercent(volume.roundToInt())
                        },
                        valueRange = 0f..100f
                    )
                    AudioPreparationControls(
                        prep = prep,
                        library = library,
                        onPrepare = viewModel::prepareAudio,
                        onPause = viewModel::pauseAudioPreparation,
                        onRetryFailed = viewModel::retryFailedAudio
                    )
                    AudioStorageControls(viewModel, library, prep)
                }
            }
            item {
                SettingsSection("Hardware volume keys") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Use volume keys during sessions", fontWeight = FontWeight.Medium)
                            Text(
                                "Uses a key-filtering accessibility service. It never reads screen " +
                                    "content and passes keys through outside a session.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.sideButtonsEnabled,
                            onCheckedChange = { enabled ->
                                viewModel.setSideButtonsEnabled(enabled)
                                if (enabled) {
                                    context.startActivity(
                                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            }
                        )
                    }
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (serviceEnabled) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        )
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.Accessibility, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text(
                                if (serviceEnabled) {
                                    "Accessibility service is enabled."
                                } else {
                                    "Accessibility service is disabled. Enable “Anki Background volume keys”."
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open accessibility settings")
                    }
                    VolumeKeyGesture.entries.forEach { gesture ->
                        VolumeKeyActionMenu(gesture, settings.volumeKeys[gesture], settings.fourRatingsEnabled) { action ->
                            viewModel.setVolumeKeyAction(gesture, action)
                        }
                    }
                    Text(
                        "Screen-off key delivery depends on the phone model. Verify it on the target " +
                            "device with a locked screen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                SettingsSection("Backup and restore") { BackupControls(viewModel) }
            }
            item {
                SettingsSection("About") {
                    Text("Scheduler: FSRS-6", fontWeight = FontWeight.Medium)
                    Text(
                        "Implementation: io.github.open-spaced-repetition:fsrs:1.0.0. " +
                            "“Remembered” maps to Good, “forgot” maps to Again. Fuzzing is disabled " +
                            "so scheduling is deterministic.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Anki Background · offline study",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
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
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}
