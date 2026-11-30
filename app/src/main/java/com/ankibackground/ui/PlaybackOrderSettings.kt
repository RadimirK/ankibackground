package com.ankibackground.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ankibackground.audio.AudioPart
import com.ankibackground.audio.PlaybackOrder
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.Side

private val PlaybackOrderSaver = Saver<PlaybackOrder, String>(
    save = { it.encode() },
    restore = { PlaybackOrder.decode(it) }
)

@Composable
internal fun PlaybackOrderSettings(
    deck: DeckEntity,
    sourceLanguage: String?,
    enabled: Boolean,
    onApply: (PlaybackOrder?) -> Unit
) {
    if (sourceLanguage == null) return
    val default = PlaybackOrder.defaultFor(sourceLanguage)
    val saved = remember(deck.playbackOrder) { PlaybackOrder.decode(deck.playbackOrder) }
    var draft by rememberSaveable(deck.id, deck.playbackOrder, sourceLanguage, stateSaver = PlaybackOrderSaver) {
        mutableStateOf(saved ?: default)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Playback order", style = MaterialTheme.typography.titleSmall)
        Text(
            "Use the arrows to reorder fields and the swap button to move a field between sides.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        for (side in Side.entries) {
            val parts = draft.parts(side)
            val otherSide = if (side == Side.QUESTION) Side.ANSWER else Side.QUESTION
            Text(side.playbackLabel, style = MaterialTheme.typography.labelLarge)
            for ((index, part) in parts.withIndex()) {
                val label = when (part) {
                    AudioPart.WORD -> "Word"
                    AudioPart.DEFINITIONS -> if (sourceLanguage == "ja") "Explanation" else "Definitions"
                    AudioPart.EXAMPLE -> "Example sentence"
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    IconButton(
                        onClick = { draft = draft.move(side, index, side, index - 1) },
                        enabled = enabled && index > 0
                    ) {
                        Icon(Icons.Outlined.ArrowUpward, contentDescription = "Play $label earlier")
                    }
                    IconButton(
                        onClick = { draft = draft.move(side, index, side, index + 1) },
                        enabled = enabled && index < parts.lastIndex
                    ) {
                        Icon(Icons.Outlined.ArrowDownward, contentDescription = "Play $label later")
                    }
                    IconButton(
                        onClick = { draft = draft.move(side, index, otherSide, draft.parts(otherSide).size) },
                        enabled = enabled && parts.size > 1
                    ) {
                        Icon(
                            Icons.Outlined.SwapVert,
                            contentDescription = "Move $label to ${otherSide.playbackLabel}"
                        )
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onApply(draft) }, enabled = enabled && draft != saved) {
                Text("Save custom order")
            }
            TextButton(
                onClick = {
                    draft = default
                    onApply(null)
                },
                enabled = enabled && (saved != null || draft != default)
            ) {
                Text("Restore default")
            }
        }
    }
}

private val Side.playbackLabel: String
    get() = if (this == Side.QUESTION) "Question" else "Answer"
