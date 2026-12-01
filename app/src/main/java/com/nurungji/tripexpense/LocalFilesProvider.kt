package com.nurungji.tripexpense

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * 앱이 보관한 파일(PDF 문서·백업 zip)을 다른 앱(PDF 뷰어, 메일, 파일 앱)에
 * 안전하게 읽기 전용으로 넘겨 주는 ContentProvider.
 *
 * `file://` 주소를 그대로 넘기면 Android 7 부터 FileUriExposedException 이 나므로
 * `content://<앱ID>.files/docs/<파일이름>`, `content://<앱ID>.files/backup/<파일이름>`,
 * `content://<앱ID>.files/pdf/<파일이름>`
 * 주소로만 내주고, 앱 저장소 밖의 파일은 절대 내주지 않는다.
 */
class LocalFilesProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun baseDir(kind: String): File? = when (kind) {
        "docs" -> File(requireNotNull(context).filesDir, "docs")
        "backup" -> File(requireNotNull(context).cacheDir, "backup")
        "pdf" -> File(requireNotNull(context).cacheDir, "pdf")
        else -> null
    }

    private fun fileFor(uri: Uri): File? {
        val segments = uri.pathSegments
        if (segments.size != 2) return null
        val dir = baseDir(segments[0]) ?: return null
        val name = File(segments[1]).name // 경로 조작(../) 방지
        if (name.isBlank() || name.startsWith(".")) return null
        val file = File(dir, name)
        return if (file.exists() && file.isFile) file else null
    }

    override fun getType(uri: Uri): String = when (uri.pathSegments.firstOrNull()) {
        "backup" -> "application/zip"
        "pdf" -> "application/pdf"
        else -> "application/pdf"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = fileFor(uri) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val file = fileFor(uri)
        val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        if (file != null) cursor.addRow(arrayOf(file.name, file.length()))
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        fun uriFor(context: Context, kind: String, fileName: String): Uri =
            Uri.parse("content://${context.packageName}.files/$kind/${Uri.encode(fileName)}")
    }
}
