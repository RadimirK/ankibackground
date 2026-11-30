package com.ankibackground.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ankibackground.audio.PrepProgress

internal data class AudioStorageUi(
    val bytes: Long? = null,
    val cleaning: Boolean = false,
    val removedBytes: Long? = null,
    val error: String? = null
)

@Composable
internal fun AudioStorageControls(viewModel: AppViewModel, library: LibraryUi, prep: PrepProgress) {
    val storage by viewModel.audioStorage.collectAsStateWithLifecycle()
    val backup by viewModel.backupStatus.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val updating = prep.status.working || library.importing || backup.busy
    LaunchedEffect(updating) {
        if (!updating) viewModel.refreshAudioStorage()
    }

    val used = storage.bytes?.let { Formatter.formatFileSize(context, it) }
    Text(used?.let { "Audio storage · $it" } ?: "Checking audio storage…")
    val message = storage.error ?: storage.removedBytes?.let {
        if (it == 0L) "No unused audio found."
        else "Freed ${Formatter.formatFileSize(context, it)}."
    } ?: "Remove audio files no longer used by any deck."
    Text(
        message,
        style = MaterialTheme.typography.bodySmall,
        color = if (storage.error == null) MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.error
    )
    OutlinedButton(
        onClick = viewModel::cleanAudioStorage,
        enabled = storage.bytes != null && !storage.cleaning && !updating && !library.sessionActive,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(if (storage.cleaning) "Cleaning audio…" else "Clean up unused audio")
    }
}
