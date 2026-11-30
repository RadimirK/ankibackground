package com.ankibackground.importer

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.room.withTransaction
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.hasSameAudioInputs
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import com.ankibackground.data.DeckEntity
import com.ankibackground.data.ImportStateEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.MAX_DAILY_NEW_LIMIT
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipFile

data class ImportProgress(
    val running: Boolean = false,
    val fraction: Float? = null,
    val message: String? = null,
    val error: String? = null
)

data class ImportResult(
    val cards: Int,
    val inserted: Int,
    val updated: Int,
    val deckName: String
)

class ApkgImporter(
    private val context: Context,
    private val db: AppDatabase,
    private val store: AudioAssetStore,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(ImportProgress())
    val state: StateFlow<ImportProgress> = _state.asStateFlow()
    private var job: Job? = null

    fun start(uri: Uri) {
        if (job?.isActive == true) return
        _state.value = ImportProgress(running = true, message = "Opening deck file…")
        job = scope.launch { runImport(uri) }
    }

    private suspend fun runImport(uri: Uri) {
        try {
            val result = import(uri, null)
            _state.value = ImportProgress(
                running = false,
                message = "Imported ${result.cards} cards (${result.inserted} new, ${result.updated} updated)."
            )
        } catch (t: Throwable) {
            _state.value = ImportProgress(
                running = false,
                message = "Import failed: ${t.message ?: t::class.java.simpleName}",
                error = t.message ?: t::class.java.simpleName
            )
        }
    }

    suspend fun import(uri: Uri, displayName: String?): ImportResult = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val (providerName, archiveSize) = archiveMetadata(uri)
        val archiveName = displayName ?: providerName ?: "deck.apkg"
        db.importDao().put(
            ImportStateEntity(
                status = "RUNNING",
                archiveName = archiveName,
                message = "Reading archive…",
                updatedAt = startedAt
            )
        )
        _state.value = ImportProgress(running = true, message = "Reading archive…")

        val tempArchive = File.createTempFile("import-", ".apkg", context.cacheDir)
        var tempDb: File? = null
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                copyArchive(input, tempArchive, archiveSize)
            } ?: error("Could not open the selected file")

            val result = ZipFile(tempArchive).use { zip ->
                val collectionEntry = zip.getEntry("collection.anki21")
                    ?: zip.getEntry("collection.anki2")
                    ?: error("The archive does not contain collection.anki21 or collection.anki2")
                _state.value = ImportProgress(running = true, message = "Reading card database…")
                tempDb = File.createTempFile("collection-", ".sqlite", context.cacheDir)
                zip.getInputStream(collectionEntry).use { input ->
                    FileOutputStream(tempDb).use { output -> input.copyTo(output) }
                }

                val (rows, deckInfo) = readCollection(tempDb)
                val total = rows.size
                val mediaMap = readMediaMap(zip)

                val prepared = mutableListOf<PreparedCard>()
                val extractedMedia = mutableMapOf<String, String?>()
                fun extractMedia(name: String?): String? {
                    if (name == null) return null
                    val entry = mediaMap[name] ?: return null
                    if (name !in extractedMedia) {
                        extractedMedia[name] = store.storeFromZip(zip, entry, name)
                    }
                    return extractedMedia[name]
                }

                for ((index, row) in rows.withIndex()) {
                    prepared += PreparedCard(
                        row = row,
                        wordAudioPath = extractMedia(row.fields.wordAudio),
                        exampleAudioPath = extractMedia(row.fields.exampleAudio),
                        explanationAudioPath = extractMedia(row.fields.explanationAudio)
                    )
                    if (index % 25 == 0 || index == total - 1) {
                        reportCards("Extracting cards and audio", index + 1, total)
                    }
                }

                var inserted = 0
                var updated = 0
                val now = System.currentTimeMillis()
                reportCards("Saving cards", 0, total)
                db.withTransaction {
                    check(db.sessionDao().get()?.active != true) {
                        "Finish the current session before importing a deck."
                    }
                    for ((index, p) in prepared.withIndex()) {
                        val fields = p.row.fields
                        val definitionsJson = JsonCodec.encodeList(fields.definitions)
                        val formsJson = JsonCodec.encodeList(fields.forms)
                        val sourceKey = "${p.row.guid}:${p.row.ord}"
                        val existing = db.cardDao().bySourceKey(sourceKey)

                        val base = existing ?: CardEntity(
                            sourceKey = sourceKey,
                            noteId = p.row.noteId,
                            ankiCardId = p.row.cardId,
                            guid = p.row.guid,
                            sortIndex = fields.sortIndex,
                            word = fields.word,
                            front = fields.front,
                            formsJson = formsJson,
                            definitionsJson = definitionsJson,
                            example = fields.example,
                            translation = fields.translation,
                            sourceLanguage = fields.sourceLanguage
                        )
                        // Keep the existing recording when a declared asset is missing from the
                        // archive. Removing the sound tag explicitly clears the recording.
                        val previousAudio = existing?.takeIf { it.sourceLanguage == fields.sourceLanguage }
                        val imported = base.copy(
                            deckId = deckInfo.id,
                            sourceKey = sourceKey,
                            noteId = p.row.noteId,
                            ankiCardId = p.row.cardId,
                            guid = p.row.guid,
                            sortIndex = fields.sortIndex,
                            word = fields.word,
                            front = fields.front,
                            formsJson = formsJson,
                            definitionsJson = definitionsJson,
                            example = fields.example,
                            translation = fields.translation,
                            sourceLanguage = fields.sourceLanguage,
                            wordAudioPath = recordingPath(
                                fields.wordAudio, p.wordAudioPath, previousAudio?.wordAudioPath
                            ),
                            exampleAudioPath = recordingPath(
                                fields.exampleAudio, p.exampleAudioPath, previousAudio?.exampleAudioPath
                            ),
                            explanationAudioPath = recordingPath(
                                fields.explanationAudio, p.explanationAudioPath, previousAudio?.explanationAudioPath
                            ),
                            updatedAt = now
                        )
                        val recordedReady = imported.explanationAudioPath != null &&
                            (imported.wordAudioPath != null || imported.exampleAudioPath != null)
                        val wasRecordedReady = base.audioSignature == RECORDED_AUDIO_SIGNATURE
                        val audioInputsChanged = existing != null && !imported.hasSameAudioInputs(existing)
                        val entity = if (recordedReady != wasRecordedReady || audioInputsChanged) {
                            imported.copy(
                                wordTtsPath = null,
                                exampleTtsPath = null,
                                answerAudioPathsJson = null,
                                audioSignature = RECORDED_AUDIO_SIGNATURE.takeIf { recordedReady },
                                audioPreparedAt = now.takeIf { recordedReady }
                            )
                        } else imported
                        if (existing == null) {
                            db.cardDao().insert(entity)
                            inserted++
                        } else {
                            db.cardDao().update(entity)
                            updated++
                        }
                        if ((index + 1) % 25 == 0) reportCards("Saving cards", index + 1, total)
                    }
                    _state.value = ImportProgress(running = true, message = "Finishing import…")
                    val count = db.cardDao().countForDeck(deckInfo.id)
                    val imports = db.importDao()
                    val existingDeck = imports.deckById(deckInfo.id)
                    imports.putDeck(
                        existingDeck?.copy(
                            name = deckInfo.name, cardCount = count, archiveName = archiveName, importedAt = now
                        ) ?: DeckEntity(
                            deckInfo.id, deckInfo.name, count, archiveName, now, dailyNewLimit = deckInfo.newLimit
                        )
                    )
                    imports.selectDeck(deckInfo.id, now)
                    imports.put(
                        ImportStateEntity(
                            status = "DONE",
                            archiveName = archiveName,
                            message = "Imported $count cards",
                            cardsImported = count,
                            updatedAt = now
                        )
                    )
                }
                ImportResult(
                    cards = prepared.size,
                    inserted = inserted,
                    updated = updated,
                    deckName = deckInfo.name
                )
            }
            return@withContext result
        } catch (t: Throwable) {
            runCatching {
                db.importDao().put(
                    ImportStateEntity(
                        status = "FAILED",
                        archiveName = archiveName,
                        message = t.message ?: t::class.java.simpleName,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            throw t
        } finally {
            tempArchive.delete()
            tempDb?.delete()
        }
    }

    private fun archiveMetadata(uri: Uri): Pair<String?, Long?> {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return runCatching {
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                val bytes = if (size >= 0 && !cursor.isNull(size)) cursor.getLong(size) else null
                (if (name >= 0) cursor.getString(name) else null) to bytes?.takeIf { it > 0L }
            }
        }.getOrNull() ?: (null to null)
    }

    private fun copyArchive(input: InputStream, target: File, size: Long?) {
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        var nextUpdate = 0L
        val totalLabel = size?.let { " of ${Formatter.formatShortFileSize(context, it)}" }.orEmpty()
        FileOutputStream(target).use { output ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                copied += count
                if (copied >= nextUpdate || copied == size) {
                    _state.value = ImportProgress(
                        running = true,
                        fraction = size?.let { (copied.toFloat() / it).coerceIn(0f, 1f) },
                        message = "Copying archive · ${Formatter.formatShortFileSize(context, copied)}$totalLabel"
                    )
                    nextUpdate = copied + 1024 * 1024
                }
            }
        }
    }

    private fun reportCards(stage: String, processed: Int, total: Int) {
        _state.value = ImportProgress(
            running = true,
            fraction = processed.toFloat() / total,
            message = "$stage · $processed / $total"
        )
    }

    private fun readMediaMap(zip: ZipFile): Map<String, String> {
        val entry = zip.getEntry("media") ?: return emptyMap()
        val json = zip.getInputStream(entry).bufferedReader().use { it.readText() }
        val obj = JSONObject(json)
        val result = HashMap<String, String>()
        obj.keys().forEach { key ->
            result[obj.getString(key)] = key
        }
        return result
    }

    private fun recordingPath(declaredName: String?, extracted: String?, previous: String?): String? =
        declaredName?.let { extracted ?: previous?.takeIf(store::exists) }

    private data class Row(
        val noteId: Long,
        val guid: String,
        val cardId: Long,
        val ord: Int,
        val deckId: Long,
        val fields: DeckParser.Fields
    )

    private data class PreparedCard(
        val row: Row,
        val wordAudioPath: String?,
        val exampleAudioPath: String?,
        val explanationAudioPath: String?
    )

    private data class DeckInfo(val id: Long, val name: String, val newLimit: Int?)

    private fun readCollection(dbFile: File): Pair<List<Row>, DeckInfo> {
        return SQLiteDatabase.openDatabase(
            dbFile.path,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { sqlite ->
            val (models, decks, presets) = sqlite.rawQuery("SELECT * FROM col LIMIT 1", null).use { cursor ->
                check(cursor.moveToFirst()) { "The archive is missing Anki collection metadata" }
                val modelColumn = cursor.getColumnIndex("models")
                val models = if (modelColumn >= 0) JSONObject(cursor.getString(modelColumn) ?: "{}") else null
                val presetColumn = cursor.getColumnIndex("dconf")
                val presets = if (presetColumn < 0) null else cursor.getString(presetColumn)
                    ?.takeIf { it.isNotBlank() }?.let(::JSONObject)
                Triple(models, JSONObject(cursor.string("decks")), presets)
            }
            val layouts = mutableMapOf<Long, DeckParser.Layout>()
            val rows = mutableListOf<Row>()
            sqlite.rawQuery(
                """
                SELECT n.*, c.id AS cardId, c.ord AS cardOrd, c.did AS deckId, c.due AS position
                FROM notes n JOIN cards c ON c.nid = n.id
                """.trimIndent(),
                null
            ).use { cursor ->
                val modelColumn = cursor.getColumnIndex("mid")
                check((modelColumn >= 0) == (models != null)) { "The archive is missing Anki note-type metadata" }
                while (cursor.moveToNext()) {
                    val flds = cursor.string("flds")
                    val layout = if (models == null) {
                        DeckParser.legacyLayout(flds)
                            ?: error("Unsupported note fields without Anki note-type metadata")
                    } else {
                        val modelId = cursor.getLong(modelColumn)
                        layouts.getOrPut(modelId) { readNoteLayout(models, modelId) }
                    }
                    rows += Row(
                        noteId = cursor.long("id"),
                        guid = cursor.string("guid"),
                        cardId = cursor.long("cardId"),
                        ord = cursor.int("cardOrd"),
                        deckId = cursor.long("deckId"),
                        fields = layout.parse(flds, cursor.int("position"))
                    )
                }
            }
            check(rows.isNotEmpty()) { "The archive contains no cards" }
            val ordered = rows.sortedWith(
                compareBy<Row> { it.fields.sortIndex }
                    .thenBy { it.noteId }
                    .thenBy { it.ord }
            )
            ordered to readDeckInfo(decks, presets, ordered.first().deckId)
        }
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

    private fun readDeckInfo(decks: JSONObject, presets: JSONObject?, fallbackId: Long): DeckInfo {
        val id = if (decks.has(fallbackId.toString())) fallbackId else {
            decks.keys().asSequence().firstOrNull()?.toLongOrNull() ?: fallbackId
        }
        val deck = decks.optJSONObject(id.toString())
        val name = deck?.optString("name")
            ?.takeIf { it.isNotBlank() } ?: "Imported deck"
        val preset = deck?.optString("conf")?.let { presets?.optJSONObject(it) }
        val limit = deck?.optInt("newLimit", -1)?.takeIf { it >= 0 }
            ?: preset?.optJSONObject("new")?.optInt("perDay", -1)?.takeIf { it >= 0 }
        return DeckInfo(id, name, limit?.coerceAtMost(MAX_DAILY_NEW_LIMIT))
    }

    private fun Cursor.long(column: String): Long = getLong(getColumnIndexOrThrow(column))
    private fun Cursor.int(column: String): Int = getInt(getColumnIndexOrThrow(column))
    private fun Cursor.string(column: String): String =
        getString(getColumnIndexOrThrow(column)) ?: ""
}
