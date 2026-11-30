package com.ankibackground.audio

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * Stores extracted deck audio and generated TTS files under the app's private files directory.
 * The original .apkg is never modified.
 */
class AudioAssetStore(context: Context) {
    private val root: File = context.filesDir
    val mediaDir: File = File(root, "media").apply { mkdirs() }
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
     * Extracts one media entry from the archive. Returns the app-relative path, or null when the
     * entry is absent/unreadable.
     */
    fun storeFromZip(zip: ZipFile, entryName: String, originalName: String): String? {
        val safeName = sanitize(originalName)
        if (safeName.isBlank()) return null
        val target = File(mediaDir, safeName)
        if (target.isFile && target.length() > 0L) return relative(target)
        val entry = zip.getEntry(entryName) ?: return null
        val temp = File(mediaDir, "$safeName.part")
        return try {
            zip.getInputStream(entry).use { input ->
                FileOutputStream(temp).use { output -> input.copyTo(output) }
            }
            if (temp.length() <= 0L) {
                temp.delete()
                null
            } else {
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                relative(target)
            }
        } catch (_: Exception) {
            temp.delete()
            null
        }
    }

    fun deleteCache() {
        ttsDir.listFiles()?.forEach { it.delete() }
        mediaDir.listFiles()?.forEach { it.delete() }
    }

    private fun sanitize(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        return base.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }
}
