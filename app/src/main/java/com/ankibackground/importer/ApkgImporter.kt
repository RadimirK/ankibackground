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

                val mediaMap = readMediaMap(zip)
                val rows = readRows(tempDb)
                if (rows.isEmpty()) error("The archive contains no cards")
                val total = rows.size
                val deckInfo = readDeckInfo(tempDb, rows.firstOrNull()?.deckId ?: 0L)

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
                    val fields = DeckParser.parse(row.flds, row.sortIndexFallback)
                    prepared += PreparedCard(
                        row = row,
                        fields = fields,
                        wordAudioPath = extractMedia(fields.wordAudio),
                        exampleAudioPath = extractMedia(fields.exampleAudio)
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
                    for ((index, p) in prepared.withIndex()) {
                        val definitionsJson = JsonCodec.encodeList(p.fields.definitions)
                        val formsJson = JsonCodec.encodeList(p.fields.forms)
                        val sourceKey = "${p.row.guid}:${p.row.ord}"
                        val existing = db.cardDao().bySourceKey(sourceKey)

                        val base = existing ?: CardEntity(
                            sourceKey = sourceKey,
                            noteId = p.row.noteId,
                            ankiCardId = p.row.cardId,
                            guid = p.row.guid,
                            sortIndex = p.fields.sortIndex,
                            word = p.fields.word,
                            front = p.fields.front,
                            formsJson = formsJson,
                            definitionsJson = definitionsJson,
                            example = p.fields.example,
                            translation = p.fields.translation
                        )
                        // Keep the existing recording when a declared asset is missing from the
                        // archive. Removing the sound tag explicitly clears the recording.
                        val imported = base.copy(
                            deckId = deckInfo.id,
                            sourceKey = sourceKey,
                            noteId = p.row.noteId,
                            ankiCardId = p.row.cardId,
                            guid = p.row.guid,
                            sortIndex = p.fields.sortIndex,
                            word = p.fields.word,
                            front = p.fields.front,
                            formsJson = formsJson,
                            definitionsJson = definitionsJson,
                            example = p.fields.example,
                            translation = p.fields.translation,
                            wordAudioPath = p.fields.wordAudio?.let { p.wordAudioPath ?: base.wordAudioPath },
                            exampleAudioPath = p.fields.exampleAudio?.let { p.exampleAudioPath ?: base.exampleAudioPath },
                            updatedAt = now
                        )
                        val entity = if (existing != null && !imported.hasSameAudioInputs(existing)) {
                            imported.copy(
                                wordTtsPath = null,
                                exampleTtsPath = null,
                                answerAudioPathsJson = null,
                                audioSignature = null,
                                audioPreparedAt = null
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
                    val count = db.cardDao().count()
                    db.importDao().putDeck(
                        DeckEntity(
                            id = deckInfo.id,
                            name = deckInfo.name,
                            cardCount = count,
                            archiveName = archiveName,
                            importedAt = now
                        )
                    )
                    db.importDao().put(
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

    private data class Row(
        val noteId: Long,
        val guid: String,
        val flds: String,
        val cardId: Long,
        val ord: Int,
        val deckId: Long,
        val sortIndexFallback: Int
    )

    private data class PreparedCard(
        val row: Row,
        val fields: DeckParser.Fields,
        val wordAudioPath: String?,
        val exampleAudioPath: String?
    )

    private fun readRows(dbFile: File): List<Row> {
        val sqlite = SQLiteDatabase.openDatabase(
            dbFile.path,
            null,
            SQLiteDatabase.OPEN_READONLY
        )
        try {
            val rows = mutableListOf<Row>()
            sqlite.rawQuery(
                """
                SELECT n.id AS noteId, n.guid AS guid, n.flds AS flds,
                       c.id AS cardId, c.ord AS ord, c.did AS did, c.due AS due
                FROM notes n JOIN cards c ON c.nid = n.id
                """.trimIndent(),
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    rows += Row(
                        noteId = cursor.long("noteId"),
                        guid = cursor.string("guid"),
                        flds = cursor.string("flds"),
                        cardId = cursor.long("cardId"),
                        ord = cursor.int("ord"),
                        deckId = cursor.long("did"),
                        sortIndexFallback = cursor.int("due")
                    )
                }
            }
            return rows.sortedWith(
                compareBy<Row> { DeckParser.parse(it.flds, it.sortIndexFallback).sortIndex }
                    .thenBy { it.noteId }
                    .thenBy { it.ord }
            )
        } finally {
            sqlite.close()
        }
    }

    private data class DeckInfo(val id: Long, val name: String)

    private fun readDeckInfo(dbFile: File, fallbackId: Long): DeckInfo {
        val sqlite = SQLiteDatabase.openDatabase(
            dbFile.path,
            null,
            SQLiteDatabase.OPEN_READONLY
        )
        try {
            sqlite.rawQuery("SELECT decks FROM col LIMIT 1", null).use { cursor ->
                if (cursor.moveToFirst()) {
                    val obj = JSONObject(cursor.getString(0))
                    val id = if (obj.has(fallbackId.toString())) fallbackId else {
                        obj.keys().asSequence().firstOrNull()?.toLongOrNull() ?: fallbackId
                    }
                    val name = obj.optJSONObject(id.toString())?.optString("name")
                        ?.takeIf { it.isNotBlank() } ?: "Imported deck"
                    return DeckInfo(id, name)
                }
            }
        } finally {
            sqlite.close()
        }
        return DeckInfo(fallbackId, "Imported deck")
    }

    private fun Cursor.long(column: String): Long = getLong(getColumnIndexOrThrow(column))
    private fun Cursor.int(column: String): Int = getInt(getColumnIndexOrThrow(column))
    private fun Cursor.string(column: String): String =
        getString(getColumnIndexOrThrow(column)) ?: ""
}
