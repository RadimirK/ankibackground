package com.ankibackground.ui

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ankibackground.data.Side
import com.ankibackground.session.Phase
import com.ankibackground.session.SessionControl
import com.ankibackground.session.SessionSnapshot
import com.ankibackground.session.hintsFor
import com.ankibackground.session.label
import com.ankibackground.session.sessionRatings
import io.github.openspacedrepetition.Rating
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(
    viewModel: AppViewModel,
    onBack: () -> Unit
) {
    val sessionState = viewModel.session.collectAsStateWithLifecycle()
    val snapshot = sessionState.value
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val keyServiceEnabled = volumeKeyServiceEnabled()
    val keyBindings = settings.volumeKeys.takeIf { settings.sideButtonsEnabled && keyServiceEnabled }
    val fourRatingsEnabled = settings.fourRatingsEnabled
    val keyHints = remember(keyBindings, snapshot.phase, fourRatingsEnabled) {
        keyBindings?.hintsFor(snapshot.phase, fourRatingsEnabled).orEmpty()
    }
    var finishTarget by remember { mutableStateOf<SessionSnapshot?>(null) }

    val leaveSession = {
        if (sessionState.value.phase == Phase.FINISHED) viewModel.dismissResult()
        onBack()
    }
    BackHandler(onBack = leaveSession)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Study session", modifier = Modifier.semantics { heading() }) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                navigationIcon = {
                    IconButton(onClick = leaveSession) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (snapshot.active) {
                        IconButton(onClick = {
                            val action = if (snapshot.paused) SessionControl.RESUME
                            else SessionControl.PAUSE
                            viewModel.control(snapshot, action)
                        }) {
                            Icon(
                                if (snapshot.paused) Icons.Outlined.PlayArrow
                                else Icons.Outlined.Pause,
                                contentDescription = if (snapshot.paused) "Resume" else "Pause"
                            )
                        }
                        IconButton(onClick = { finishTarget = snapshot }) {
                            Icon(Icons.Outlined.Stop, contentDescription = "Finish session")
                        }
                    }
                }
            )
        }
    ) { padding ->
        val scrollState = key(snapshot.presentationId, snapshot.side) { rememberScrollState() }
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (snapshot.phase) {
                    Phase.FINISHED -> FinishedContent(
                        snapshot = snapshot,
                        fourRatingsEnabled = fourRatingsEnabled,
                        onUndo = { viewModel.undoGrade(snapshot) },
                        onDone = leaveSession
                    )
                    Phase.IDLE -> IdleContent(onStart = viewModel::startSession)
                    else -> ActiveContent(
                        snapshot = snapshot,
                        fourRatingsEnabled = fourRatingsEnabled,
                        keyHints = keyHints,
                        onReveal = { viewModel.control(snapshot, SessionControl.REVEAL) },
                        onGrade = { viewModel.grade(snapshot, it) },
                        onUndo = { viewModel.undoGrade(snapshot) },
                        onResume = { viewModel.control(snapshot, SessionControl.RESUME) },
                        onReplay = viewModel::replay
                    )
                }
            }
        }
    }

    finishTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { finishTarget = null },
            title = { Text("Finish session?") },
            text = { Text("The current card stays in the queue without a grade.") },
            confirmButton = {
                TextButton(onClick = {
                    finishTarget = null
                    viewModel.control(target, SessionControl.FINISH)
                }) { Text("Finish") }
            },
            dismissButton = {
                TextButton(onClick = { finishTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ActiveContent(
    snapshot: SessionSnapshot,
    fourRatingsEnabled: Boolean,
    keyHints: List<String>,
    onReveal: () -> Unit,
    onGrade: (Rating) -> Unit,
    onUndo: () -> Unit,
    onResume: () -> Unit,
    onReplay: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val isPaused = snapshot.phase == Phase.PAUSED
    val ratingRows = remember(fourRatingsEnabled) { sessionRatings(fourRatingsEnabled).chunked(2) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "Card ${snapshot.reviewed + 1}",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            "${snapshot.reviewed} reviewed",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.End
        )
    }

    if (isPaused) {
        Surface(
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            shape = MaterialTheme.shapes.medium,
            color = colors.secondaryContainer
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Paused", style = MaterialTheme.typography.titleMedium)
                Text(
                    snapshot.message ?: "Resume to replay this side from the beginning.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }

    StudyCard(snapshot)

    snapshot.message?.takeUnless { isPaused }?.let { message ->
        Text(
            message,
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
    }

    when {
        isPaused -> SessionAction("Resume this side", onResume, leadingIcon = Icons.Outlined.PlayArrow)
        snapshot.side == Side.QUESTION ->
            SessionAction("Reveal answer", onReveal, trailingIcon = Icons.AutoMirrored.Outlined.ArrowForward)
        else -> {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "How well did you remember?",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() }
                )
                ratingRows.forEach { ratings ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ratings.forEach { rating ->
                            GradeButton(
                                rating = rating,
                                interval = snapshot.ratingIntervals[rating]?.label,
                                onClick = { onGrade(rating) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }

    if (!isPaused || snapshot.canUndo) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (!isPaused) {
                TextButton(onClick = onReplay) {
                    Icon(Icons.Outlined.Replay, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Replay")
                }
            }
            if (snapshot.canUndo) TextButton(onClick = onUndo) { Text("Undo last grade") }
        }
    }

    if (snapshot.reviewed > 0) {
        val ratingSummary = remember(snapshot.good, snapshot.again, snapshot.hard, snapshot.easy, fourRatingsEnabled) {
            ratingCounts(snapshot, fourRatingsEnabled).joinToString("  ·  ") { (label, count) -> "$label $count" }
        }
        Text(
            ratingSummary,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
    if (keyHints.isNotEmpty()) KeyHints(keyHints)
}

private class DisplayedStudyCard(var presentationId: String?, var side: Side)

private enum class StudyCardEntrance(val offset: Dp, val startAlpha: Float, val durationMillis: Int) {
    REVEAL(6.dp, 0.84f, 160),
    ADVANCE(12.dp, 0.72f, 200)
}

@Composable
private fun studyCardEntrance(presentationId: String?, side: Side, phase: Phase): Modifier {
    val displayed = remember { DisplayedStudyCard(presentationId, side) }
    val entrance = remember(presentationId, side, phase) {
        when {
            presentationId == null -> null
            phase == Phase.QUESTION && displayed.presentationId != presentationId -> StudyCardEntrance.ADVANCE
            phase == Phase.ANSWER && displayed.presentationId == presentationId && displayed.side == Side.QUESTION ->
                StudyCardEntrance.REVEAL
            else -> null
        }
    }
    SideEffect {
        displayed.presentationId = presentationId
        displayed.side = side
    }
    if (entrance == null) return Modifier

    // Apply the entrance only to the current card and keep per-frame reads in the layer.
    val progress = remember(presentationId, entrance) { Animatable(0f) }
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]
    LaunchedEffect(progress) {
        progress.animateTo(1f, tween(entrance.durationMillis, easing = LinearOutSlowInEasing))
    }
    return Modifier.graphicsLayer {
        val remaining = if (motionScale?.scaleFactor == 0f) 0f else 1f - progress.value
        alpha = 1f - (1f - entrance.startAlpha) * remaining
        translationY = entrance.offset.toPx() * remaining
    }
}

@Composable
private fun StudyCard(snapshot: SessionSnapshot) {
    val colors = MaterialTheme.colorScheme
    val isAnswer = snapshot.side == Side.ANSWER

    Surface(
        modifier = Modifier.fillMaxWidth()
            .then(studyCardEntrance(snapshot.presentationId, snapshot.side, snapshot.phase)),
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerLowest,
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = if (isAnswer) colors.primaryContainer else colors.surfaceContainerHigh,
                contentColor = if (isAnswer) colors.onPrimaryContainer else colors.onSurfaceVariant
            ) {
                Text(
                    if (isAnswer) "Answer" else "Question",
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        .semantics { heading() },
                    style = MaterialTheme.typography.labelLarge
                )
            }
            if (!isAnswer && (!snapshot.showsWord || snapshot.word.isBlank())) {
                SessionIcon(Icons.Outlined.Headphones)
                Text(
                    "Listen and recall",
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center
                )
            }
            if (snapshot.showsWord) {
                if (snapshot.word.isNotBlank()) {
                    Text(
                        snapshot.word,
                        style = MaterialTheme.typography.displaySmall,
                        textAlign = TextAlign.Center
                    )
                }
                if (snapshot.forms.isNotEmpty()) {
                    val forms = remember(snapshot.forms) { snapshot.forms.joinToString(" · ") }
                    Text(
                        forms,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
            if (isAnswer) {
                AnswerDetails(snapshot)
            } else if (snapshot.showsWord && snapshot.word.isNotBlank()) {
                Text(
                    "Listen and recall the meaning.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun AnswerDetails(snapshot: SessionSnapshot) {
    val colors = MaterialTheme.colorScheme
    if (snapshot.definitions.isNotEmpty()) {
        HorizontalDivider(color = colors.outlineVariant)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Meaning", color = colors.primary, style = MaterialTheme.typography.labelLarge)
            snapshot.definitions.forEach { definition ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (snapshot.definitions.size > 1) Text("•", color = colors.primary)
                    Text(definition, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
    if (snapshot.example.isNotBlank() || snapshot.translation.isNotBlank()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = colors.surfaceContainerLow
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Example", color = colors.primary, style = MaterialTheme.typography.labelLarge)
                if (snapshot.example.isNotBlank()) {
                    Text(snapshot.example, style = MaterialTheme.typography.bodyLarge)
                }
                if (snapshot.translation.isNotBlank()) {
                    Text(
                        snapshot.translation,
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionAction(
    label: String,
    onClick: () -> Unit,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null
) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = MaterialTheme.shapes.medium
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = MaterialTheme.typography.titleMedium)
        if (trailingIcon != null) {
            Spacer(Modifier.width(8.dp))
            Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun GradeButton(rating: Rating, interval: String?, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 64.dp),
        shape = MaterialTheme.shapes.medium,
        colors = when (rating) {
            Rating.AGAIN -> ButtonDefaults.buttonColors(colors.errorContainer, colors.onErrorContainer)
            Rating.GOOD -> ButtonDefaults.buttonColors()
            Rating.HARD -> ButtonDefaults.buttonColors(colors.secondaryContainer, colors.onSecondaryContainer)
            Rating.EASY -> ButtonDefaults.buttonColors(colors.primaryContainer, colors.onPrimaryContainer)
        }
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                rating.label,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            if (interval != null) {
                Text(interval, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun KeyHints(hints: List<String>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Volume controls", style = MaterialTheme.typography.titleSmall)
            hints.forEach { hint ->
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun IdleContent(onStart: () -> Unit) {
    SessionIcon(Icons.Outlined.Headphones)
    Text(
        "Start a study session",
        style = MaterialTheme.typography.headlineMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading() }
    )
    Text(
        "Listen to each card and recall its meaning before revealing the answer.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
    SessionAction("Start session", onStart, leadingIcon = Icons.Outlined.PlayArrow)
}

@Composable
private fun FinishedContent(
    snapshot: SessionSnapshot,
    fourRatingsEnabled: Boolean,
    onUndo: () -> Unit,
    onDone: () -> Unit
) {
    SessionIcon(Icons.Outlined.CheckCircle)
    Text(
        "Session complete",
        style = MaterialTheme.typography.headlineMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading() }
    )
    snapshot.message?.takeUnless { it == "Session complete." }?.let { message ->
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }

    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerLowest,
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    snapshot.reviewed.toString(),
                    color = colors.primary,
                    style = MaterialTheme.typography.displayMedium
                )
                Text("Reviewed", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            }
            HorizontalDivider(color = colors.outlineVariant)
            ratingCounts(snapshot, fourRatingsEnabled).chunked(2).forEach { ratings ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ratings.forEach { (label, count) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                count.toString(),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }

    snapshot.nextRepeatAt?.let {
        Text(
            nextRepeatLabel(it),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
    }
    SessionAction("Back to library", onDone)
    if (snapshot.canUndo) TextButton(onClick = onUndo) { Text("Undo last grade") }
}

@Composable
private fun SessionIcon(icon: ImageVector) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.size(56.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
        }
    }
}

private fun ratingCounts(snapshot: SessionSnapshot, fourRatingsEnabled: Boolean): List<Pair<String, Int>> =
    buildList {
        add("Good" to snapshot.good)
        add("Again" to snapshot.again)
        if (fourRatingsEnabled || snapshot.hard > 0 || snapshot.easy > 0) {
            add("Hard" to snapshot.hard)
            add("Easy" to snapshot.easy)
        }
    }

@Composable
internal fun nextRepeatLabel(timestamp: Long): String {
    val context = LocalContext.current
    val date = Date(timestamp)
    return "Next scheduled repeat · ${DateFormat.getMediumDateFormat(context).format(date)} " +
        DateFormat.getTimeFormat(context).format(date)
}
