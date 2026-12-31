package dev.haider.resona

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Column
import android.util.Log
import kotlinx.coroutines.*

val Track.uri: Uri get() = Uri.parse(location)

internal fun Context.traceCounts(stage: String, counts: String) {
    if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) Log.d("Resona", "$stage $counts")
}

class DocumentAccess(private val context: Context) {
    private val resolver = context.contentResolver
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val projection = arrayOf(Column.COLUMN_DOCUMENT_ID, Column.COLUMN_DISPLAY_NAME, Column.COLUMN_MIME_TYPE,
        Column.COLUMN_LAST_MODIFIED, Column.COLUMN_SIZE)
    private fun granted(uri: Uri, mode: Int) = context.checkUriPermission(uri, Process.myPid(),
        Process.myUid(), mode) == PackageManager.PERMISSION_GRANTED

    fun key(location: String): String {
        val uri = Uri.parse(location)
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        return documentKey(uri.authority, id, location)
    }

    fun persist(uri: Uri, flags: Int): Boolean {
        val mode = flags and (read or write)
        if (mode and read != 0) {
            try { resolver.takePersistableUriPermission(uri, mode); return true }
            catch (_: Exception) { runCatching { resolver.takePersistableUriPermission(uri, read) }.onSuccess { return true } }
        }
        val durable = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        if (!durable && !granted(uri, read)) throw SecurityException()
        return durable
    }

    fun release(uri: Uri) {
        val permission = resolver.persistedUriPermissions.find { it.uri == uri } ?: return
        resolver.releasePersistableUriPermission(uri, (if (permission.isReadPermission) read else 0) or
            (if (permission.isWritePermission) write else 0))
    }

    fun grants() = resolver.persistedUriPermissions.filter { it.isReadPermission }
        .associate { it.uri.toString() to it.isWritePermission }

    fun canRead(uri: String) = granted(Uri.parse(uri), read)
    fun canWrite(uri: Uri): Boolean {
        if (!granted(uri, write)) return false
        return runCatching {
            resolver.query(uri, arrayOf(Column.COLUMN_FLAGS), null, null, null)?.use { cursor ->
                val flags = cursor.getColumnIndex(Column.COLUMN_FLAGS)
                cursor.moveToFirst() && flags >= 0 && cursor.getInt(flags) and Column.FLAG_SUPPORTS_WRITE != 0
            } == true
        }.getOrDefault(false)
    }

    private fun Cursor.text(column: String): String? = getColumnIndex(column).takeIf { it >= 0 }?.let { getString(it) }
    private fun Cursor.entry(uri: Uri, id: String) = Document(documentKey(uri.authority, id, uri.toString()),
        uri.toString(), text(Column.COLUMN_DISPLAY_NAME).orEmpty(), text(Column.COLUMN_MIME_TYPE).orEmpty(),
        modified = text(Column.COLUMN_LAST_MODIFIED)?.toLongOrNull() ?: 0,
        bytes = text(Column.COLUMN_SIZE)?.toLongOrNull() ?: -1,
        directory = text(Column.COLUMN_MIME_TYPE) == Column.MIME_TYPE_DIR, documentId = id)

    fun direct(uri: Uri): Document {
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
        val cursor = try { resolver.query(uri, projection, null, null, null) }
        catch (e: SecurityException) { throw e }
        catch (_: Exception) { runCatching {
            resolver.query(uri, arrayOf(Column.COLUMN_DISPLAY_NAME), null, null, null)
        }.getOrNull() }
        return cursor?.use { if (it.moveToFirst()) it.entry(uri, id) else null }
            ?: Document(key(uri.toString()), uri.toString(), "")
    }

    fun root(tree: Uri): Document {
        val id = DocumentsContract.getTreeDocumentId(tree)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val doc = direct(uri)
        check(doc.directory)
        return doc.copy(folder = doc.name.ifBlank { "Music" })
    }

    suspend fun children(tree: Uri, dir: Document, emit: suspend (Document) -> Unit) = coroutineScope {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir.documentId)
        val signal = CancellationSignal()
        val cancel = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { signal.cancel() }
        }
        try {
            val cursor = resolver.query(uri, projection, null, null, null, signal) ?: error("No folder cursor")
            cursor.use {
                while (it.moveToNext()) {
                    ensureActive()
                    val id = it.text(Column.COLUMN_DOCUMENT_ID)?.takeIf(String::isNotEmpty) ?: error("Missing document ID")
                    emit(it.entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), id))
                }
                check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                    !it.extras.containsKey(DocumentsContract.EXTRA_ERROR))
            }
        } finally { cancel.cancel() }
    }
}
