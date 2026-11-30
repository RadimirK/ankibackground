package com.ankibackground.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import com.ankibackground.audio.PrepProgress
import com.ankibackground.audio.PrepStatus

private data class PreparationActions(
    val deckId: Long?,
    val working: Boolean,
    val buttonLabel: String,
    val buttonEnabled: Boolean,
    val message: String?,
    val hasFailures: Boolean,
    val hasErrors: Boolean,
    val showRetry: Boolean,
    val retryEnabled: Boolean
)

@Composable
internal fun AudioPreparationControls(
    prep: State<PrepProgress>,
    library: State<LibraryUi>,
    onPrepare: () -> Unit,
    onPause: () -> Unit,
    onRetryFailed: () -> Unit
) {
    val actions by remember(prep, library) {
        derivedStateOf(structuralEqualityPolicy()) {
            val current = prep.value
            val deck = library.value
            val working = current.status.working
            val paused = current.status == PrepStatus.PAUSED
            val canPrepare = deck.hasDeck && !deck.importing
            val message = current.message ?: when {
                paused -> "Offline audio preparation paused."
                !working && deck.audioReady -> "Offline audio is ready for all ${deck.total} cards."
                else -> null
            }
            val buttonLabel = when {
                current.status == PrepStatus.PAUSING -> "Pausing after the current clip…"
                current.status == PrepStatus.RUNNING -> "Pause audio preparation"
                paused && current.retryFailedOnly -> "Continue retrying failed cards"
                paused || deck.prepared in 1 until deck.total -> "Continue audio preparation"
                else -> "Prepare offline audio"
            }
            PreparationActions(
                deckId = deck.deck?.id,
                working = working,
                buttonLabel = buttonLabel,
                buttonEnabled = if (working) current.status == PrepStatus.RUNNING else canPrepare,
                message = message,
                hasFailures = current.failed > 0,
                hasErrors = current.errors.isNotEmpty(),
                showRetry = !working && !(paused && current.retryFailedOnly),
                retryEnabled = canPrepare
            )
        }
    }
    var showErrors by remember(actions.deckId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AudioPreparationProgress(prep)
        actions.message?.let { message ->
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = if (actions.hasFailures) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(
            onClick = if (actions.working) onPause else onPrepare,
            enabled = actions.buttonEnabled,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(actions.buttonLabel)
        }
        if (actions.hasErrors) {
            if (actions.showRetry) {
                OutlinedButton(
                    onClick = onRetryFailed,
                    enabled = actions.retryEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Retry failed cards only")
                }
            }
            TextButton(onClick = { showErrors = true }) { Text("View card errors") }
        }
    }
    if (showErrors && actions.hasErrors) {
        AudioPreparationErrors(prep, onClose = { showErrors = false })
    }
}

@Composable
private fun AudioPreparationProgress(prep: State<PrepProgress>) {
    val current = prep.value
    val working = current.status.working
    if (!working && current.status != PrepStatus.PAUSED && current.failed == 0) return

    if (current.total > 0) {
        WorkProgressIndicator(current.done.toFloat() / current.total, animate = working)
        Text(
            "${current.done}/${current.total} cards ready · ${current.failed} failed",
            style = MaterialTheme.typography.bodySmall
        )
    } else if (working) {
        WorkProgressIndicator(fraction = null)
    }
}

@Composable
private fun AudioPreparationErrors(prep: State<PrepProgress>, onClose: () -> Unit) {
    val errors by remember(prep) {
        derivedStateOf(structuralEqualityPolicy()) { prep.value.errors }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Audio preparation errors") },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(errors) { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text("Close") }
        }
    )
}

@Composable
internal fun WorkProgressIndicator(fraction: Float?, animate: Boolean = true) {
    val target = fraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    if (target == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        return
    }
    val progress = remember { Animatable(target) }
    LaunchedEffect(target, animate) {
        // A new import stage can reset the fraction. Show that reset immediately.
        if (!animate || target < progress.targetValue) {
            progress.snapTo(target)
        } else if (target != progress.value) {
            progress.animateTo(target, tween(180, easing = LinearOutSlowInEasing))
        }
    }
    LinearProgressIndicator(
        progress = { if (animate) progress.value else target },
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f) }
    )
}
