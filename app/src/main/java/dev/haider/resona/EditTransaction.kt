package dev.haider.resona

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

// A durable pending marker always points at a complete, fsynced original.
// A failed restore deliberately keeps both the marker and original for the next launch.
class EditTransaction(
    private val original: File, private val staged: File,
    private val input: () -> InputStream, private val output: () -> OutputStream,
    private val pending: () -> Boolean, private val mark: (Boolean) -> Unit
) {
    private fun digest(stream: InputStream): ByteArray = stream.use {
        val hash = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(65536)
        while (true) {
            val count = it.read(block)
            if (count < 0) break
            hash.update(block, 0, count)
        }
        hash.digest()
    }
    private fun matches(file: File) = digest(input()).contentEquals(digest(file.inputStream()))
    private fun writeAndCheck(file: File) {
        output().use { out -> file.inputStream().use { it.copyTo(out, 65536) } }
        check(matches(file)) { "The saved file could not be verified." }
    }
    private fun clear() {
        mark(false)
        original.delete()
    }
    fun restore() {
        if (!pending()) return
        check(original.exists()) { "Backup missing." }
        if (!matches(original)) writeAndCheck(original)
        clear()
    }
    fun save(writable: Boolean, jpeg: ByteArray) {
        check(!pending()) { "Restore the previous MP3 first." }
        check(writable) { "This file is read-only. Reselect a writable MP3 or folder in Files." }
        try {
            original.outputStream().use { file ->
                input().use { it.copyTo(file, 65536) }
                file.fd.sync()
            }
            CoverTag.replace(original, staged, jpeg)
            check(matches(original)) { "The song changed during editing. Please retry." }
            mark(true)
            try {
                writeAndCheck(staged)
            } catch (error: Exception) {
                try { restore() } catch (_: Exception) {
                    throw IOException("Save interrupted. Your original is backed up. Tap Restore.")
                }
                throw IOException("Save failed. Your original MP3 is intact.", error)
            }
            clear()
        } finally {
            staged.delete()
            if (!pending()) original.delete()
        }
    }
}
