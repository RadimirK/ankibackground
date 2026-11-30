package com.ankibackground.srs

internal object FsrsWeights {
    // FSRS-6 parameter bounds from Open Spaced Repetition's official py-fsrs scheduler.
    // https://github.com/open-spaced-repetition/py-fsrs/blob/main/fsrs/scheduler.py
    private val bounds = listOf(
        0.001..100.0, 0.001..100.0, 0.001..100.0, 0.001..100.0,
        1.0..10.0, 0.001..4.0, 0.001..4.0, 0.001..0.75,
        0.0..4.5, 0.0..0.8, 0.001..3.5, 0.001..5.0,
        0.001..0.25, 0.001..0.9, 0.0..4.0, 0.0..1.0,
        1.0..6.0, 0.0..2.0, 0.0..2.0, 0.0..0.8, 0.1..0.8
    )
    private val whitespace = Regex("\\s+")

    fun parse(text: String): Result<List<Double>> = runCatching {
        val tokens = text.trim().removeSurrounding("[", "]").split(',').flatMap {
            it.trim().split(whitespace)
        }
        require(tokens.size == bounds.size) { "Enter all ${bounds.size} FSRS-6 weights." }
        tokens.mapIndexed { index, token ->
            val range = bounds[index]
            val weight = token.toDoubleOrNull()
            require(weight != null && weight in range) {
                "Weight ${index + 1} must be between ${range.start} and ${range.endInclusive}."
            }
            weight
        }
    }
}
