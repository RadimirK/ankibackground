package com.ankibackground.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ankibackground.audio.PrepProgress
import com.ankibackground.audio.PrepStatus

@Composable
internal fun AudioPreparationControls(
    prep: PrepProgress,
    library: LibraryUi,
    onPrepare: () -> Unit,
    onPause: () -> Unit
) {
    val paused = prep.status == PrepStatus.PAUSED
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (prep.status.working || paused) {
            if (prep.total > 0) {
                LinearProgressIndicator(
                    progress = { prep.done.toFloat() / prep.total },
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
            paused -> "Offline audio preparation paused."
            prep.message != null -> prep.message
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
        prep.errors.forEach { error ->
            Text(
                error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        val buttonLabel = when {
            prep.status == PrepStatus.PAUSING -> "Pausing after the current clip…"
            prep.status == PrepStatus.RUNNING -> "Pause audio preparation"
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
    }
}
