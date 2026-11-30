package com.ankibackground.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.MAX_DAILY_NEW_LIMIT
import com.ankibackground.srs.FsrsScheduler
import com.ankibackground.srs.FsrsWeights

@Composable
internal fun DeckStudySettings(
    deck: DeckEntity,
    defaultNewLimit: Int,
    onSaveStudySettings: (Int?, Int) -> Unit,
    onSaveWeights: (String?) -> Unit
) {
    var dailyLimit by rememberSaveable(deck.id, deck.dailyNewLimit) {
        mutableStateOf(deck.dailyNewLimit?.toString().orEmpty())
    }
    var retention by rememberSaveable(deck.id, deck.desiredRetentionPercent) {
        mutableStateOf(deck.desiredRetentionPercent.toString())
    }
    val minRetention = FsrsScheduler.MIN_DESIRED_RETENTION_PERCENT
    val maxRetention = FsrsScheduler.MAX_DESIRED_RETENTION_PERCENT
    val newLimit = dailyLimit.trim().toIntOrNull()?.takeIf { it in 0..MAX_DAILY_NEW_LIMIT }
    val validNewLimit = dailyLimit.isBlank() || newLimit != null
    val desiredRetention = retention.trim().toIntOrNull()?.takeIf { it in minRetention..maxRetention }
    val changed = newLimit != deck.dailyNewLimit || desiredRetention != deck.desiredRetentionPercent

    OutlinedTextField(
        value = dailyLimit,
        onValueChange = { dailyLimit = it },
        label = { Text("New cards per day") },
        placeholder = { Text(defaultNewLimit.toString()) },
        supportingText = {
            Text(
                if (validNewLimit) "Leave blank to use the default of $defaultNewLimit. Enter 0 for reviews only."
                else "Enter a whole number from 0 to $MAX_DAILY_NEW_LIMIT."
            )
        },
        isError = !validNewLimit,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = retention,
        onValueChange = { retention = it },
        label = { Text("Desired retention") },
        suffix = { Text("%") },
        supportingText = {
            Text(
                if (desiredRetention != null) "Higher retention schedules more frequent reviews."
                else "Enter a whole number from $minRetention to $maxRetention."
            )
        },
        isError = desiredRetention == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Button(
        onClick = { desiredRetention?.let { onSaveStudySettings(newLimit, it) } },
        enabled = changed && validNewLimit && desiredRetention != null
    ) {
        Text("Save study settings")
    }

    var editingWeights by rememberSaveable(deck.id) { mutableStateOf(false) }
    TextButton(onClick = { editingWeights = true }) {
        Text(if (deck.fsrsWeights == null) "FSRS-6 weights · Default" else "FSRS-6 weights · Custom")
    }
    if (editingWeights) {
        FsrsWeightsDialog(
            savedWeights = deck.fsrsWeights,
            onDismiss = { editingWeights = false },
            onSave = {
                onSaveWeights(it)
                editingWeights = false
            }
        )
    }
}

@Composable
private fun FsrsWeightsDialog(
    savedWeights: String?,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit
) {
    var input by rememberSaveable(savedWeights) { mutableStateOf(savedWeights.orEmpty()) }
    val error = if (input.isBlank()) null else FsrsWeights.parse(input).exceptionOrNull()?.message
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("FSRS-6 weights") },
        text = {
            Column {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Custom weights") },
                    supportingText = {
                        Text(error ?: "Paste 21 FSRS-6 weights separated by commas or spaces. Leave blank for defaults.")
                    },
                    isError = error != null,
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                if (savedWeights != null) {
                    TextButton(onClick = { onSave(null) }) { Text("Restore default weights") }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(input.takeUnless(String::isBlank)) },
                enabled = error == null && input.trim() != savedWeights.orEmpty()
            ) { Text("Save weights") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
