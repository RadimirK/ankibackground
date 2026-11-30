package com.ankibackground.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ankibackground.audio.PrepProgress
import com.ankibackground.audio.PrepStatus

@Composable
internal fun AudioPreparationControls(
    prep: PrepProgress,
    library: LibraryUi,
    onPrepare: () -> Unit,
    onPause: () -> Unit,
    onRetryFailed: () -> Unit
) {
    val paused = prep.status == PrepStatus.PAUSED
    var showErrors by remember(library.deck?.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (prep.status.working || paused || prep.failed > 0) {
            if (prep.total > 0) {
                LinearProgressIndicator(
                    progress = { (prep.done.toFloat() / prep.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "${prep.done}/${prep.total} cards ready · ${prep.failed} failed",
                    style = MaterialTheme.typography.bodySmall
                )
            } else if (prep.status.working) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        val message = when {
            prep.message != null -> prep.message
            paused -> "Offline audio preparation paused."
            !prep.status.working && library.audioReady ->
                "Offline audio is ready for all ${library.total} cards."
            else -> null
        }
        if (message != null) {
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = if (prep.failed > 0) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val buttonLabel = when {
            prep.status == PrepStatus.PAUSING -> "Pausing after the current clip…"
            prep.status == PrepStatus.RUNNING -> "Pause audio preparation"
            paused && prep.retryFailedOnly -> "Continue retrying failed cards"
            paused || library.prepared in 1 until library.total -> "Continue audio preparation"
            else -> "Prepare offline audio"
        }
        Button(
            onClick = if (prep.status.working) onPause else onPrepare,
            enabled = if (prep.status.working) prep.status == PrepStatus.RUNNING else library.hasDeck && !library.importing,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(buttonLabel)
        }
        if (prep.errors.isNotEmpty()) {
            if (!prep.status.working && !(paused && prep.retryFailedOnly)) {
                OutlinedButton(
                    onClick = onRetryFailed,
                    enabled = library.hasDeck && !library.importing,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Retry failed cards only")
                }
            }
            TextButton(onClick = { showErrors = true }) { Text("View card errors") }
        }
    }
    if (showErrors && prep.errors.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showErrors = false },
            title = { Text("Audio preparation errors") },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(prep.errors) { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = { showErrors = false }) { Text("Close") }
            }
        )
    }
}
