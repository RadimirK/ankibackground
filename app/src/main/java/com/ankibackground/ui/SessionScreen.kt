package com.ankibackground.ui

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
import androidx.compose.material.icons.outlined.VolumeDown
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ankibackground.data.Side
import com.ankibackground.session.Phase
import com.ankibackground.session.SessionSnapshot

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(
    viewModel: AppViewModel,
    onBack: () -> Unit
) {
    val snapshot by viewModel.session.collectAsStateWithLifecycle()
    var confirmFinish by remember { mutableStateOf(false) }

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
                            if (snapshot.phase == Phase.PAUSED) viewModel.resume() else viewModel.pause()
                        }) {
                            Icon(
                                if (snapshot.phase == Phase.PAUSED) Icons.Outlined.PlayArrow
                                else Icons.Outlined.Pause,
                                contentDescription = if (snapshot.phase == Phase.PAUSED) "Resume" else "Pause"
                            )
                        }
                        IconButton(onClick = { confirmFinish = true }) {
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
                    onDone = {
                        viewModel.dismissResult()
                        onBack()
                    }
                )
                Phase.IDLE -> IdleContent(onStart = viewModel::startSession)
                else -> ActiveContent(
                    snapshot = snapshot,
                    onReveal = viewModel::reveal,
                    onGood = viewModel::gradeGood,
                    onAgain = viewModel::gradeAgain,
                    onResume = viewModel::resume,
                    onPause = viewModel::pause,
                    onReplay = viewModel::replay,
                    onFinish = { confirmFinish = true }
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmFinish) {
        AlertDialog(
            onDismissRequest = { confirmFinish = false },
            title = { Text("Finish session?") },
            text = {
                Text(
                    "The current card is not graded. It stays in the queue and will be shown " +
                        "again later. The session summary will be shown."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmFinish = false
                    viewModel.finish()
                }) { Text("Finish") }
            },
            dismissButton = {
                TextButton(onClick = { confirmFinish = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ActiveContent(
    snapshot: SessionSnapshot,
    onReveal: () -> Unit,
    onGood: () -> Unit,
    onAgain: () -> Unit,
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
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
    }

    Text(
        "Reviewed ${snapshot.reviewed} · Good ${snapshot.good} · Again ${snapshot.again}",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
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
            KeyHint(
                up = "Volume ↑ reveals the answer",
                down = "Volume ↓ keeps the question open"
            )
        }
        else -> {
            Button(
                onClick = onGood,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Icon(Icons.Outlined.VolumeUp, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Good · volume ↑", style = MaterialTheme.typography.titleMedium)
            }
            Button(
                onClick = onAgain,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Icon(Icons.Outlined.VolumeDown, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Again · volume ↓", style = MaterialTheme.typography.titleMedium)
            }
            KeyHint(
                up = "Volume ↑ records Good and starts the next card",
                down = "Volume ↓ records Again and starts the next card"
            )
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
}

@Composable
private fun KeyHint(up: String, down: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(up, style = MaterialTheme.typography.bodySmall)
            Text(down, style = MaterialTheme.typography.bodySmall)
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
private fun FinishedContent(snapshot: SessionSnapshot, onDone: () -> Unit) {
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
        Row(
            Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            FinishStat("Reviewed", snapshot.reviewed.toString())
            FinishStat("Good", snapshot.good.toString())
            FinishStat("Again", snapshot.again.toString())
        }
    }
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
        Text("Back to library")
    }
}

@Composable
private fun FinishStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}
