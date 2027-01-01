package dev.haider.resona

import android.graphics.Bitmap
import android.util.LruCache
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.HttpURLConnection
import java.net.URL

data class Tile(val result: ResultImage, val bitmap: Bitmap?, val failure: String? = null)

object CoverSearch {
    private val permits = Semaphore(3)
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val http = ArtworkHttp(::fetch)
    private val api = ArtworkApi(http)

    private suspend fun fetch(url: URL, limit: Int): Reply = coroutineScope {
        val connection = url.openConnection() as HttpURLConnection
        val stop = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { connection.disconnect() }
        }
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 12000
            connection.setRequestProperty("User-Agent", "Resona/0.1.7 (https://github.com/haider-9/resona)")
            val status = connection.responseCode
            val data = if (status == 200) connection.inputStream.use { it.limitedBytes(limit) } else byteArrayOf()
            Reply(status, data, connection.getHeaderField("Location"), connection.getHeaderField("Retry-After"))
        } finally { stop.cancel() }
    }

    suspend fun search(query: String, source: ArtworkSource, token: Map<String, String>,
                       recordings: Boolean = false) = withContext(Dispatchers.IO) {
        when (source) {
            ArtworkSource.OPENVERSE -> api.openverse(query, token)
            ArtworkSource.ALBUMS -> api.albums(query, recordings)
            ArtworkSource.COMMONS -> api.images(query, token)
            ArtworkSource.WIKIPEDIA -> api.articles(query)
        }
    }

    suspend fun tile(result: ResultImage): Tile? = withContext(Dispatchers.IO) {
        permits.withPermit {
            try {
                val resolved = api.resolve(result) ?: return@withPermit null
                val bitmap = cache.get(resolved.thumb) ?: api.image(resolved.thumb, 320, ::decode)
                    .also { cache.put(resolved.thumb, it) }
                Tile(resolved, bitmap)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (result.group != null && (e as? ProviderError)?.code == 404) null
                else Tile(result.copy(thumb = result.thumb.ifBlank { result.source }), null, feedback(e))
            }
        }
    }

    suspend fun preview(result: ResultImage) = withContext(Dispatchers.IO) {
        permits.withPermit {
            val actual = if (result.group != null && result.rendition == null)
                api.resolve(result) ?: throw ProviderError("No cover for this album. Try Openverse.")
            else result
            val url = api.preview(actual)
            try { api.image(url, 1200, ::decode) }
            catch (e: ProviderError) {
                if (url == actual.thumb || e.code !in listOf(400, 404, 424)) throw e
                cache.get(actual.thumb)?.let { return@withPermit it }
                api.image(actual.thumb, 1200, ::decode)
            }
        }
    }
}
