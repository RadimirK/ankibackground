package com.ankibackground.backup

import android.content.Context
import androidx.room.withTransaction
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.audioPaths
import com.ankibackground.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@Serializable
private data class BackupInfo(val format: Int, val settings: AppSettings, val hasTts: Boolean)

internal class PortableBackup(
    private val context: Context,
    private val db: AppDatabase,
    private val store: AudioAssetStore,
    private val settings: SettingsRepository
) {
    private val codec = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    suspend fun export(output: OutputStream, includeTts: Boolean) = withContext(Dispatchers.IO) {
        store.withExclusiveAccess {
            ZipOutputStream(output.buffered()).use { zip ->
                val paths = linkedSetOf<String>()
                val info = BackupInfo(1, settings.current(), includeTts)
                zip.putNextEntry(ZipEntry("backup.json"))
                zip.write(codec.encodeToString(info).toByteArray())
                zip.closeEntry()
                db.withTransaction {
                    check(db.sessionDao().get()?.active != true) { "Finish the current session before exporting." }
                    zip.putNextEntry(ZipEntry("decks.jsonl"))
                    for (deck in db.importDao().allDecks()) zip.line(codec.encodeToString(deck))
                    zip.closeEntry()
                    writeCards(zip, includeTts, paths)
                    writeReviews(zip)
                }
                for (path in paths) {
                    val file = audioFile(path)
                    check(file.isFile) { "Missing audio file: ${file.name}. Prepare audio or reimport the deck." }
                    zip.putNextEntry(ZipEntry("audio/$path"))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                // ZipOutputStream also writes a valid directory when closing after an exception.
                // Only a completely written backup can replace a study library.
                zip.putNextEntry(ZipEntry("complete"))
                zip.closeEntry()
            }
        }
    }

    private suspend fun writeCards(zip: ZipOutputStream, includeTts: Boolean, paths: MutableSet<String>) {
        zip.putNextEntry(ZipEntry("cards.jsonl"))
        var lastId = Long.MIN_VALUE
        while (true) {
            val cards = db.cardDao().backupBatch(lastId)
            if (cards.isEmpty()) break
            for (card in cards) {
                val stored = if (includeTts) card else card.withoutTts()
                paths.addAll(stored.audioPaths())
                zip.line(codec.encodeToString(stored))
            }
            lastId = cards.last().id
        }
        zip.closeEntry()
    }

    private suspend fun writeReviews(zip: ZipOutputStream) {
        zip.putNextEntry(ZipEntry("reviews.jsonl"))
        var after = Long.MIN_VALUE
        while (true) {
            val batch = db.reviewDao().backupBatch(after)
            if (batch.isEmpty()) break
            for (review in batch) zip.line(codec.encodeToString(review))
            after = db.reviewDao().backupRowId(batch.last().presentationId)
        }
        zip.closeEntry()
    }

    private fun ZipOutputStream.line(value: String) {
        write(value.toByteArray())
        write(10)
    }

    suspend fun restore(input: InputStream) = withContext(Dispatchers.IO) {
        val temp = File.createTempFile("restore-", ".zip", context.cacheDir)
        try {
            temp.outputStream().use { input.copyTo(it) }
            ZipFile(temp).use { zip ->
                require(zip.getEntry("complete")?.size == 0L) { "Backup did not finish writing." }
                val info = zip.getInputStream(requireNotNull(zip.getEntry("backup.json")) { "Missing backup manifest." })
                    .bufferedReader().use { codec.decodeFromString<BackupInfo>(it.readText()) }
                require(info.format == 1) { "Unsupported backup version." }
                store.withExclusiveAccess {
                    restoreTablesAndAudio(zip, info)
                    try {
                        applyPendingSettings()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        throw IllegalStateException("Study data restored. Settings will be applied when the app next starts.", e)
                    }
                }
            }
        } finally {
            temp.delete()
        }
    }

    private suspend fun restoreTablesAndAudio(zip: ZipFile, info: BackupInfo) {
        val created = mutableListOf<File>()
        val caller = currentCoroutineContext()
        var committed = false
        try {
            withContext(NonCancellable) {
                db.withTransaction {
                    caller.ensureActive()
                    check(db.sessionDao().get()?.active != true) { "Finish the current session before restoring." }
                    val conn = db.openHelper.writableDatabase
                    for (table in listOf("reviews", "cards", "decks", "session_state", "import_state", "preparation_runs")) {
                        conn.execSQL("DELETE FROM $table")
                    }
                    val deckIds = mutableSetOf<Long>()
                    zip.rows<DeckEntity>("decks.jsonl") { deck ->
                        require(deckIds.add(deck.id)) { "Duplicate deck ID in backup." }
                        db.importDao().putDeck(deck)
                    }
                    val cardIds = mutableSetOf<Long>()
                    val paths = linkedSetOf<String>()
                    zip.rows<CardEntity>("cards.jsonl") { card ->
                        caller.ensureActive()
                        require(card.id > 0 && card.deckId in deckIds && cardIds.add(card.id)) { "Invalid card or deck ID in backup." }
                        paths.addAll(card.audioPaths())
                        db.cardDao().insert(card)
                    }
                    zip.rows<ReviewEntity>("reviews.jsonl") { review ->
                        caller.ensureActive()
                        require(review.cardId in cardIds && db.reviewDao().insert(review) != -1L) { "Invalid review in backup." }
                    }
                    for (path in paths) {
                        caller.ensureActive()
                        val target = audioFile(path)
                        val entry = requireNotNull(zip.getEntry("audio/$path")) { "Missing recording in backup: $path" }
                        require(!entry.isDirectory && entry.size > 0) { "Empty recording: $path" }
                        val checksum = java.util.zip.CRC32()
                        fun readAudio(): InputStream = java.util.zip.CheckedInputStream(zip.getInputStream(entry), checksum)
                        if (target.exists()) {
                            val original = target.inputStream().use(::digest)
                            require(readAudio().use(::digest).contentEquals(original)) { "Recording conflicts with existing file: $path" }
                        } else {
                            target.parentFile?.mkdirs()
                            val partial = File.createTempFile("restore-", ".part", target.parentFile)
                            try {
                                readAudio().use { source -> partial.outputStream().use { source.copyTo(it) } }
                                require(partial.length() == entry.size && checksum.value == entry.crc) { "Damaged recording: $path" }
                                Files.move(partial.toPath(), target.toPath())
                                created.add(target)
                            } finally {
                                partial.delete()
                            }
                        }
                        require(checksum.value == entry.crc) { "Damaged recording: $path" }
                    }
                    db.importDao().saveRestoredSettings(PendingRestoreSettings(settingsJson = codec.encodeToString(info.settings)))
                    caller.ensureActive()
                }
                committed = true
            }
        } catch (failure: Throwable) {
            if (!committed) created.forEach { it.delete() }
            throw failure
        }
    }

    // The marker and restored study tables commit together. Startup retries a pending preferences write.
    suspend fun applyPendingSettings() {
        db.withTransaction {
            val pending = db.importDao().pendingSettings() ?: return@withTransaction
            settings.restore(codec.decodeFromString<AppSettings>(pending.settingsJson))
            db.importDao().appliedSettings()
        }
    }

    private suspend inline fun <reified T> ZipFile.rows(name: String, consume: (T) -> Unit) {
        val entry = requireNotNull(getEntry(name)) { "Missing $name in backup." }
        val sum = java.util.zip.CRC32()
        java.util.zip.CheckedInputStream(getInputStream(entry), sum).bufferedReader().use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                consume(codec.decodeFromString<T>(line))
            }
        }
        require(sum.value == entry.crc) { "Damaged backup table: $name" }
    }

    private fun audioFile(path: String): File {
        val pieces = path.split('/')
        require(pieces.size == 2 && pieces[0] in setOf("media", "media-sha256", "tts") &&
            pieces[1].isNotBlank() && pieces[1] !in setOf(".", "..") && !pieces[1].contains('\\'))
        val file = File(context.filesDir, path)
        require(file.canonicalFile == File(context.filesDir.canonicalFile, path))
        return file
    }

    private fun digest(input: InputStream): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        DigestInputStream(input, md).use { stream ->
            val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
            while (stream.read(bytes) >= 0) { /* consume */ }
        }
        return md.digest()
    }

    private fun CardEntity.withoutTts() = copy(
        wordTtsPath = null, exampleTtsPath = null, answerAudioPathsJson = null,
        audioSignature = audioSignature?.takeIf { it == RECORDED_AUDIO_SIGNATURE },
        audioPreparedAt = audioPreparedAt?.takeIf { audioSignature == RECORDED_AUDIO_SIGNATURE }
    )
}
