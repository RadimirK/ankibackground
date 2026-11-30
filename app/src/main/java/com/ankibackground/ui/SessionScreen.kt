package com.ankibackground.ui

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val snapshot by viewModel.session.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val keyServiceEnabled = volumeKeyServiceEnabled()
    val keyHints = if (settings.sideButtonsEnabled && keyServiceEnabled) {
        settings.volumeKeys.hintsFor(snapshot.phase, settings.fourRatingsEnabled)
    } else {
        emptyList()
    }
    val renderedSnapshot = snapshot
    var finishTarget by remember { mutableStateOf<SessionSnapshot?>(null) }

    BackHandler {
        if (snapshot.phase == Phase.FINISHED) viewModel.dismissResult()
        onBack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Session") },
                navigationIcon = {
                    IconButton(onClick = {
                        if (snapshot.phase == Phase.FINISHED) viewModel.dismissResult()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (snapshot.active) {
                        IconButton(onClick = {
                            val action = if (renderedSnapshot.paused) SessionControl.RESUME else SessionControl.PAUSE
                            viewModel.control(renderedSnapshot, action)
                        }) {
                            Icon(
                                if (snapshot.phase == Phase.PAUSED) Icons.Outlined.PlayArrow
                                else Icons.Outlined.Pause,
                                contentDescription = if (snapshot.phase == Phase.PAUSED) "Resume" else "Pause"
                            )
                        }
                        IconButton(onClick = { finishTarget = renderedSnapshot }) {
                            Icon(Icons.Outlined.Stop, contentDescription = "Finish session")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            when (snapshot.phase) {
                Phase.FINISHED -> FinishedContent(
                    snapshot = snapshot,
                    fourRatingsEnabled = settings.fourRatingsEnabled,
                    onUndo = { viewModel.undoGrade(renderedSnapshot) },
                    onDone = {
                        viewModel.dismissResult()
                        onBack()
                    }
                )
                Phase.IDLE -> IdleContent(onStart = viewModel::startSession)
                else -> ActiveContent(
                    snapshot = snapshot,
                    fourRatingsEnabled = settings.fourRatingsEnabled,
                    keyHints = keyHints,
                    onReveal = { viewModel.control(renderedSnapshot, SessionControl.REVEAL) },
                    onGrade = { viewModel.grade(renderedSnapshot, it) },
                    onUndo = { viewModel.undoGrade(renderedSnapshot) },
                    onResume = { viewModel.control(renderedSnapshot, SessionControl.RESUME) },
                    onPause = { viewModel.control(renderedSnapshot, SessionControl.PAUSE) },
                    onReplay = viewModel::replay,
                    onFinish = { finishTarget = renderedSnapshot }
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    finishTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { finishTarget = null },
            title = { Text("Finish session?") },
            text = {
                Text(
                    "The current card is not graded. It stays in the queue and will be shown " +
                        "again later. The session summary will be shown."
                )
            },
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
    onPause: () -> Unit,
    onReplay: () -> Unit,
    onFinish: () -> Unit
) {
    if (snapshot.phase == Phase.PAUSED) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Paused", style = MaterialTheme.typography.titleMedium)
                Text(
                    snapshot.message ?: "Resume to replay this side from the beginning.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (snapshot.showsWord) {
                Text(
                    snapshot.word,
                    fontSize = 42.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                if (snapshot.forms.isNotEmpty()) {
                    Text(
                        snapshot.forms.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
            if (snapshot.side == Side.ANSWER) {
                Spacer(Modifier.height(4.dp))
                snapshot.definitions.forEach { definition ->
                    Text(
                        "• $definition",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (snapshot.example.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        snapshot.example,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (snapshot.translation.isNotBlank()) {
                    Text(
                        snapshot.translation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                Text(
                    "Listen and recall the meaning. The answer stays hidden until you reveal it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    if (snapshot.message != null && snapshot.phase != Phase.PAUSED) {
        Text(
            snapshot.message!!,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }

    Text(
        buildString {
            append("Reviewed ${snapshot.reviewed} · Good ${snapshot.good} · Again ${snapshot.again}")
            if (fourRatingsEnabled || snapshot.hard > 0 || snapshot.easy > 0) {
                append(" · Hard ${snapshot.hard} · Easy ${snapshot.easy}")
            }
        },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    when {
        snapshot.phase == Phase.PAUSED -> {
            Button(
                onClick = onResume,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Resume this side", style = MaterialTheme.typography.titleMedium)
            }
        }
        snapshot.side == Side.QUESTION -> {
            Button(
                onClick = onReveal,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
            ) {
                Text("Reveal answer", style = MaterialTheme.typography.titleMedium)
            }
        }
        else -> {
            sessionRatings(fourRatingsEnabled).chunked(if (fourRatingsEnabled) 2 else 1).forEach { ratings ->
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

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onReplay, enabled = snapshot.phase != Phase.PAUSED) {
            Icon(Icons.Outlined.Replay, contentDescription = null)
            Spacer(Modifier.size(6.dp))
            Text("Replay")
        }
        if (snapshot.phase != Phase.PAUSED) {
            OutlinedButton(onClick = onPause) {
                Icon(Icons.Outlined.Pause, contentDescription = null)
                Spacer(Modifier.size(6.dp))
                Text("Pause")
            }
        }
        OutlinedButton(onClick = onFinish) {
            Icon(Icons.Outlined.Stop, contentDescription = null)
            Spacer(Modifier.size(6.dp))
            Text("Finish")
        }
    }

    if (snapshot.canUndo) TextButton(onClick = onUndo) { Text("Undo last grade") }
    if (keyHints.isNotEmpty()) KeyHints(keyHints)
}

@Composable
private fun GradeButton(rating: Rating, interval: String?, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = when (rating) {
            Rating.AGAIN -> ButtonDefaults.buttonColors(colors.error, colors.onError)
            Rating.GOOD -> ButtonDefaults.buttonColors()
            Rating.HARD, Rating.EASY -> ButtonDefaults.buttonColors(colors.secondaryContainer, colors.onSecondaryContainer)
        }
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(rating.label, style = MaterialTheme.typography.titleMedium)
            if (interval != null) Text(interval, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun KeyHints(hints: List<String>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            hints.forEach { hint -> Text(hint, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun IdleContent(onStart: () -> Unit) {
    Text(
        "Session is not running",
        style = MaterialTheme.typography.headlineSmall
    )
    Text(
        "Start a session to load the next available card.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
    Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) {
        Text("Start session")
    }
}

@Composable
private fun FinishedContent(
    snapshot: SessionSnapshot,
    fourRatingsEnabled: Boolean,
    onUndo: () -> Unit,
    onDone: () -> Unit
) {
    Icon(
        Icons.Outlined.CheckCircle,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(56.dp)
    )
    Text(
        "Session complete",
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.SemiBold
    )
    Text(
        snapshot.message ?: "Reviewed ${snapshot.reviewed} cards.",
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                FinishStat("Reviewed", snapshot.reviewed.toString())
                FinishStat("Good", snapshot.good.toString())
                FinishStat("Again", snapshot.again.toString())
            }
            if (fourRatingsEnabled || snapshot.hard > 0 || snapshot.easy > 0) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    FinishStat("Hard", snapshot.hard.toString())
                    FinishStat("Easy", snapshot.easy.toString())
                }
            }
        }
    }
    snapshot.nextRepeatAt?.let {
        Text(nextRepeatLabel(it), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
    if (snapshot.canUndo) {
        OutlinedButton(onClick = onUndo, modifier = Modifier.fillMaxWidth()) { Text("Undo last grade") }
    }
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
        Text("Back to library")
    }
}

@Composable
internal fun nextRepeatLabel(timestamp: Long): String {
    val context = LocalContext.current
    val date = Date(timestamp)
    return "Next scheduled repeat · ${DateFormat.getMediumDateFormat(context).format(date)} " +
        DateFormat.getTimeFormat(context).format(date)
}

@Composable
private fun FinishStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}
