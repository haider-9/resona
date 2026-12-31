package dev.haider.resona

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

internal class AppUpdates(private val app: Application, private val scope: CoroutineScope) {
    private val prefs = app.getSharedPreferences("updates", 0)
    private val pm = app.packageManager
    private val installed = pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    val version = requireNotNull(installed.versionName)
    var automatic by mutableStateOf(prefs.getBoolean("automatic", false))
        private set
    var visible by mutableStateOf(false)
    var status by mutableStateOf("Check GitHub for a newer stable release.")
    var release by mutableStateOf<Release?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    private var job: Job? = null
    private val directory = File(app.cacheDir, "updates")
    private fun apk(item: Release) = File(directory, item.name)

    fun enable(value: Boolean) {
        automatic = value
        prefs.edit().putBoolean("automatic", value).apply()
        if (value) checkNow() else cancel()
    }

    fun foreground() {
        if (!automatic || busy || ready) return
        val age = System.currentTimeMillis() - prefs.getLong("last", 0L)
        if (age !in 0 until 24 * 60 * 60 * 1000L) checkNow(quiet = true)
    }

    private fun unmetered() = !app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    private fun verifyPackage(file: File, item: Release) {
        val info = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
        val expected = installed.signingInfo?.apkContentsSigners?.toSet()
        if (info == null || info.packageName != app.packageName || info.versionName != item.version ||
            info.longVersionCode <= installed.longVersionCode || expected.isNullOrEmpty() ||
            info.signingInfo?.apkContentsSigners?.toSet() != expected)
            throw UpdateFailure("The package, version or signing certificate does not match this installation.")
    }

    private fun task(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        job = scope.launch {
            try { action() }
            catch (e: CancellationException) { status = "Cancelled."; throw e }
            catch (e: UpdateFailure) { status = e.message.orEmpty() }
            catch (_: Exception) { status = "Update unavailable. Check your connection and free space, then retry." }
            finally { busy = false }
        }
    }

    fun cancel() { job?.cancel() }

    fun checkNow(quiet: Boolean = false) = task {
        status = "Checking GitHub…"
        val item = withContext(Dispatchers.IO) {
            download(LATEST) { latestRelease(JSONObject(String(it.limitedBytes(1024 * 1024), Charsets.UTF_8)), version) }
        }
        ready = false
        release = item
        if (item == null) {
            status = "You’re up to date."
            withContext(Dispatchers.IO) { directory.listFiles()?.forEach { it.delete() } }
        } else {
            status = "Resona ${item.version} is available."
            if (apk(item).exists() || (automatic && unmetered())) fetch(item)
            if (quiet) visible = true
        }
        prefs.edit().putLong("last", System.currentTimeMillis()).apply()
    }

    fun downloadNow() = task { release?.let { fetch(it) } }

    private suspend fun fetch(item: Release) {
        status = "Checking the release…"
        val changes = scope
        withContext(Dispatchers.IO) {
            directory.mkdirs()
            val target = apk(item)
            directory.listFiles()?.filter { it != target }?.forEach { it.delete() }
            if (target.isFile) {
                try { verifyPackage(target, item) }
                catch (e: UpdateFailure) { target.delete(); throw e }
            } else {
                val sum = download(item.url + ".sha256") { String(it.limitedBytes(512), Charsets.UTF_8) }
                val part = File(directory, "download.part.apk")
                try {
                    download(item.url) { stream ->
                        part.outputStream().use { out ->
                            verifyCopy(stream, out, item, sum) { percent ->
                                changes.launch { if (busy && !ready) status = "Downloading ${item.version} · $percent%" }
                            }
                        }
                    }
                    ensureActive()
                    verifyPackage(part, item)
                    if (!part.renameTo(target)) throw UpdateFailure("Could not save the verified APK.")
                } finally { part.delete() }
            }
        }
        ready = true
        status = "Resona ${item.version} is verified. Android will ask you to confirm installation."
    }

    fun install(context: Context) {
        val item = release ?: return
        if (!ready || busy) return
        val file = apk(item)
        if (!file.isFile) { ready = false; status = "Cached update removed. Download again."; return }
        try {
            val uri = FileProvider.getUriForFile(context, app.packageName + ".updates", file)
            context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (_: Exception) { status = "Android could not open the installer. Check installation permissions." }
    }
}

@Composable
internal fun UpdateDialog(updates: AppUpdates) {
    val context = LocalContext.current
    LifecycleResumeEffect(updates) {
        updates.foreground()
        onPauseOrDispose { }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) updates.install(context)
        else updates.status = "Allow installs from Resona to continue. Your download is saved."
    }
    if (!updates.visible) return
    AlertDialog(onDismissRequest = { updates.visible = false }, title = { Text("App updates") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Installed · Resona ${updates.version}")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-update", Modifier.weight(1f))
                Switch(checked = updates.automatic, onCheckedChange = updates::enable)
            }
            Text("Check GitHub once a day when you open Resona. Download updates on unmetered networks and ask before installing.",
                style = MaterialTheme.typography.bodySmall)
            if (updates.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(updates.status)
            if (updates.busy) TextButton(onClick = updates::cancel) { Text("Cancel") }
            else TextButton(onClick = { updates.checkNow() }) { Text("Check for updates") }
        }
    }, confirmButton = {
        if (updates.release != null && !updates.busy) {
            if (updates.ready) Button(onClick = {
                if (context.packageManager.canRequestPackageInstalls()) updates.install(context)
                else runCatching {
                    permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)))
                }.onFailure { updates.status = "Open Android Settings and allow installs from Resona." }
            }) { Text("Install update") }
            else Button(onClick = updates::downloadNow) { Text("Download update") }
        }
    }, dismissButton = { TextButton(onClick = { updates.visible = false }) { Text("Close") } })
}
