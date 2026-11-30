package com.ankibackground.importer

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.ankibackground.data.DEFAULT_DESIRED_RETENTION_PERCENT
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.MAX_DAILY_NEW_LIMIT
import com.ankibackground.srs.FsrsScheduler
import com.ankibackground.srs.FsrsWeights
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigDecimal
import kotlin.math.roundToInt

internal data class AnkiCollectionCard(
    val noteId: Long,
    val guid: String,
    val cardId: Long,
    val ord: Int,
    val deckId: Long,
    val fields: DeckParser.Fields,
    val schedule: AnkiCardSchedule?
)

internal data class AnkiDeckOptions(
    val id: Long,
    val name: String,
    val newLimit: Int?,
    val learningSteps: String?,
    val relearningSteps: String?,
    val historicalRetention: Double,
    val desiredRetention: Int,
    val weights: String?
) {
    val learningStepCount: Int get() = learningSteps?.split(' ')?.count { it.isNotBlank() } ?: 2
    val relearningStepCount: Int get() = relearningSteps?.split(' ')?.count { it.isNotBlank() } ?: 1

    fun toEntity(count: Int, archiveName: String, now: Long) = DeckEntity(
        id, name, count, archiveName, now,
        dailyNewLimit = newLimit,
        desiredRetentionPercent = desiredRetention,
        fsrsWeights = weights,
        learningSteps = learningSteps,
        relearningSteps = relearningSteps
    )
}

internal data class AnkiCollection(
    val rows: List<AnkiCollectionCard>,
    val decks: Map<Long, AnkiDeckOptions>,
    val calendar: AnkiStudyCalendar,
    val reviews: Map<Long, List<AnkiReview>>
)

private data class Metadata(
    val models: JSONObject?,
    val decks: JSONObject,
    val presets: JSONObject?,
    val calendar: AnkiStudyCalendar
)

internal fun readAnkiCollection(dbFile: File, checkActive: () -> Unit): AnkiCollection {
    return SQLiteDatabase.openDatabase(
        dbFile.path, null, SQLiteDatabase.OPEN_READONLY
    ).use { sqlite ->
        val meta = sqlite.rawQuery("SELECT * FROM col LIMIT 1", null).use { cursor ->
            check(cursor.moveToFirst()) { "The archive is missing Anki collection metadata" }
            val config = cursor.jsonOrNull("conf")
            val calendar = AnkiStudyCalendar(
                cursor.longOrNull("crt"),
                config?.optInt("schedVer", 2) ?: 2,
                config?.optInt("creationOffset", Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE }
                    ?: config?.optInt("localOffset", Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE }
            )
            Metadata(cursor.jsonOrNull("models"), JSONObject(cursor.string("decks")), cursor.jsonOrNull("dconf"), calendar)
        }
        val hasModelId = sqlite.rawQuery("SELECT * FROM notes LIMIT 0", null)
            .use { it.getColumnIndex("mid") >= 0 }
        check(hasModelId == (meta.models != null)) { "The archive is missing Anki note-type metadata" }
        val modelIdField = if (hasModelId) ", n.mid" else ""
        val layouts = mutableMapOf<Long, DeckParser.Layout>()
        val rows = mutableListOf<AnkiCollectionCard>()
        val deckPositions = mutableMapOf<Long, Int>()
        sqlite.rawQuery(
            """
            SELECT n.id AS noteId, n.guid, n.flds$modelIdField, c.*
            FROM notes n JOIN cards c ON c.nid = n.id
            ORDER BY c.id
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                checkActive()
                val flds = cursor.string("flds")
                val layout = if (meta.models == null) {
                    DeckParser.legacyLayout(flds)
                        ?: error("Unsupported note fields without Anki note-type metadata")
                } else {
                    val modelId = cursor.long("mid")
                    layouts.getOrPut(modelId) { readNoteLayout(meta.models, modelId) }
                }
                val deckId = cursor.long("did")
                val originalDeck = cursor.longOrNull("odid")?.takeIf { it > 0L }
                val homeDeck = originalDeck?.takeIf { meta.decks.has(it.toString()) } ?: deckId
                val position = deckPositions.getOrDefault(homeDeck, 0) + 1
                deckPositions[homeDeck] = position
                val due = cursor.long("due")
                val schedule = cursor.readSchedule(due, originalDeck != null)
                val legacyPosition = due.toInt().takeIf { schedule == null && due in 0..Int.MAX_VALUE.toLong() }
                rows += AnkiCollectionCard(
                    noteId = cursor.long("noteId"),
                    guid = cursor.string("guid"),
                    cardId = cursor.long("id"),
                    ord = cursor.int("ord"),
                    deckId = homeDeck,
                    fields = layout.parse(flds, schedule?.sortPosition ?: legacyPosition ?: position),
                    schedule = schedule
                )
            }
        }
        check(rows.isNotEmpty()) { "The archive contains no cards" }
        val ordered = rows.sortedWith(compareBy<AnkiCollectionCard> { it.fields.sortIndex }.thenBy { it.noteId }.thenBy { it.ord })
        val decks = ordered.map { it.deckId }.distinct().associateWith { readDeckInfo(meta, it) }
        AnkiCollection(ordered, decks, meta.calendar, readReviews(sqlite, checkActive))
    }
}

private fun Cursor.readSchedule(due: Long, filtered: Boolean): AnkiCardSchedule? {
    val type = longOrNull("type")?.toInt() ?: return null
    val queue = longOrNull("queue")?.toInt() ?: return null
    return AnkiCardSchedule(
        type = type,
        queue = queue,
        due = if (filtered) longOrNull("odue")?.takeUnless { it == 0L } ?: due else due,
        interval = longOrNull("ivl")?.toInt() ?: 0,
        easeFactor = longOrNull("factor")?.toInt() ?: 0,
        reps = longOrNull("reps")?.toInt() ?: 0,
        lapses = longOrNull("lapses")?.toInt() ?: 0,
        remainingSteps = longOrNull("left")?.toInt(),
        data = stringOrNull("data")?.let { runCatching { JSONObject(it) }.getOrNull() },
        filtered = filtered
    )
}

private fun readReviews(sqlite: SQLiteDatabase, checkActive: () -> Unit): Map<Long, List<AnkiReview>> {
    val hasReviews = sqlite.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'revlog'", null
    ).use { it.moveToFirst() }
    if (!hasReviews) return emptyMap()
    val reviews = mutableMapOf<Long, MutableList<AnkiReview>>()
    sqlite.rawQuery("SELECT * FROM revlog WHERE id > 0 AND ease BETWEEN 1 AND 4 ORDER BY cid, id", null).use { cursor ->
        while (cursor.moveToNext()) {
            checkActive()
            val kind = cursor.int("type")
            if (kind !in 0..3) continue
            reviews.getOrPut(cursor.long("cid")) { mutableListOf() } += AnkiReview(
                ratedAt = cursor.long("id"),
                rating = cursor.int("ease"),
                kind = kind,
                interval = cursor.longOrNull("ivl")?.toInt() ?: 0,
                easeFactor = cursor.longOrNull("factor")?.toInt() ?: 0,
                duration = cursor.longOrNull("time")?.coerceAtLeast(0L) ?: 0L
            )
        }
    }
    return reviews
}

private fun readNoteLayout(models: JSONObject, modelId: Long): DeckParser.Layout {
    val model = models.optJSONObject(modelId.toString())
        ?: error("The archive references an unknown Anki note type ($modelId)")
    val name = model.optString("name", modelId.toString())
    val fields = model.optJSONArray("flds")
    val ordinals = mutableMapOf<String, Int>()
    if (fields != null) {
        for (index in 0 until fields.length()) {
            val field = fields.optJSONObject(index) ?: continue
            val ordinal = field.optInt("ord", -1)
            ordinals[field.optString("name")] = if (ordinal in 0 until fields.length()) ordinal else -1
        }
    }
    return DeckParser.layout(ordinals)
        ?: error("Unsupported Anki note type \"$name\". Supported note types are DE1K and MvJ Listening.")
}

private fun readDeckInfo(meta: Metadata, id: Long): AnkiDeckOptions {
    val deck = meta.decks.optJSONObject(id.toString())
    val name = deck?.optString("name")?.takeIf { it.isNotBlank() } ?: "Imported deck"
    val preset = deck?.optString("conf", "1")?.let { meta.presets?.optJSONObject(it) }
    val new = preset?.optJSONObject("new")
    val limit = deck?.optInt("newLimit", -1)?.takeIf { it >= 0 }
        ?: new?.optInt("perDay", -1)?.takeIf { it >= 0 }
    val retention = deck?.optInt("desiredRetention")?.takeIf { it in 1..100 }
        ?: preset?.optDouble("desiredRetention")?.takeIf { it in 0.0..1.0 }?.times(100)?.roundToInt()
    val weights = preset?.optJSONArray("fsrsParams6")?.toString()?.let { FsrsWeights.parse(it).getOrNull() }
    return AnkiDeckOptions(
        id = id,
        name = name,
        newLimit = limit?.coerceAtMost(MAX_DAILY_NEW_LIMIT),
        learningSteps = readSteps(new?.optJSONArray("delays")),
        relearningSteps = readSteps(preset?.optJSONObject("lapse")?.optJSONArray("delays")),
        historicalRetention = preset?.optDouble("sm2Retention")?.takeIf { it in 0.7..0.99 } ?: 0.9,
        desiredRetention = retention?.coerceIn(
            FsrsScheduler.MIN_DESIRED_RETENTION_PERCENT, FsrsScheduler.MAX_DESIRED_RETENTION_PERCENT
        ) ?: DEFAULT_DESIRED_RETENTION_PERCENT,
        weights = weights?.joinToString(", ")
    )
}

private fun readSteps(delays: JSONArray?): String? {
    if (delays == null) return null
    val steps = (0 until delays.length()).map { index ->
        val minutes = delays.optDouble(index)
        if (!minutes.isFinite() || minutes <= 0.0) return null
        BigDecimal.valueOf(minutes).stripTrailingZeros().toPlainString()
    }
    return steps.joinToString(" ").takeIf { FsrsScheduler.parseSteps(it) != null }
}

private fun Cursor.long(column: String): Long = getLong(getColumnIndexOrThrow(column))
private fun Cursor.int(column: String): Int = getInt(getColumnIndexOrThrow(column))
internal fun Cursor.longOrNull(column: String): Long? =
    getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getLong)
private fun Cursor.string(column: String): String = stringOrNull(column).orEmpty()
internal fun Cursor.stringOrNull(column: String): String? =
    getColumnIndex(column).takeIf { it >= 0 }?.let(::getString)
private fun Cursor.jsonOrNull(column: String): JSONObject? =
    stringOrNull(column)?.takeIf { it.isNotBlank() }?.let(::JSONObject)
