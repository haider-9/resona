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
            connection.setRequestProperty("User-Agent", "Resona/0.1.11 (https://github.com/haider-9/resona)")
            val status = connection.responseCode
            val data = if (status == 200) connection.inputStream.use { it.limitedBytes(limit) } else byteArrayOf()
            Reply(status, data, connection.getHeaderField("Location"), connection.getHeaderField("Retry-After"))
        } finally { stop.cancel() }
    }

    suspend fun search(query: String, source: ArtworkSource, token: Map<String, String>) = withContext(Dispatchers.IO) {
        when (source) {
            ArtworkSource.ITUNES -> api.itunes(query)
            ArtworkSource.DEEZER -> api.deezer(query)
        }
    }

    suspend fun tile(result: ResultImage): Tile? = withContext(Dispatchers.IO) {
        permits.withPermit {
            try {
                val bitmap = cache.get(result.thumb) ?: api.image(result.thumb, 320, ::decode)
                    .also { cache.put(result.thumb, it) }
                Tile(result, bitmap)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Tile(result, null, feedback(e))
            }
        }
    }

    suspend fun preview(result: ResultImage) = withContext(Dispatchers.IO) {
        permits.withPermit {
            val url = api.preview(result)
            try { api.image(url, 1200, ::decode) }
            catch (e: ProviderError) {
                if (url == result.thumb || e.code !in listOf(400, 404, 424)) throw e
                cache.get(result.thumb)?.let { return@withPermit it }
                api.image(result.thumb, 1200, ::decode)
            }
        }
    }
}
