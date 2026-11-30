package com.ankibackground.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun BackupControls(vm: AppViewModel) {
    val status by vm.backupStatus.collectAsStateWithLifecycle()
    var includeTts by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        it?.let { uri -> vm.writeBackup(uri, includeTts) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected = it?.toString() }
    Text("Save your decks, recordings, schedule, review history and settings.")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = includeTts, onCheckedChange = { includeTts = it }, enabled = !status.busy)
        Text("Include generated speech")
    }
    OutlinedButton(enabled = !status.busy, onClick = { create.launch("AnkiBackground-backup.zip") }) {
        Text("Export backup")
    }
    OutlinedButton(enabled = !status.busy, onClick = { open.launch(arrayOf("application/zip", "application/octet-stream")) }) {
        Text("Restore backup")
    }
    if (status.busy) LinearProgressIndicator()
    status.message?.let { Text(it) }
    selected?.let { uri ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("Replace local study data?") },
            text = { Text("Restoring replaces all decks, review history and settings on this device with the contents of the selected backup.") },
            confirmButton = { TextButton(onClick = { selected = null; vm.restoreBackup(Uri.parse(uri)) }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancel") } }
        )
    }
}
