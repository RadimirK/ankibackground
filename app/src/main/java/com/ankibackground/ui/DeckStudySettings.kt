package com.ankibackground.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.RadioButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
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
import com.ankibackground.data.QueueOrder
import com.ankibackground.data.MAX_DAILY_NEW_LIMIT
import com.ankibackground.srs.FsrsScheduler
import com.ankibackground.srs.FsrsWeights

@Composable
internal fun DeckStudySettings(
    deck: DeckEntity,
    defaultNewLimit: Int,
    onSaveStudySettings: (Int?, Int) -> Unit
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
}

@Composable
internal fun DeckSchedulerSettings(
    deck: DeckEntity,
    onQueueOptions: (String, String, Int, QueueOrder) -> Unit,
    onSaveWeights: (String?) -> Unit
) {
    var editingQueue by rememberSaveable(deck.id) { mutableStateOf(false) }
    TextButton(onClick = { editingQueue = true }) { Text("Learning steps and queue") }
    if (editingQueue) {
        QueueOptionsDialog(deck, onDismiss = { editingQueue = false }, onSave = onQueueOptions)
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


@Composable
private fun QueueOptionsDialog(
    deck: DeckEntity,
    onDismiss: () -> Unit,
    onSave: (String, String, Int, QueueOrder) -> Unit
) {
    var learning by rememberSaveable(deck.id) { mutableStateOf(deck.learningSteps ?: "1 10") }
    var relearning by rememberSaveable(deck.id) { mutableStateOf(deck.relearningSteps ?: "10") }
    var ahead by rememberSaveable(deck.id) { mutableStateOf(deck.learnAheadMinutes.toString()) }
    var order by rememberSaveable(deck.id) { mutableStateOf(deck.queueOrder) }
    val minutes = ahead.toIntOrNull()?.takeIf { it in 0..1440 }
    val valid = minutes != null && FsrsScheduler.parseSteps(learning) != null && FsrsScheduler.parseSteps(relearning) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Learning steps and queue") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Enter steps in minutes, separated by spaces. Leave blank for no steps.")
                OutlinedTextField(learning, { learning = it }, label = { Text("Learning steps") }, singleLine = true)
                OutlinedTextField(relearning, { relearning = it }, label = { Text("Relearning steps") }, singleLine = true)
                OutlinedTextField(ahead, { ahead = it }, label = { Text("Learn ahead (0–1440 min)") }, singleLine = true)
                Text("Order after due learning cards")
                QueueOrder.entries.forEach { key ->
                    val label = when (key) {
                        QueueOrder.REVIEWS_FIRST -> "Reviews first"
                        QueueOrder.NEW_FIRST -> "New cards first"
                        QueueOrder.MIXED -> "Alternate reviews and new cards"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { order = key }) {
                        RadioButton(selected = order == key, onClick = null)
                        Text(label, Modifier.padding(8.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = {
            minutes?.let { onSave(learning.trim(), relearning.trim(), it, order) }
            onDismiss()
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
