package com.zuwwiks.downloader

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import org.json.JSONObject
import java.io.File

internal class OutputStorage(private val context: Context) {
    data class Destination(val file: Uri, val folder: Uri)
    private val resolver: ContentResolver get() = context.contentResolver

    fun allocate(job: JSONObject, record: JSONObject): Destination {
        val previous = record.text("pending_uri")
        if (previous.isNotBlank() && displayName(Uri.parse(previous)) != null)
            return Destination(Uri.parse(previous), Uri.parse(record.text("container_uri")))
        val source = File(record.text("path"))
        check(source.isFile) { "Файл не найден" }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(source.extension.lowercase())
            ?: "application/octet-stream"
        val tree = job.text("publish_to").takeIf(String::isNotBlank)
        val subfolder = if (job.optBoolean("flat")) job.text("source_folder") else job.optLong("id").toString()
        return if (tree == null) allocateInDownloads(subfolder, source, mime, job.optBoolean("flat"))
        else allocateInTree(Uri.parse(tree), subfolder, source, mime, job.optBoolean("flat"))
    }

    private fun allocateInTree(tree: Uri, subfolder: String, source: File, mime: String, flat: Boolean): Destination {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val folder = subfolder.split('/').filter(String::isNotEmpty).fold(root) { parent, name ->
            findChild(parent, name, directory = true)
                ?: checkNotNull(DocumentsContract.createDocument(resolver, parent,
                    DocumentsContract.Document.MIME_TYPE_DIR, name)) { "Не удалось создать папку" }
        }
        val existing = if (flat) null else findChild(folder, source.name, directory = false)
        val file = existing ?: checkNotNull(DocumentsContract.createDocument(resolver, folder, mime, source.name)) {
            "Не удалось создать файл"
        }
        return Destination(file, folder)
    }

    private fun findChild(parent: Uri, name: String, directory: Boolean): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return resolver.query(children, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val isDirectory = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                if (cursor.getString(1) == name && isDirectory == directory)
                    return@use DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(0))
            }
            null
        }
    }

    private fun allocateInDownloads(subfolder: String, source: File, mime: String, flat: Boolean): Destination {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val root = "${Environment.DIRECTORY_DOWNLOADS}/" + if (flat) "" else "Zuwwiks Downloader/"
        val relative = root + if (subfolder.isNotBlank()) "$subfolder/" else ""
        val existing = if (flat) null else resolver.query(collection, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
            arrayOf(source.name, relative), null)?.use { cursor ->
            if (cursor.moveToFirst()) Uri.withAppendedPath(collection, cursor.getLong(0).toString()) else null
        }
        val file = existing ?: checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, relative)
            put(MediaStore.Downloads.IS_PENDING, 1)
        })) { "Не удалось создать файл" }
        val folder = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + relative.trimEnd('/'))
        return Destination(file, folder)
    }

    fun write(record: JSONObject, destination: Destination): String {
        val source = File(record.text("path"))
        val output = checkNotNull(resolver.openOutputStream(destination.file, "rwt")) { "Не удалось записать файл" }
        output.use { target -> source.inputStream().use { it.copyTo(target) } }
        if (destination.file.authority == MediaStore.AUTHORITY) {
            resolver.update(destination.file, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        }
        return displayName(destination.file) ?: source.name
    }

    private fun displayName(uri: Uri): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun delete(record: JSONObject) {
        val uri = record.text("uri").ifBlank { record.text("pending_uri") }
            .takeIf(String::isNotBlank)?.let(Uri::parse)
        if (uri != null && displayName(uri) != null) {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                check(DocumentsContract.deleteDocument(resolver, uri)) { "Не удалось удалить файл" }
            } else {
                check(resolver.delete(uri, null, null) > 0) { "Не удалось удалить файл" }
            }
        }
        val local = File(record.text("path"))
        check(!local.exists() || local.delete()) { "Не удалось удалить файл" }
    }

    fun showIntent(job: JSONObject, record: JSONObject): Intent {
        val directory = record.text("container_uri").ifBlank {
            DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                "primary:Download/Zuwwiks Downloader/${job.optLong("id")}").toString()
        }
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(directory))
        }
    }
}
