package com.ankibackground.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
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
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.ImportStateEntity
import com.ankibackground.importer.ImportProgress

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: AppViewModel,
    onStartSession: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSessionResult: () -> Unit
) {
    val library = viewModel.library.collectAsStateWithLifecycle()
    val decks by viewModel.decks.collectAsStateWithLifecycle(initialValue = emptyList())
    val importProgress = viewModel.importProgress.collectAsStateWithLifecycle()
    val prepProgress = viewModel.prepProgress.collectAsStateWithLifecycle()
    val opening by remember(library) {
        derivedStateOf(structuralEqualityPolicy()) { library.value.opening }
    }
    val hasDeck by remember(library) {
        derivedStateOf(structuralEqualityPolicy()) { library.value.hasDeck }
    }
    val showPreparation by remember(library, prepProgress) {
        derivedStateOf(structuralEqualityPolicy()) {
            val prep = prepProgress.value
            (!library.value.checkingAudio && !library.value.audioReady) || prep.status.working || prep.failed > 0 ||
                prep.status == PrepStatus.PAUSED || prep.errors.isNotEmpty() || prep.message != null
        }
    }
    val preparing by remember(prepProgress) {
        derivedStateOf(structuralEqualityPolicy()) { prepProgress.value.status.working }
    }
    val canSwitch by remember(library, importProgress, prepProgress) {
        derivedStateOf(structuralEqualityPolicy()) {
            !library.value.sessionActive && !importProgress.value.running && !preparing
        }
    }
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
        // Keep the few library sections composed as they move in and out of the viewport.
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(
                "Library",
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .semantics { heading() },
                style = MaterialTheme.typography.displaySmall
            )
            if (opening || hasDeck) {
                DeckCard(
                    libraryState = library,
                    decks = decks,
                    canSwitch = canSwitch,
                    onSelectDeck = { viewModel.selectDeck(it) },
                    onStartSession = onStartSession,
                    onOpenSessionResult = onOpenSessionResult
                )
            }
            val showOfflineAudio = hasDeck && showPreparation
            AnimatedVisibility(
                visible = showOfflineAudio,
                enter = fadeIn(tween(160)),
                exit = ExitTransition.None
            ) {
                if (showOfflineAudio) {
                    AudioPreparationCard(library, prepProgress, viewModel)
                }
            }
            ImportCard(library, importProgress, preparing, onPick = { picker.launch(arrayOf("*/*")) })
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

private data class DeckCardUi(
    val deckId: Long?,
    val name: String,
    val total: Int?,
    val startEnabled: Boolean,
    val startLabel: String,
    val showPreparationHint: Boolean,
    val nextRepeatAt: Long?,
    val sessionResultAvailable: Boolean
)

@Composable
private fun DeckCard(
    libraryState: State<LibraryUi>,
    decks: List<DeckEntity>,
    canSwitch: Boolean,
    onSelectDeck: (Long) -> Unit,
    onStartSession: () -> Unit,
    onOpenSessionResult: () -> Unit
) {
    val card by remember(libraryState) {
        derivedStateOf(structuralEqualityPolicy()) {
            val library = libraryState.value
            val startEnabled = library.sessionActive || (!library.importing && library.readyToStudy > 0)
            DeckCardUi(
                deckId = library.deck?.id,
                name = library.deck?.name ?: "Opening library…",
                total = library.total.takeUnless { library.opening },
                startEnabled = startEnabled,
                startLabel = when {
                    library.opening -> "Start session"
                    library.sessionActive && library.sessionPaused -> "Resume session"
                    library.sessionActive -> "Return to session"
                    library.importing -> "Importing deck…"
                    library.checkingAudio -> "Checking audio…"
                    library.readyToStudy > 0 -> "Start session"
                    library.remaining > 0 -> "Waiting for audio"
                    else -> "Nothing due right now"
                },
                showPreparationHint = !startEnabled && !library.importing && !library.checkingAudio && library.remaining > 0,
                nextRepeatAt = library.nextRepeatAt?.takeIf { !library.sessionActive && !library.checkingAudio && library.remaining == 0 },
                sessionResultAvailable = library.sessionResultAvailable
            )
        }
    }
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
                    card.name,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge
                )
                Text(
                    when (card.total) {
                        null -> "—"
                        1 -> "1 card"
                        else -> "${card.total} cards"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
            if (LocalDensity.current.fontScale <= 1.3f) {
                DeckMark()
            }
        }
        if (decks.size > 1) {
            DeckMenu(decks, card.deckId, canSwitch, onSelectDeck) { open ->
                TextButton(onClick = open, enabled = canSwitch, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("Switch deck")
                    Icon(Icons.Outlined.ExpandMore, contentDescription = null)
                }
            }
        }
        Button(
            onClick = onStartSession,
            enabled = card.startEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            if (card.startEnabled) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
            }
            Text(card.startLabel, style = MaterialTheme.typography.titleMedium)
        }
        if (card.showPreparationHint) {
            Text(
                "Prepare offline audio for a due or new card to start.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        card.nextRepeatAt?.let {
            Text(nextRepeatLabel(it), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider(color = colors.onPrimaryContainer.copy(alpha = 0.16f))
        DeckStats(libraryState)
        if (card.sessionResultAvailable) {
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
    Spacer(
        modifier
            .size(width = 84.dp, height = 68.dp)
            .drawWithCache {
                val cardSize = Size(50.dp.toPx(), 34.dp.toPx())
                val front = Offset(18.dp.toPx(), 18.dp.toPx())
                val back = Offset(22.dp.toPx(), 16.dp.toPx())
                val corner = CornerRadius(5.dp.toPx())
                val stroke = Stroke(width = 1.dp.toPx())
                val circleRadius = 30.dp.toPx()
                val waveSpacing = 5.dp.toPx()
                val waveStrokeWidth = 1.8.dp.toPx()
                val waveHalfHeights = listOf(5, 11, 17, 9, 5).map { it.dp.toPx() / 2f }
                val ink = colors.onPrimaryContainer
                onDrawBehind {
                    drawCircle(colors.primaryContainer, radius = circleRadius)
                    rotate(-16f) {
                        drawRoundRect(colors.surfaceContainerLowest, back, cardSize, corner)
                        drawRoundRect(ink, back, cardSize, corner, style = stroke)
                    }
                    rotate(10f) {
                        drawRoundRect(colors.surfaceContainerLowest, front, cardSize, corner)
                        drawRoundRect(ink, front, cardSize, corner, style = stroke)
                        for (index in waveHalfHeights.indices) {
                            val x = center.x + (index - 2) * waveSpacing
                            val halfHeight = waveHalfHeights[index]
                            drawLine(
                                colors.primary,
                                start = Offset(x, center.y - halfHeight),
                                end = Offset(x, center.y + halfHeight),
                                strokeWidth = waveStrokeWidth,
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }
            }
    )
}

@Composable
private fun DeckStats(libraryState: State<LibraryUi>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val library = libraryState.value
        val counts = library.takeUnless { it.opening || it.checkingAudio }
        if (maxWidth < 265.dp || LocalDensity.current.fontScale > 1.2f) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatValue("To review", counts?.due, counts?.preparedDue)
                StatValue("New today", counts?.newAvailable, counts?.preparedNewAvailable)
                StatValue("Audio ready", counts?.prepared, null)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatValue("To review", counts?.due, counts?.preparedDue, Modifier.weight(1f))
                StatValue("New today", counts?.newAvailable, counts?.preparedNewAvailable, Modifier.weight(1f))
                StatValue("Audio ready", counts?.prepared, null, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatValue(title: String, value: Int?, ready: Int?, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value?.toString() ?: "—", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(title, style = MaterialTheme.typography.labelMedium)
        if (ready != null && value != null && ready < value) {
            Text("$ready ready", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AudioPreparationCard(
    library: State<LibraryUi>,
    prep: State<PrepProgress>,
    viewModel: AppViewModel
) {
    LibraryPanel {
        LibrarySectionHeading("Offline audio", Icons.Outlined.GraphicEq)
        Text(
            "Use the deck’s recordings to study offline. Android text-to-speech fills in missing audio.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        AudioPreparationVoice(library, viewModel)
        AudioPreparationControls(
            prep = prep,
            library = library,
            onPrepare = viewModel::prepareAudio,
            onPause = viewModel::pauseAudioPreparation,
            onRetryFailed = viewModel::retryFailedAudio
        )
    }
}

@Composable
private fun AudioPreparationVoice(library: State<LibraryUi>, viewModel: AppViewModel) {
    val voiceCheckStatus by viewModel.voiceCheckStatus.collectAsStateWithLifecycle()
    val tts by remember(library) {
        derivedStateOf(structuralEqualityPolicy()) { library.value.tts }
    }
    if (voiceCheckStatus == VoiceCheckStatus.Checking) {
        VoiceLoading("Checking voices…")
    } else when (val state = tts) {
        is TtsState.MissingLanguage -> {
            ErrorLine(state.message)
            OutlinedButton(onClick = viewModel::refreshTts) { Text("Check again") }
        }
        is TtsState.Error -> {
            ErrorLine(state.message)
            OutlinedButton(onClick = viewModel::refreshTts) { Text("Check again") }
        }
        is TtsState.Ready -> Text(
            "Voice: ${state.englishVoice.label}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TtsState.Initializing -> VoiceLoading("Starting text-to-speech…")
    }
}

@Composable
private fun VoiceLoading(message: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.size(8.dp))
        Text(message, style = MaterialTheme.typography.bodySmall)
    }
}

private data class ImportCardUi(
    val opening: Boolean,
    val hasDeck: Boolean,
    val sessionActive: Boolean,
    val importing: Boolean,
    val compact: Boolean
)

@Composable
private fun ImportCard(
    library: State<LibraryUi>,
    progress: State<ImportProgress>,
    preparing: Boolean,
    onPick: () -> Unit
) {
    val card by remember(library, progress) {
        derivedStateOf(structuralEqualityPolicy()) {
            val currentLibrary = library.value
            val currentProgress = progress.value
            val importStatus = currentLibrary.importState?.status
            ImportCardUi(
                opening = currentLibrary.opening,
                hasDeck = currentLibrary.hasDeck,
                sessionActive = currentLibrary.sessionActive,
                importing = currentProgress.running,
                compact = currentLibrary.opening || (currentLibrary.hasDeck && !currentProgress.running &&
                    currentProgress.error == null && importStatus != "RUNNING" && importStatus != "FAILED")
            )
        }
    }
    val canImport = !card.opening && !card.importing && !card.sessionActive && !preparing
    if (card.compact) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        ) {
            CompactImportMessage(progress)
            TextButton(
                onClick = onPick,
                enabled = canImport,
                contentPadding = PaddingValues(horizontal = 4.dp)
            ) {
                Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Choose another .apkg")
            }
            ImportAvailabilityNote(card.sessionActive, preparing)
        }
        return
    }
    LibraryPanel {
        if (card.hasDeck) {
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
            if (card.hasDeck) "Re-import a deck to update its cards and recordings while keeping your review history."
            else "Choose a DE1K or MvJ Kaishi .apkg file to import cards and recordings for screen-off study.",
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = if (card.hasDeck) TextAlign.Start else TextAlign.Center
        )
        ImportFeedback(progress, library)
        if (card.hasDeck) {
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
        ImportAvailabilityNote(card.sessionActive, preparing)
    }
}

@Composable
private fun CompactImportMessage(progress: State<ImportProgress>) {
    progress.value.message?.let {
        Text(
            it,
            modifier = Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ImportFeedback(progress: State<ImportProgress>, library: State<LibraryUi>) {
    val current = progress.value
    if (current.running) {
        WorkProgressIndicator(current.fraction)
        Text(current.message ?: "Importing…", style = MaterialTheme.typography.bodySmall)
    } else if (current.error != null) {
        ErrorLine(current.error)
    } else if (current.message != null) {
        Text(current.message, style = MaterialTheme.typography.bodySmall)
    } else {
        val importState by remember(library) {
            derivedStateOf(structuralEqualityPolicy()) { library.value.importState }
        }
        importState?.let { ImportStatus(it) }
    }
}

@Composable
private fun ImportAvailabilityNote(sessionActive: Boolean, preparing: Boolean) {
    val message = when {
        sessionActive -> "Finish or dismiss the current session before importing another deck."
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
private fun LibraryPanel(
    featured: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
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
