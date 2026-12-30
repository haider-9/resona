package dev.haider.resona

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.content.ContentUris
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest

data class Track(
    val uri: Uri, val title: String, val artist: String, val album: String,
    val genre: String = "", val composer: String = "", val folder: String = "",
    val indexed: Boolean = true
)

fun decode(bytes: ByteArray, limit: Int): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val side = maxOf(info.size.width, info.size.height)
        if (side > limit) decoder.setTargetSize(
            (info.size.width.toLong() * limit / side).toInt().coerceAtLeast(1),
            (info.size.height.toLong() * limit / side).toInt().coerceAtLeast(1)
        )
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

fun InputStream.limitedBytes(maxBytes: Int = 16 * 1024 * 1024): ByteArray {
    val result = ByteArrayOutputStream()
    val block = ByteArray(32768)
    while (true) {
        val count = read(block)
        if (count < 0) break
        if (result.size() + count > maxBytes) throw IOException("Image too large. Choose a smaller one.")
        result.write(block, 0, count)
    }
    return result.toByteArray()
}

class CoverStore(private val context: Context) {
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val original = File(context.filesDir, "original.mp3")
    private val staged = File(context.cacheDir, "edited.mp3")
    val recovery: Uri? get() = prefs.getString("pending", null)?.let(Uri::parse)

    fun library(): List<Track> {
        val list = JSONArray(prefs.getString("songs", "[]")!!)
        return List(list.length()) {
            val item = list.getJSONObject(it)
            Track(Uri.parse(item.getString("uri")), item.getString("title"),
                item.getString("artist"), item.getString("album"),
                item.optString("genre"), item.optString("composer"), item.optString("folder"),
                indexed = item.has("folder"))
        }
    }

    fun persist(tracks: List<Track>) {
        val list = JSONArray()
        tracks.forEach { track ->
            list.put(JSONObject().put("uri", track.uri.toString()).put("title", track.title)
                .put("artist", track.artist).put("album", track.album)
                .put("genre", track.genre).put("composer", track.composer)
                .apply { if (track.indexed) put("folder", track.folder) })
        }
        prefs.edit().putString("songs", list.toString()).apply()
    }

    fun import(uri: Uri): Track {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return readTrack(uri)
    }

    private fun folder(uri: Uri): String {
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
        if (uri.authority == "com.android.externalstorage.documents") {
            val path = id.substringAfter(':', "")
            return path.substringBeforeLast('/', "").ifBlank { id.substringBefore(':') }
        }
        // Media document IDs are opaque. Ask the provider for a relative path if it exposes one.
        val media = if (uri.authority == "com.android.providers.media.documents" && id.startsWith("audio:")) {
            id.substringAfter(':').toLongOrNull()?.let { ContentUris.withAppendedId(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it) }
        } else null
        return listOfNotNull(uri, media).firstNotNullOfOrNull { candidate ->
            runCatching {
                val field = MediaStore.MediaColumns.RELATIVE_PATH
                resolver.query(candidate, arrayOf(field), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(field))?.trim('/')
                        ?.takeIf(String::isNotBlank) else null
                }
            }.getOrNull()
        }.orEmpty()
    }

    fun readTrack(uri: Uri): Track {
        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, uri)
            fun field(key: Int) = reader.extractMetadata(key)?.trim().orEmpty()
            require(field(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) == "audio/mpeg" ||
                filename?.endsWith(".mp3", true) == true) { "Choose an MP3 file." }
            return Track(uri, field(MediaMetadataRetriever.METADATA_KEY_TITLE).ifEmpty {
                filename?.substringBeforeLast('.') ?: "Untitled"
            }, field(MediaMetadataRetriever.METADATA_KEY_ARTIST), field(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                field(MediaMetadataRetriever.METADATA_KEY_GENRE), field(MediaMetadataRetriever.METADATA_KEY_COMPOSER),
                folder(uri))
        } finally { reader.release() }
    }

    fun artwork(uri: Uri, limit: Int): Bitmap? {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, uri)
            return reader.embeddedPicture?.let { decode(it, limit) }
        } finally { reader.release() }
    }

    private fun input(uri: Uri) = resolver.openInputStream(uri) ?: throw IOException("File unavailable")
    fun image(uri: Uri) = decode(input(uri).use { it.limitedBytes() }, 1200)

    private fun digest(source: InputStream): ByteArray = source.use {
        val hash = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(65536)
        while (true) {
            val count = it.read(block)
            if (count < 0) break
            hash.update(block, 0, count)
        }
        hash.digest()
    }

    private fun matches(uri: Uri, file: File) = digest(input(uri)).contentEquals(digest(file.inputStream()))

    private fun writeAndCheck(uri: Uri, file: File) {
        val output = resolver.openOutputStream(uri, "rwt") ?: throw IOException("Cannot edit this file.")
        output.use { out -> file.inputStream().use { it.copyTo(out, 65536) } }
        check(matches(uri, file)) { "The saved file could not be verified." }
    }

    private fun clearBackup() {
        check(prefs.edit().remove("pending").commit())
        original.delete()
    }

    @Synchronized fun restore() {
        val uri = recovery ?: return
        check(original.exists()) { "Backup missing." }
        if (!matches(uri, original)) writeAndCheck(uri, original)
        clearBackup()
    }

    @Synchronized fun save(uri: Uri, bitmap: Bitmap) {
        check(recovery == null) { "Restore the previous MP3 first." }
        check(resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }) {
            "This file is read-only. Reopen a writable local MP3 from Files."
        }
        val jpeg = ByteArrayOutputStream().apply {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, this))
        }.toByteArray()
        try {
            original.outputStream().use { file ->
                input(uri).use { it.copyTo(file, 65536) }
                file.fd.sync()
            }
            CoverTag.replace(original, staged, jpeg)
            check(matches(uri, original)) { "The song changed during editing. Please retry." }
            check(prefs.edit().putString("pending", uri.toString()).commit())
            try {
                writeAndCheck(uri, staged)
            } catch (error: Exception) {
                try { restore() } catch (_: Exception) {
                    throw IOException("Save interrupted. Your original is backed up. Tap Restore.")
                }
                throw IOException("Save failed. Your original MP3 is intact.", error)
            }
            clearBackup()
        } finally {
            staged.delete()
            if (recovery == null) original.delete()
        }
    }
}
