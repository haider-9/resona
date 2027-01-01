package dev.haider.resona

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts

data class Picked(val uris: List<Uri>, val flags: Int, val count: Int)
class MusicPicker : ActivityResultContract<Unit, Picked>() {
    private val picker = ActivityResultContracts.OpenMultipleDocuments()
    // Some file managers mark audio as generic binary data or return no MIME.
    override fun createIntent(context: Context, input: Unit) = picker.createIntent(context, arrayOf("*/*"))
    override fun parseResult(resultCode: Int, intent: Intent?): Picked {
        val uris = picker.parseResult(resultCode, intent)
        val clip = intent?.clipData
        val selected = if (clip == null) emptyList() else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
        val count = selected.size + if (intent?.data != null && intent.data !in selected) 1 else 0
        return Picked(uris, intent?.flags ?: 0, if (resultCode == Activity.RESULT_OK) count else 0)
    }
}

class FolderPicker : ActivityResultContract<Uri?, Picked>() {
    private val picker = ActivityResultContracts.OpenDocumentTree()
    override fun createIntent(context: Context, input: Uri?) = picker.createIntent(context, input)
    override fun parseResult(resultCode: Int, intent: Intent?): Picked {
        val uris = listOfNotNull(picker.parseResult(resultCode, intent))
        return Picked(uris, intent?.flags ?: 0, uris.size)
    }
}
