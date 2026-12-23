package dev.bloodlan

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.io.File
import java.io.FileNotFoundException

/**
 * Zero-dependency ContentProvider serving received/sent files from app storage
 * so ACTION_VIEW opens APKs, PDFs, images, videos, and audio in default apps.
 */
class BloodlanFileProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "dev.bloodlan.files"

        fun resolveMime(fileName: String, hintMime: String = ""): String {
            val lower = fileName.lowercase()
            return when {
                lower.endsWith(".apk") -> "application/vnd.android.package-archive"
                lower.endsWith(".pdf") -> "application/pdf"
                lower.endsWith(".zip") -> "application/zip"
                lower.endsWith(".png") -> "image/png"
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                lower.endsWith(".gif") -> "image/gif"
                lower.endsWith(".webp") -> "image/webp"
                lower.endsWith(".mp4") || lower.endsWith(".m4v") -> "video/mp4"
                lower.endsWith(".webm") -> "video/webm"
                lower.endsWith(".mkv") -> "video/x-matroska"
                lower.endsWith(".mov") -> "video/quicktime"
                lower.endsWith(".wav") -> "audio/wav"
                lower.endsWith(".mp3") -> "audio/mpeg"
                lower.endsWith(".ogg") || lower.endsWith(".opus") -> "audio/ogg"
                lower.endsWith(".m4a") -> "audio/mp4"
                lower.endsWith(".flac") -> "audio/flac"
                lower.endsWith(".txt") || lower.endsWith(".md") -> "text/plain"
                lower.endsWith(".json") -> "application/json"
                lower.endsWith(".csv") -> "text/csv"
                hintMime.isNotEmpty() && hintMime != "application/octet-stream" -> hintMime
                else -> {
                    val ext = lower.substringAfterLast('.', "")
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
                }
            }
        }

        fun uriFor(storedName: String): Uri =
            Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(storedName)
                .build()

        fun openInApp(context: Context, storedName: String, displayName: String, hintMime: String = "") {
            val file = File(File(context.filesDir, "bloodlan/files"), storedName)
            if (storedName.isEmpty() || storedName.contains("/") || storedName.contains("..") || !file.exists()) {
                Toast.makeText(context, "File is no longer available", Toast.LENGTH_SHORT).show()
                return
            }
            val mime = resolveMime(displayName.ifEmpty { storedName }, hintMime)
            if (mime == "application/vnd.android.package-archive" && Build.VERSION.SDK_INT >= 26) {
                if (!context.packageManager.canRequestPackageInstalls()) {
                    Toast.makeText(context, "Allow 'Install unknown apps' for bloodlan, then tap again", Toast.LENGTH_LONG).show()
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(permIntent) }
                    return
                }
            }
            val uri = uriFor(storedName)
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                val chooser = Intent.createChooser(viewIntent, "Open $displayName").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            }.onFailure {
                Toast.makeText(context, "No app available to open $displayName", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun resolveFile(uri: Uri): File {
        val seg = uri.lastPathSegment ?: throw FileNotFoundException("Missing file name")
        if (seg.contains("/") || seg.contains("..") || seg.isEmpty()) {
            throw FileNotFoundException("Invalid file name")
        }
        val ctx = context ?: throw FileNotFoundException("No context")
        val baseDir = File(ctx.filesDir, "bloodlan/files")
        val f = File(baseDir, seg)
        if (!f.canonicalPath.startsWith(baseDir.canonicalPath + File.separator) || !f.exists()) {
            throw FileNotFoundException(seg)
        }
        return f
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = resolveFile(uri)
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String {
        val seg = uri.lastPathSegment ?: return "*/*"
        return resolveMime(seg)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val f = resolveFile(uri)
        val rawName = f.name
        val cleanName = rawName.substringAfter('_', rawName)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols, 1)
        val row = c.newRow()
        for (col in cols) {
            when (col) {
                OpenableColumns.DISPLAY_NAME -> row.add(cleanName)
                OpenableColumns.SIZE -> row.add(f.length())
                else -> row.add(null)
            }
        }
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
