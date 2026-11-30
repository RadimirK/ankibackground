package com.ankibackground.importer

import android.content.Context
import android.database.sqlite.SQLiteFullException
import android.net.Uri
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.text.format.Formatter
import androidx.room.withTransaction
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.hasSameAudioInputs
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.CardEntity
import com.ankibackground.data.ImportStateEntity
import com.ankibackground.data.JsonCodec
import com.ankibackground.data.RECORDED_AUDIO_SIGNATURE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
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
    val deckName: String,
    val deckCount: Int = 1
)

class ApkgImporter(
    private val context: Context,
    private val db: AppDatabase,
    private val store: AudioAssetStore,
    private val scope: CoroutineScope,
    private val usableSpace: (File) -> Long = { it.usableSpace }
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
            val deckSummary = if (result.deckCount > 1) " across ${result.deckCount} decks" else ""
            _state.value = ImportProgress(
                running = false,
                message = "Imported ${result.cards} cards$deckSummary (${result.inserted} new, ${result.updated} updated)."
            )
        } catch (cancelled: CancellationException) {
            _state.value = ImportProgress(message = "Import cancelled.")
            throw cancelled
        } catch (failure: Exception) {
            _state.value = ImportProgress(
                running = false,
                message = "Import failed: ${failure.message ?: failure::class.java.simpleName}",
                error = failure.message ?: failure::class.java.simpleName
            )
        }
    }

    suspend fun import(uri: Uri, displayName: String?): ImportResult = withContext(Dispatchers.IO) {
        store.withExclusiveAccess { importLocked(uri, displayName) }
    }

    private suspend fun importLocked(uri: Uri, displayName: String?): ImportResult {
        val scope = currentCoroutineContext()
        val (providerName, archiveSize) = archiveMetadata(uri)
        val archiveName = displayName ?: providerName ?: "deck.apkg"
        val newMedia = mutableSetOf<File>()
        var scratch: File? = null
        var committed = false
        try {
            db.importDao().put(
                ImportStateEntity(
                    status = "RUNNING",
                    archiveName = archiveName,
                    message = "Reading archive…",
                    updatedAt = System.currentTimeMillis()
                )
            )
            _state.value = ImportProgress(running = true, message = "Reading archive…")
            check(db.sessionDao().get()?.active != true) { "Finish the current session before importing a deck." }

            val cacheDir = context.cacheDir
            // A process exit can interrupt cleanup of a previous import.
            cacheDir.listFiles()?.filter { it.isDirectory && it.name.startsWith(SCRATCH_PREFIX) }
                ?.forEach { it.deleteRecursively() }
            requireSpace(cacheDir, archiveSize ?: 0L)
            val staging = Files.createTempDirectory(cacheDir.toPath(), SCRATCH_PREFIX).toFile()
            scratch = staging
            val archive = File(staging, "archive.apkg")
            context.contentResolver.openInputStream(uri)?.use { input ->
                copyFile(input, archive, archiveSize) { copied ->
                    scope.ensureActive()
                    reportCopy(copied, archiveSize)
                }
            } ?: error("Could not open the selected file")

            val (collection, prepared) = ZipFile(archive).use { zip ->
                check(zip.getEntry("collection.anki21b") == null) {
                    "Export this deck from Anki with Support older Anki versions enabled, then import it again."
                }
                val collectionEntry = zip.getEntry("collection.anki21")
                    ?: zip.getEntry("collection.anki2")
                    ?: error("The archive does not contain an Anki card database.")
                _state.value = ImportProgress(running = true, message = "Reading card database…")
                val collectionFile = File(staging, "collection.sqlite")
                zip.getInputStream(collectionEntry).use { input ->
                    copyFile(input, collectionFile, collectionEntry.size.takeIf { it >= 0 }) { scope.ensureActive() }
                }

                val collection = readAnkiCollection(collectionFile) { scope.ensureActive() }
                collectionFile.delete()
                val mediaMap = readMediaMap(zip)
                val extractedMedia = mutableMapOf<String, String?>()
                fun extractMedia(name: String?): String? {
                    val entry = name?.let(mediaMap::get)?.let(zip::getEntry) ?: return null
                    if (name !in extractedMedia) {
                        requireSpace(store.mediaDir, entry.size.coerceAtLeast(0L))
                        extractedMedia[name] = store.storeFromZip(zip, entry.name, name) { newMedia.add(it) }
                    }
                    return extractedMedia[name]
                }

                val prepared = collection.rows.mapIndexed { index, row ->
                    scope.ensureActive()
                    PreparedCard(
                        row,
                        extractMedia(row.fields.wordAudio),
                        extractMedia(row.fields.exampleAudio),
                        extractMedia(row.fields.explanationAudio)
                    ).also {
                        if (index % 25 == 0 || index == collection.rows.lastIndex) {
                            reportCards("Extracting cards and audio", index + 1, collection.rows.size)
                        }
                    }
                }
                collection to prepared
            }
            if (staging.deleteRecursively()) scratch = null
            // Check for cancellation during the transaction and retain the commit outcome before cleanup.
            return withContext(NonCancellable) {
                val result = db.withTransaction {
                    saveCollection(collection, prepared, archiveName) { scope.ensureActive() }
                }
                committed = true
                result
            }
        } catch (failure: Exception) {
            if (committed) throw failure
            // Free up staging space before recording failures, including when SQLite ran out of space.
            newMedia.removeAll { it.delete() }
            if (scratch?.deleteRecursively() == true) scratch = null
            val reported = if (failure.isOutOfSpace() && failure !is ImportSpaceException) {
                ImportSpaceException("There is not enough free storage to import this deck.", failure)
            } else failure
            withContext(NonCancellable) {
                runCatching {
                    db.importDao().put(
                        ImportStateEntity(
                            status = "FAILED",
                            archiveName = archiveName,
                            message = reported.message ?: reported::class.java.simpleName,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            }
            throw reported
        } finally {
            if (!committed) newMedia.forEach { it.delete() }
            scratch?.deleteRecursively()
        }
    }

    private suspend fun saveCollection(
        collection: AnkiCollection,
        prepared: List<PreparedCard>,
        archiveName: String,
        checkActive: () -> Unit
    ): ImportResult {
        checkActive()
        check(db.sessionDao().get()?.active != true) { "Finish the current session before importing a deck." }
        val cards = db.cardDao()
        val imports = db.importDao()
        val reviewDao = db.reviewDao()
        val now = System.currentTimeMillis()
        var inserted = 0
        val affectedDecks = collection.decks.keys.toMutableSet()
        reportCards("Saving cards", 0, prepared.size)
        for ((index, item) in prepared.withIndex()) {
            checkActive()
            val row = item.row
            val deck = collection.decks.getValue(row.deckId)
            val sourceKey = "${row.guid}:${row.ord}"
            val existing = cards.bySourceKey(sourceKey)
            existing?.let { affectedDecks.add(it.deckId) }
            val fields = row.fields
            val definitionsJson = JsonCodec.encodeList(fields.definitions)
            val formsJson = JsonCodec.encodeList(fields.forms)
            val history = collection.reviews[row.cardId].orEmpty()
            val base = existing ?: CardEntity(
                sourceKey = sourceKey,
                noteId = row.noteId,
                ankiCardId = row.cardId,
                guid = row.guid,
                sortIndex = fields.sortIndex,
                word = fields.word,
                front = fields.front,
                formsJson = formsJson,
                definitionsJson = definitionsJson,
                example = fields.example,
                translation = fields.translation,
                sourceLanguage = fields.sourceLanguage
            )
            val canApplySourceSchedule = existing == null || existing.hasNoStudyProgress()
            val scheduled = if (canApplySourceSchedule) {
                row.schedule?.applyTo(
                    base, collection.calendar, history, deck.learningStepCount, deck.relearningStepCount,
                    deck.historicalRetention
                ) ?: base
            } else base

            // Keep the existing recording when a declared asset is missing from the
            // archive. Removing the sound tag explicitly clears the recording.
            val previousAudio = existing?.takeIf { it.sourceLanguage == fields.sourceLanguage }
            val imported = scheduled.copy(
                deckId = deck.id,
                noteId = row.noteId,
                ankiCardId = row.cardId,
                sortIndex = fields.sortIndex,
                word = fields.word,
                front = fields.front,
                formsJson = formsJson,
                definitionsJson = definitionsJson,
                example = fields.example,
                translation = fields.translation,
                sourceLanguage = fields.sourceLanguage,
                wordAudioPath = recordingPath(fields.wordAudio, item.wordAudioPath, previousAudio?.wordAudioPath),
                exampleAudioPath = recordingPath(fields.exampleAudio, item.exampleAudioPath, previousAudio?.exampleAudioPath),
                explanationAudioPath = recordingPath(
                    fields.explanationAudio, item.explanationAudioPath, previousAudio?.explanationAudioPath
                ),
                updatedAt = now
            )
            val recordedReady = imported.explanationAudioPath != null &&
                (imported.wordAudioPath != null || imported.exampleAudioPath != null)
            val audioInputsChanged = existing != null && !imported.hasSameAudioInputs(existing)
            val entity = if (recordedReady != (base.audioSignature == RECORDED_AUDIO_SIGNATURE) || audioInputsChanged) {
                imported.copy(
                    wordTtsPath = null,
                    exampleTtsPath = null,
                    answerAudioPathsJson = null,
                    audioSignature = RECORDED_AUDIO_SIGNATURE.takeIf { recordedReady },
                    audioPreparedAt = now.takeIf { recordedReady },
                    audioPreparationError = null
                )
            } else imported
            val saved = if (existing == null) {
                inserted++
                entity.copy(id = cards.insert(entity))
            } else {
                cards.update(entity)
                entity
            }
            for ((reviewIndex, review) in history.withIndex()) {
                checkActive()
                val event = review.toEntity(
                    saved, collection.calendar, history.getOrNull(reviewIndex - 1), history.getOrNull(reviewIndex + 1)
                )
                reviewDao.insert(event)
            }
            if ((index + 1) % 25 == 0) reportCards("Saving cards", index + 1, prepared.size)
        }

        _state.value = ImportProgress(running = true, message = "Finishing import…")
        for (deckId in affectedDecks) {
            val incoming = collection.decks[deckId]
            val count = cards.countForDeck(deckId)
            val existing = imports.deckById(deckId)
            if (incoming != null) {
                imports.putDeck(
                    existing?.copy(
                        name = incoming.name,
                        cardCount = count,
                        archiveName = archiveName,
                        importedAt = now,
                        learningSteps = existing.learningSteps ?: incoming.learningSteps,
                        relearningSteps = existing.relearningSteps ?: incoming.relearningSteps
                    ) ?: incoming.toEntity(count, archiveName, now)
                )
            } else if (existing != null && existing.cardCount != count) {
                imports.putDeck(existing.copy(cardCount = count))
            }
        }

        val primaryDeck = collection.decks.getValue(collection.rows.first().deckId)
        imports.selectDeck(primaryDeck.id, now)
        val total = prepared.size
        val deckCount = collection.decks.size
        val summary = if (deckCount > 1) "Imported $total cards across $deckCount decks" else "Imported $total cards"
        imports.put(
            ImportStateEntity(
                status = "DONE", archiveName = archiveName, message = summary, cardsImported = total, updatedAt = now
            )
        )
        checkActive()
        return ImportResult(total, inserted, total - inserted, primaryDeck.name, deckCount)
    }

    private fun CardEntity.hasNoStudyProgress(): Boolean =
        isNew && reps == 0 && lapses == 0 && due == 0L && lastReview == null &&
            introducedOn == null && !suspended

    private fun archiveMetadata(uri: Uri): Pair<String?, Long?> {
        if (uri.scheme == "file") {
            val file = uri.path?.let(::File)
            return file?.name to file?.length()?.takeIf { it > 0L }
        }
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return runCatching {
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                cursor.stringOrNull(OpenableColumns.DISPLAY_NAME) to
                    cursor.longOrNull(OpenableColumns.SIZE)?.takeIf { it > 0L }
            }
        }.getOrNull() ?: (null to null)
    }

    private fun copyFile(input: InputStream, target: File, size: Long?, onProgress: (Long) -> Unit) {
        val directory = checkNotNull(target.parentFile)
        requireSpace(directory, size ?: 0L)
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        var nextUpdate = 0L
        target.outputStream().use { output ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (size == null || copied + count > size) requireSpace(directory, count.toLong())
                output.write(buffer, 0, count)
                copied += count
                if (copied >= nextUpdate || copied == size) {
                    onProgress(copied)
                    nextUpdate = copied + 1024 * 1024
                }
            }
        }
    }

    private fun requireSpace(directory: File, needed: Long) {
        if (usableSpace(directory) < needed) {
            val label = Formatter.formatShortFileSize(context, needed)
            throw ImportSpaceException("There is not enough free storage to import this deck. This step needs $label.")
        }
    }

    private fun Throwable.isOutOfSpace(): Boolean = generateSequence(this) { it.cause }.any {
        it is SQLiteFullException || it is ImportSpaceException ||
            (it is ErrnoException && it.errno == OsConstants.ENOSPC) ||
            (it is IOException && it.message?.contains("No space left on device", ignoreCase = true) == true)
    }

    private fun reportCopy(copied: Long, size: Long?) {
        val totalLabel = size?.takeIf { it > 0 }?.let {
            " of ${Formatter.formatShortFileSize(context, it)}"
        }.orEmpty()
        _state.value = ImportProgress(
            running = true,
            fraction = size?.takeIf { it > 0 }?.let { (copied.toFloat() / it).coerceIn(0f, 1f) },
            message = "Copying archive · ${Formatter.formatShortFileSize(context, copied)}$totalLabel"
        )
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
        return obj.keys().asSequence().associateBy(obj::getString)
    }

    private fun recordingPath(declaredName: String?, extracted: String?, previous: String?): String? =
        declaredName?.let { extracted ?: previous?.takeIf(store::exists) }

    private data class PreparedCard(
        val row: AnkiCollectionCard,
        val wordAudioPath: String?,
        val exampleAudioPath: String?,
        val explanationAudioPath: String?
    )

    private class ImportSpaceException(message: String, cause: Throwable? = null) : IOException(message, cause)

    private companion object {
        const val SCRATCH_PREFIX = "apkg-import-"
    }
}
