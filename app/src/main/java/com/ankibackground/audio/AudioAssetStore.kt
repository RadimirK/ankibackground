package com.ankibackground.audio

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Stores extracted deck audio and generated TTS files under the app's private files directory.
 * The original .apkg is never modified.
 */
class AudioAssetStore(context: Context) {
    private val root: File = context.filesDir
    private val legacyMediaDir: File = File(root, "media")
    val mediaDir: File = File(root, "media-sha256").apply { mkdirs() }
    val ttsDir: File = File(root, "tts").apply { mkdirs() }

    fun absolute(relativePath: String?): File? {
        if (relativePath.isNullOrBlank()) return null
        val file = File(root, relativePath)
        return if (file.isFile) file else null
    }

    fun exists(relativePath: String?): Boolean = absolute(relativePath) != null

    fun relative(file: File): String = file.relativeTo(root).path

    fun ttsFile(cacheKey: String): File = File(ttsDir, "$cacheKey.wav")

    /**
     * Reuses an identical recording or stores it under its content hash. Existing card recordings
     * stay available until the import commits. Returns null for a missing or empty entry.
     */
    fun storeFromZip(zip: ZipFile, entryName: String, originalName: String): String? {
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
                Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
            }
            relative(target)
        } finally {
            temp.delete()
        }
    }

    fun deleteCache() {
        ttsDir.listFiles()?.forEach { it.delete() }
        mediaDir.listFiles()?.forEach { it.delete() }
        legacyMediaDir.listFiles()?.forEach { it.delete() }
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
