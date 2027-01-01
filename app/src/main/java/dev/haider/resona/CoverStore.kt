package dev.haider.resona

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.content.ContentUris
import androidx.media3.exoplayer.MediaExtractorCompat
import android.media.MediaFormat
import android.util.LruCache
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.*
import java.nio.ByteBuffer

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

    private fun folder(uri: Uri): String {
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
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

    // Use the same container readers as playback when Android has incomplete tags or
    // reports a video container for audio-only MP4, WebM, 3GP or Matroska.
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun probeAudio(uri: Uri, mime: String): String {
        val extractor = MediaExtractorCompat(context)
        try {
            extractor.setDataSource(uri, 0L)
            val types = List(extractor.trackCount) {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()
            }
            val codec = audioStream(types)
            // An MPEG stream inside another container is not an editable MP3 file.
            return if (codec == "audio/mpeg" && mime.isNotBlank() && mime != "audio/mpeg")
                "audio/x-contained-mpeg" else codec
        } catch (e: SecurityException) { throw e }
        catch (e: UnsupportedAudio) { throw e }
        catch (_: IOException) {
            if (mime.isNotEmpty() && mime != "audio/mpeg") throw UnsupportedAudio()
            throw InvalidAudio()
        } finally { extractor.release() }
    }

    fun readTrack(doc: Document): Track {
        val uri = Uri.parse(doc.uri)
        val fallback = doc.name.substringBeforeLast('.').ifBlank { "Untitled" }
        val directory = doc.folder.ifBlank { runCatching { folder(uri) }.getOrDefault("") }
        if (doc.bytes == 0L) throw InvalidAudio()
        val reader = MediaMetadataRetriever()
        try {
            val ready = try { reader.setDataSource(context, uri); true }
                catch (e: SecurityException) { throw e }
                catch (_: Exception) { false }
            fun field(key: Int) = if (!ready) "" else runCatching {
                reader.extractMetadata(key)?.trim().orEmpty()
            }.getOrDefault("")
            val mime = field(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            val duration = field(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0
            val audioMime = if (duration > 0 && field(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes" &&
                mime in commonAudioTypes) mime else probeAudio(uri, mime)
            val title = field(MediaMetadataRetriever.METADATA_KEY_TITLE)
            return Track(doc.uri, title.ifBlank { fallback }, field(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                field(MediaMetadataRetriever.METADATA_KEY_ALBUM), field(MediaMetadataRetriever.METADATA_KEY_GENRE),
                field(MediaMetadataRetriever.METADATA_KEY_COMPOSER), directory, taggedTitle = title.isNotEmpty(), audioMime = audioMime)
        } finally { reader.release() }
    }

    private val commonAudioTypes = setOf("audio/mpeg", "audio/mp4", "audio/aac", "audio/aac-adts",
        "audio/flac", "audio/x-flac", "audio/ogg", "audio/opus", "audio/vorbis", "audio/wav",
        "audio/x-wav", "audio/amr", "audio/amr-wb", "audio/3gpp", "audio/webm", "audio/x-matroska")

    private val coverWorkers = Semaphore(3)
    private val artwork = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val empty = LruCache<String, Boolean>(1024)
    @Volatile private var generation = 0L
    fun invalidate() { generation++; artwork.evictAll(); empty.evictAll() }

    suspend fun artwork(uri: Uri, limit: Int, revision: Long): Bitmap? = coverWorkers.withPermit {
        val key = "$generation|$uri|$limit|$revision"
        artwork.get(key)?.let { return@withPermit it }
        if (empty.get(key) == true) return@withPermit null
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, uri)
            val bytes = reader.embeddedPicture
            if (bytes == null || bytes.size > 16 * 1024 * 1024) {
                empty.put(key, true)
                null
            } else decode(bytes, limit).also { artwork.put(key, it) }
        } finally { reader.release() }
    }

    private fun input(uri: Uri) = resolver.openInputStream(uri) ?: throw IOException("File unavailable")
    fun image(uri: Uri) = decode(input(uri).use { it.limitedBytes() }, 1200)

    private fun transaction(uri: Uri) = EditTransaction(original, staged, { input(uri) }, {
        resolver.openOutputStream(uri, "rwt") ?: throw IOException("Cannot edit this file.")
    }, { recovery != null }, { pending ->
        val edit = prefs.edit()
        if (pending) edit.putString("pending", uri.toString()) else edit.remove("pending")
        check(edit.commit())
    })

    @Synchronized fun restore() {
        recovery?.let { transaction(it).restore() }
    }

    @Synchronized fun save(uri: Uri, bitmap: Bitmap) {
        val jpeg = ByteArrayOutputStream().apply {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, this))
        }.toByteArray()
        transaction(uri).save(DocumentAccess(context).canWrite(uri), jpeg)
    }
}
