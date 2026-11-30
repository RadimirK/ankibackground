package com.ankibackground.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ankibackground.audio.PrepProgress
import com.ankibackground.audio.PrepStatus
import com.ankibackground.audio.TtsState
import com.ankibackground.importer.ImportProgress
import com.ankibackground.data.ImportStateEntity
import com.ankibackground.data.DeckEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: AppViewModel,
    onStartSession: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSessionResult: () -> Unit
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val decks by viewModel.decks.collectAsStateWithLifecycle(initialValue = emptyList())
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val prepProgress by viewModel.prepProgress.collectAsStateWithLifecycle()
    val voiceCheckStatus by viewModel.voiceCheckStatus.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importDeck(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Anki Background", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Settings")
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
            item { Spacer(Modifier.height(4.dp)) }
            if (library.hasDeck) {
                item {
                    DeckCard(
                        library = library,
                        onStartSession = onStartSession,
                        onOpenSessionResult = onOpenSessionResult
                    )
                }
                if (decks.size > 1) {
                    item {
                        DeckSelector(
                            decks, library.deck?.id,
                            enabled = !library.sessionActive && !importProgress.running && !prepProgress.status.working,
                            onSelect = { viewModel.selectDeck(it) }
                        )
                    }
                }
                item {
                    StatsRow(library)
                }
                if (!library.audioReady || prepProgress.status.working ||
                    prepProgress.status == PrepStatus.PAUSED || prepProgress.errors.isNotEmpty() ||
                    prepProgress.message != null
                ) {
                    item {
                        AudioPreparationCard(
                            library = library,
                            prep = prepProgress,
                            checkingVoices = voiceCheckStatus == VoiceCheckStatus.Checking,
                            onPrepare = viewModel::prepareAudio,
                            onPause = viewModel::pauseAudioPreparation,
                            onRetryFailed = viewModel::retryFailedAudio,
                            onRefreshTts = viewModel::refreshTts
                        )
                    }
                } else {
                    item { AudioReadyCard(library) }
                }
            }
            item(key = "deck-import") {
                ImportCard(library, importProgress, prepProgress.status.working, onPick = { picker.launch(arrayOf("*/*")) })
            }
            if (library.hasDeck) item { ControlsHintCard() }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
internal fun DeckSelector(
    decks: List<DeckEntity>,
    activeDeckId: Long?,
    enabled: Boolean,
    onSelect: (Long) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled) { Text("Switch deck") }
        DropdownMenu(expanded = enabled && expanded, onDismissRequest = { expanded = false }) {
            decks.forEach { deck ->
                DropdownMenuItem(
                    text = { Text(deck.name) },
                    enabled = deck.id != activeDeckId,
                    onClick = {
                        expanded = false
                        onSelect(deck.id)
                    }
                )
            }
        }
    }
}

@Composable
private fun DeckCard(library: LibraryUi, onStartSession: () -> Unit, onOpenSessionResult: () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                library.deck?.name ?: "Deck",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "${library.total} cards · ${library.prepared} with prepared audio",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val startEnabled = library.sessionActive || (!library.importing && library.readyToStudy > 0)
            Button(
                onClick = onStartSession,
                enabled = startEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(
                    when {
                        library.sessionActive && library.sessionPaused -> "Resume session"
                        library.sessionActive -> "Return to session"
                        library.readyToStudy > 0 -> "Start session"
                        library.remaining > 0 -> "Waiting for audio"
                        else -> "Nothing due right now"
                    },
                    style = MaterialTheme.typography.titleMedium
                )
            }
            if (!startEnabled && !library.importing && library.remaining > 0) {
                Text(
                    "A due or new card needs offline audio before you can start.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!library.sessionActive && library.remaining == 0) {
                library.nextRepeatAt?.let { Text(nextRepeatLabel(it), style = MaterialTheme.typography.bodySmall) }
            }
            if (library.sessionResultAvailable) {
                OutlinedButton(onClick = onOpenSessionResult, modifier = Modifier.fillMaxWidth()) {
                    Text("View last session")
                }
            }
        }
    }
}

@Composable
private fun StatsRow(library: LibraryUi) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile(
            title = "Reviews ready",
            value = library.preparedDue.toString(),
            subtitle = "of ${library.due}",
            modifier = Modifier.weight(1f)
        )
        StatTile(
            title = "New ready",
            value = library.preparedNewAvailable.toString(),
            subtitle = "of ${library.newAvailable} today",
            modifier = Modifier.weight(1f)
        )
        StatTile(
            title = "Audio",
            value = "${library.prepared}",
            subtitle = "of ${library.total}",
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun StatTile(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            Modifier.padding(vertical = 12.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AudioPreparationCard(
    library: LibraryUi,
    prep: PrepProgress,
    checkingVoices: Boolean,
    onPrepare: () -> Unit,
    onPause: () -> Unit,
    onRetryFailed: () -> Unit,
    onRefreshTts: () -> Unit
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.GraphicEq, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Offline audio", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                "Study uses the deck's recordings. Android text-to-speech can prepare missing English answers.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (checkingVoices) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                    Text("Checking voices…", style = MaterialTheme.typography.bodySmall)
                }
            } else when (val tts = library.tts) {
                is TtsState.MissingLanguage -> {
                    ErrorLine(tts.message)
                    OutlinedButton(onClick = onRefreshTts) { Text("Check again") }
                }
                is TtsState.Error -> {
                    ErrorLine(tts.message)
                    OutlinedButton(onClick = onRefreshTts) { Text("Check again") }
                }
                is TtsState.Ready -> {
                    Text(
                        "Voice: ${tts.englishVoice.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TtsState.Initializing -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                        Text("Starting text-to-speech…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            AudioPreparationControls(prep, library, onPrepare, onPause, onRetryFailed)
        }
    }
}

@Composable
private fun AudioReadyCard(library: LibraryUi) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Outlined.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.size(8.dp))
        Text(
            "Offline audio ready for all ${library.total} cards.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ImportCard(
    library: LibraryUi,
    progress: ImportProgress,
    preparing: Boolean,
    onPick: () -> Unit
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                if (library.hasDeck) "Deck file" else "Study with the screen off",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                if (library.hasDeck) "Re-import the deck to update its text and audio and keep your review history."
                else "Choose a DE1K or MvJ Kaishi .apkg file to import cards and recordings.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (progress.running) {
                val fraction = progress.fraction
                if (fraction == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
                Text(
                    progress.message ?: "Importing…",
                    style = MaterialTheme.typography.bodySmall
                )
            } else if (progress.error != null) {
                ErrorLine(progress.error)
            } else if (progress.message != null) {
                Text(progress.message, style = MaterialTheme.typography.bodySmall)
            } else {
                val state = library.importState
                if (state != null) {
                    ImportStatus(state)
                }
            }
            OutlinedButton(
                onClick = onPick,
                enabled = !progress.running && !library.sessionActive && !preparing,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.FileOpen, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(if (library.hasDeck) "Choose another .apkg" else "Choose .apkg file")
            }
            if (library.sessionActive) {
                Text(
                    "Finish or dismiss the current session before importing another archive.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (preparing) {
                Text("Pause audio preparation to import another deck.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ImportStatus(state: ImportStateEntity) {
    when (state.status) {
        "DONE" -> Text(
            state.message ?: "Import complete",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
        "FAILED" -> ErrorLine(state.message ?: "Import failed")
        "RUNNING" -> Text(
            "Import was interrupted. Choose the file again to continue.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun ControlsHintCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.VolumeUp, contentDescription = null)
            Spacer(Modifier.size(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Physical keys", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Question: ↑ reveals the answer. Answer: ↑ = Good, ↓ = Again. " +
                        "A held key is treated as one press. Keys work with the screen off only " +
                        "after enabling the accessibility service in Settings.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun ErrorLine(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            Icons.Outlined.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.size(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
}
