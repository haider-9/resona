package dev.haider.resona

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.*
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

internal const val REPO = "haider-9/resona"
internal const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
internal const val APK_LIMIT = 160L * 1024 * 1024
internal class UpdateFailure(message: String) : IOException(message)

internal data class Release(val version: String, val size: Long) {
    val name get() = "Resona-$version.apk"
    val url get() = "https://github.com/$REPO/releases/download/v$version/$name"
}

private fun versionParts(value: String): List<Int> {
    if (!Regex("""\d{1,8}\.\d{1,8}\.\d{1,8}""").matches(value))
        throw UpdateFailure("Unrecognized version number.")
    return value.split('.').map(String::toInt)
}

internal fun latestRelease(json: JSONObject, installed: String): Release? {
    if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
    val tag = json.getString("tag_name")
    val version = tag.removePrefix("v")
    val difference = versionParts(version).zip(versionParts(installed)).firstOrNull { it.first != it.second }
        ?: return null
    if (difference.first < difference.second) return null
    val assets = json.getJSONArray("assets")
    val files = (0 until assets.length()).map { assets.getJSONObject(it) }.associateBy { it.getString("name") }
    val apk = Release(version, files["Resona-$version.apk"]?.optLong("size") ?: 0)
    if (tag != "v$version" || apk.size !in 1..APK_LIMIT || listOf(apk.name, apk.name + ".sha256").any {
            files[it]?.optString("browser_download_url") != apk.url + it.removePrefix(apk.name)
        }) throw UpdateFailure("This release is missing its APK or checksum. Check again later.")
    return apk
}

internal fun trustedDownload(uri: URI): Boolean =
    uri.scheme == "https" && uri.rawUserInfo == null && uri.port in listOf(-1, 443) &&
        uri.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com", "github-releases.githubusercontent.com")

internal suspend fun <T> download(url: String, read: suspend (InputStream) -> T): T {
    var uri = URI(url)
    repeat(6) {
        currentCoroutineContext().ensureActive()
        if (!trustedDownload(uri)) throw UpdateFailure("Unexpected download location.")
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            connection.setRequestProperty("User-Agent", "Resona-Android ($REPO)")
            connection.setRequestProperty("Accept-Encoding", "identity")
            when (val status = connection.responseCode) {
                200 -> return connection.inputStream.use { read(it) }
                301, 302, 303, 307, 308 -> uri = uri.resolve(connection.getHeaderField("Location")
                    ?: throw UpdateFailure("Incomplete redirect."))
                403, 429 -> throw UpdateFailure("GitHub limited requests. Try again later.")
                404 -> throw UpdateFailure("No published update was found on GitHub.")
                else -> throw UpdateFailure("GitHub returned HTTP $status. Try again later.")
            }
        } finally { connection.disconnect() }
    }
    throw UpdateFailure("Too many download redirects.")
}

internal suspend fun verifyCopy(input: InputStream, output: OutputStream, release: Release,
                                checksum: String, progress: (Int) -> Unit) {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var total = 0L
    var previous = -1
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count == -1) break
        total += count
        if (total > release.size) throw UpdateFailure("APK exceeds the published size.")
        hash.update(buffer, 0, count)
        output.write(buffer, 0, count)
        val percent = (total * 100 / release.size).toInt()
        if (percent != previous) { progress(percent); previous = percent }
    }
    val hex = hash.digest().joinToString("") { "%02x".format(it) }
    if (total != release.size || checksum.trim() != "$hex  ${release.name}")
        throw UpdateFailure("The APK failed verification. Retry the download.")
}
