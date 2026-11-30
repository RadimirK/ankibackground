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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ankibackground.audio.PrepProgress
import com.ankibackground.audio.TtsState
import com.ankibackground.data.ImportStateEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: AppViewModel,
    onStartSession: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val prepProgress by viewModel.prepProgress.collectAsStateWithLifecycle()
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
            if (!library.hasDeck) {
                item { WelcomeCard(onPick = { picker.launch(arrayOf("*/*")) }) }
            } else {
                item {
                    DeckCard(
                        library = library,
                        onStartSession = onStartSession
                    )
                }
                item {
                    StatsRow(library)
                }
                if (!library.audioReady || prepProgress.running) {
                    item {
                        AudioPreparationCard(
                            library = library,
                            prep = prepProgress,
                            onPrepare = viewModel::prepareAudio,
                            onRefreshTts = viewModel::refreshTts
                        )
                    }
                } else {
                    item { AudioReadyCard(library) }
                }
                item {
                    ImportCard(
                        library = library,
                        progress = importProgress,
                        onPick = { picker.launch(arrayOf("*/*")) }
                    )
                }
                item { ControlsHintCard() }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun WelcomeCard(onPick: () -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Study with the screen off", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Import the DE1K v1.0.1.apkg deck, prepare offline audio, start a session, " +
                    "then lock the phone. Volume ↑ reveals the answer; the next volume ↑ records " +
                    "Good and volume ↓ records Again.",
                style = MaterialTheme.typography.bodyLarge
            )
            Button(onClick = onPick, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.FileOpen, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Choose .apkg file")
            }
            Text(
                "The original archive is only read. Extracted audio and generated speech stay " +
                    "in the app's private storage.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DeckCard(library: LibraryUi, onStartSession: () -> Unit) {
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
            val startEnabled = library.sessionActive ||
                (library.audioReady && library.remaining > 0)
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
                        library.remaining > 0 -> "Start session"
                        else -> "Nothing due right now"
                    },
                    style = MaterialTheme.typography.titleMedium
                )
            }
            if (!library.audioReady) {
                Text(
                    "Prepare offline audio before starting a session.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun StatsRow(library: LibraryUi) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile(
            title = "Due",
            value = library.due.toString(),
            modifier = Modifier.weight(1f)
        )
        StatTile(
            title = "New",
            value = "${library.newAvailable}",
            subtitle = "of ${library.newCards}",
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
    onPrepare: () -> Unit,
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
                "English definitions are synthesized locally with Android TextToSpeech. " +
                    "The deck's German recordings are used for questions and examples.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (prep.running) {
                val fraction = if (prep.total > 0) prep.done.toFloat() / prep.total else 0f
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "${prep.done}/${prep.total} cards · ${prep.failed} failed",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            when (val tts = library.tts) {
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
            if (prep.errors.isNotEmpty()) {
                prep.errors.forEach { ErrorLine(it) }
            }
            if (!prep.running && prep.message != null) {
                Text(
                    prep.message!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (prep.failed > 0) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = onPrepare,
                enabled = !prep.running && library.hasDeck,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (prep.done > 0) "Continue audio preparation" else "Prepare offline audio")
            }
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
    progress: com.ankibackground.importer.ImportProgress,
    onPick: () -> Unit
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Deck file", style = MaterialTheme.typography.titleMedium)
            Text(
                "Re-importing the same deck updates text and audio while keeping FSRS progress " +
                    "and the review log. An interrupted import can simply be repeated.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (progress.running) {
                val fraction = if (progress.total > 0) {
                    progress.processed.toFloat() / progress.total
                } else 0f
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    progress.message ?: "Importing…",
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                val state = library.importState
                if (state != null) {
                    ImportStatus(state)
                }
            }
            OutlinedButton(
                onClick = onPick,
                enabled = !progress.running && !library.sessionActive,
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
