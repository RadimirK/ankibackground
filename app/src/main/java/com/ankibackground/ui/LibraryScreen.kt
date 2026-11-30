package com.ankibackground.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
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
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Anki Background", style = MaterialTheme.typography.titleSmall) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                actions = {
                    IconButton(onClick = onOpenSettings, modifier = Modifier.padding(end = 12.dp)) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item {
                Text(
                    "Library",
                    modifier = Modifier
                        .widthIn(max = 600.dp)
                        .fillMaxWidth()
                        .semantics { heading() },
                    style = MaterialTheme.typography.displaySmall
                )
            }
            if (library.hasDeck) {
                item {
                    DeckCard(
                        library = library,
                        decks = decks,
                        canSwitch = !library.sessionActive && !importProgress.running && !prepProgress.status.working,
                        onSelectDeck = { viewModel.selectDeck(it) },
                        onStartSession = onStartSession,
                        onOpenSessionResult = onOpenSessionResult
                    )
                }
                if (!library.audioReady || prepProgress.status.working || prepProgress.failed > 0 ||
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
                }
            }
            item(key = "deck-import") {
                ImportCard(library, importProgress, prepProgress.status.working, onPick = { picker.launch(arrayOf("*/*")) })
            }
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
    DeckMenu(decks, activeDeckId, enabled, onSelect) { open ->
        OutlinedButton(onClick = open, enabled = enabled) { Text("Switch deck") }
    }
}

@Composable
private fun DeckMenu(
    decks: List<DeckEntity>,
    activeDeckId: Long?,
    enabled: Boolean,
    onSelect: (Long) -> Unit,
    trigger: @Composable (open: () -> Unit) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        trigger { expanded = true }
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
private fun DeckCard(
    library: LibraryUi,
    decks: List<DeckEntity>,
    canSwitch: Boolean,
    onSelectDeck: (Long) -> Unit,
    onStartSession: () -> Unit,
    onOpenSessionResult: () -> Unit
) {
    LibraryPanel(featured = true) {
        val colors = MaterialTheme.colorScheme
        Text(
            "Active deck",
            color = colors.primary,
            style = MaterialTheme.typography.labelLarge
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    library.deck?.name ?: "Deck",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge
                )
                Text(
                    if (library.total == 1) "1 card" else "${library.total} cards",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
            if (LocalDensity.current.fontScale <= 1.3f) {
                DeckMark()
            }
        }
        if (decks.size > 1) {
            DeckMenu(decks, library.deck?.id, canSwitch, onSelectDeck) { open ->
                TextButton(onClick = open, enabled = canSwitch, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("Switch deck")
                    Icon(Icons.Outlined.ExpandMore, contentDescription = null)
                }
            }
        }
        val startEnabled = library.sessionActive || (!library.importing && library.readyToStudy > 0)
        val startLabel = when {
            library.sessionActive && library.sessionPaused -> "Resume session"
            library.sessionActive -> "Return to session"
            library.importing -> "Importing deck…"
            library.readyToStudy > 0 -> "Start session"
            library.remaining > 0 -> "Waiting for audio"
            else -> "Nothing due right now"
        }
        Button(
            onClick = onStartSession,
            enabled = startEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            if (startEnabled) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
            }
            Text(startLabel, style = MaterialTheme.typography.titleMedium)
        }
        if (!startEnabled && !library.importing && library.remaining > 0) {
            Text(
                "Prepare offline audio for a due or new card to start.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (!library.sessionActive && library.remaining == 0) {
            library.nextRepeatAt?.let {
                Text(nextRepeatLabel(it), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        HorizontalDivider(color = colors.onPrimaryContainer.copy(alpha = 0.16f))
        DeckStats(library)
        if (library.sessionResultAvailable) {
            TextButton(
                onClick = onOpenSessionResult,
                contentPadding = PaddingValues(horizontal = 4.dp)
            ) { Text("View last session") }
        }
    }
}

@Composable
private fun DeckMark(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.size(width = 84.dp, height = 68.dp)) {
        val cardSize = Size(50.dp.toPx(), 34.dp.toPx())
        val front = Offset(18.dp.toPx(), 18.dp.toPx())
        val back = Offset(22.dp.toPx(), 16.dp.toPx())
        val corner = CornerRadius(5.dp.toPx())
        val stroke = Stroke(width = 1.dp.toPx())
        val ink = colors.onPrimaryContainer
        drawCircle(colors.primaryContainer, radius = 30.dp.toPx())
        rotate(-16f) {
            drawRoundRect(colors.surfaceContainerLowest, back, cardSize, corner)
            drawRoundRect(ink, back, cardSize, corner, style = stroke)
        }
        rotate(10f) {
            drawRoundRect(colors.surfaceContainerLowest, front, cardSize, corner)
            drawRoundRect(ink, front, cardSize, corner, style = stroke)
            listOf(5, 11, 17, 9, 5).forEachIndexed { index, height ->
                val x = center.x + ((index - 2) * 5).dp.toPx()
                val halfHeight = height.dp.toPx() / 2f
                drawLine(
                    colors.primary,
                    start = Offset(x, center.y - halfHeight),
                    end = Offset(x, center.y + halfHeight),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

@Composable
private fun DeckStats(library: LibraryUi) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 265.dp || LocalDensity.current.fontScale > 1.2f) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatValue("To review", library.due, library.preparedDue)
                StatValue("New today", library.newAvailable, library.preparedNewAvailable)
                StatValue("Audio ready", library.prepared, null)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatValue("To review", library.due, library.preparedDue, Modifier.weight(1f))
                StatValue("New today", library.newAvailable, library.preparedNewAvailable, Modifier.weight(1f))
                StatValue("Audio ready", library.prepared, null, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatValue(title: String, value: Int, ready: Int?, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value.toString(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(title, style = MaterialTheme.typography.labelMedium)
        if (ready != null && ready < value) {
            Text("$ready ready", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    LibraryPanel {
        LibrarySectionHeading("Offline audio", Icons.Outlined.GraphicEq)
        Text(
            "Use the deck’s recordings to study offline. Android text-to-speech fills in missing audio.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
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

@Composable
private fun ImportCard(
    library: LibraryUi,
    progress: ImportProgress,
    preparing: Boolean,
    onPick: () -> Unit
) {
    if (library.hasDeck && !progress.running && progress.error == null &&
        library.importState?.status != "RUNNING" && library.importState?.status != "FAILED"
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        ) {
            if (progress.message != null) {
                Text(
                    progress.message,
                    modifier = Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(
                onClick = onPick,
                enabled = !library.sessionActive && !preparing,
                contentPadding = PaddingValues(horizontal = 4.dp)
            ) {
                Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Choose another .apkg")
            }
            ImportAvailabilityNote(library, preparing)
        }
        return
    }
    LibraryPanel {
        if (library.hasDeck) {
            LibrarySectionHeading("Deck file", Icons.Outlined.FileOpen)
        } else {
            DeckMark(Modifier.align(Alignment.CenterHorizontally))
            Text(
                "Import your first deck",
                modifier = Modifier.fillMaxWidth().semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center
            )
        }
        Text(
            if (library.hasDeck) "Re-import a deck to update its cards and recordings while keeping your review history."
            else "Choose a DE1K or MvJ Kaishi .apkg file to import cards and recordings for screen-off study.",
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = if (library.hasDeck) TextAlign.Start else TextAlign.Center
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
            library.importState?.let { ImportStatus(it) }
        }
        val canImport = !progress.running && !library.sessionActive && !preparing
        if (library.hasDeck) {
            OutlinedButton(
                onClick = onPick,
                enabled = canImport,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Choose another .apkg")
            }
        } else {
            Button(
                onClick = onPick,
                enabled = canImport,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
                Text("Choose .apkg file", style = MaterialTheme.typography.titleMedium)
            }
        }
        ImportAvailabilityNote(library, preparing)
    }
}

@Composable
private fun ImportAvailabilityNote(library: LibraryUi, preparing: Boolean) {
    val message = when {
        library.sessionActive -> "Finish or dismiss the current session before importing another deck."
        preparing -> "Pause audio preparation to import another deck."
        else -> return
    }
    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun LibraryPanel(featured: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier
            .widthIn(max = 600.dp)
            .fillMaxWidth(),
        color = if (featured) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
private fun LibrarySectionHeading(title: String, icon: ImageVector) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        Text(title, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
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
