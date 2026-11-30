package com.ankibackground.audio

import android.content.Context
import android.util.LruCache
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Stores extracted deck audio and generated TTS files under the app's private files directory.
 * The original .apkg is never modified.
 */
class AudioAssetStore(context: Context) {
    private val root: File = context.filesDir.canonicalFile
    private val maintenance = Mutex()
    private val finishAudio = context.getSharedPreferences("finish_audio", Context.MODE_PRIVATE)
    private val legacyMediaDir: File = File(root, "media")
    val mediaDir: File = File(root, "media-sha256").apply { mkdirs() }
    val ttsDir: File = File(root, "tts").apply { mkdirs() }
    private val audioDirs = listOf(mediaDir, legacyMediaDir, ttsDir)
    private val wavValidation = LruCache<File, WavValidation>(4096)

    // Imports and TTS preparation publish completed files by moving them into these directories.
    internal fun directoryModificationTimes(): List<Long> = audioDirs.map { it.lastModified() }

    fun absolute(relativePath: String?): File? {
        if (relativePath.isNullOrBlank()) return null
        val file = File(root, relativePath).absoluteFile
        return file.takeIf {
            it.parentFile?.let(audioDirs::contains) == true && it.isFile &&
                it.length() > 0L && it.canonicalFile == it
        }
    }

    fun exists(relativePath: String?): Boolean = absolute(relativePath) != null

    fun generated(relativePath: String?): File? {
        val file = absolute(relativePath) ?: return null
        val attributes = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        } catch (_: IOException) {
            return null
        }
        val bytes = attributes.size()
        val modifiedAt = attributes.lastModifiedTime()
        val cached = wavValidation.get(file)
        if (cached != null && cached.bytes == bytes && cached.modifiedAt == modifiedAt) {
            return file.takeIf { cached.valid }
        }
        val valid = file.isValidWav()
        wavValidation.put(file, WavValidation(bytes, modifiedAt, valid))
        return file.takeIf { valid }
    }

    private data class WavValidation(val bytes: Long, val modifiedAt: FileTime, val valid: Boolean)

    fun relative(file: File): String = file.relativeTo(root).path

    fun ttsFile(cacheKey: String): File = File(ttsDir, "$cacheKey.wav")

    internal fun rememberFinishAudio(phrase: String, path: String) {
        check(finishAudio.edit().putString(phrase, path).commit()) {
            "Could not save the end-of-session audio reference."
        }
    }

    internal fun savedFinishAudio(phrase: String): File? =
        generated(finishAudio.getString(phrase, null))

    internal fun savedFinishPaths(): List<String> = finishAudio.all.values.filterIsInstance<String>()

    /**
     * Reuses an identical recording or stores it under its content hash. Existing card recordings
     * stay available until the import commits. Returns null for a missing or empty entry.
     */
    fun storeFromZip(
        zip: ZipFile,
        entryName: String,
        originalName: String,
        onNewFile: (File) -> Unit = {}
    ): String? {
        val entry = zip.getEntry(entryName)?.takeUnless { it.isDirectory } ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        val temp = File.createTempFile("import-", ".part", mediaDir)
        return try {
            DigestInputStream(zip.getInputStream(entry), digest).use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            if (temp.length() == 0L) return null

            val contents = digest.digest()
            val originalBasename = originalName.substringAfterLast('/').substringAfterLast('\\')
            val legacyName = originalBasename.replace(LEGACY_UNSAFE_CHARACTER, "_")
            val legacy = File(legacyMediaDir, legacyName)
            if (legacy.isFile && legacy.length() == temp.length() && hasDigest(legacy, contents)) {
                return relative(legacy)
            }

            val hash = contents.joinToString("") { "%02x".format(it) }
            val extension = originalBasename.substringAfterLast('.', "")
                .takeIf { MEDIA_EXTENSION.matches(it) }
                ?.lowercase(Locale.ROOT)
            val filename = if (extension == null) hash else "$hash.$extension"
            val target = File(mediaDir, filename)
            if (!target.isFile || target.length() != temp.length()) {
                val existed = target.exists()
                Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
                if (!existed) onNewFile(target)
            }
            relative(target)
        } finally {
            temp.delete()
        }
    }

    /** Keep file publication, reference changes and cleanup in one process-wide critical section. */
    suspend fun <T> withExclusiveAccess(block: suspend () -> T): T = maintenance.withLock {
        block()
    }

    private fun files() = audioDirs.flatMap { directory ->
        directory.listFiles().orEmpty().filter { it.isFile && it.canonicalFile == it.absoluteFile }
    }

    fun storageBytes(): Long = files().sumOf(File::length)

    internal fun deleteUnreferenced(referencedPaths: Set<String>): Long {
        var removedBytes = 0L
        for (file in files()) {
            if (relative(file) in referencedPaths) continue
            val size = file.length()
            if (file.delete()) {
                wavValidation.remove(file)
                removedBytes += size
            }
        }
        return removedBytes
    }

    private fun hasDigest(file: File, expected: ByteArray): Boolean = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().contentEquals(expected)
    } catch (_: IOException) {
        false
    }

    private companion object {
        val LEGACY_UNSAFE_CHARACTER = Regex("[^A-Za-z0-9._-]")
        val MEDIA_EXTENSION = Regex("[A-Za-z0-9]{1,16}")
    }
}
