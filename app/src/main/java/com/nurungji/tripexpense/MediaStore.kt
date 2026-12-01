package com.nurungji.tripexpense

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * 사진과 문서(PDF)를 앱 저장소에 보관한다.
 *
 * - 사진은 **원본 그대로** 복사한다(영수증 글자가 뭉개지지 않게 재압축하지 않는다).
 *   목록에 쓸 작은 썸네일만 따로 만든다.
 * - 문서(PDF)도 원본 그대로 복사한다.
 */
class MediaStore(private val context: Context) {

    private val photos = File(context.filesDir, "photos").apply { mkdirs() }
    private val thumbs = File(photos, "thumbs").apply { mkdirs() }
    private val docs = File(context.filesDir, "docs").apply { mkdirs() }

    val photosDir: File get() = photos
    val docsDir: File get() = docs

    fun photoUrl(name: String): String = "file://" + File(photos, name).absolutePath

    /** 썸네일이 없으면(만들지 못했으면) 원본을 그대로 쓴다. */
    fun thumbUrl(name: String): String {
        val small = File(thumbs, name)
        return "file://" + (if (small.exists()) small else File(photos, name)).absolutePath
    }

    // ---------------------------------------------------------------- 사진

    /** 고른 사진을 원본 비율·원본 화질로 복사하고 썸네일을 만든다. */
    fun importPhoto(uri: Uri): String? {
        val ext = extensionFor(uri)
        val name = UUID.randomUUID().toString().replace("-", "").take(12) + "." + ext
        val target = File(photos, name)
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { src -> target.outputStream().use { out -> src.copyTo(out) } }
            if (target.length() <= 0L) {
                target.delete()
                return null
            }
            runCatching { makeThumbnail(target, File(thumbs, name)) }
            name
        } catch (t: Throwable) {
            Log.w(TAG, "사진을 가져오지 못했습니다", t)
            target.delete()
            null
        }
    }

    fun deletePhoto(name: String) {
        runCatching { File(photos, name).delete() }
        runCatching { File(thumbs, name).delete() }
    }

    fun photoExists(name: String): Boolean = File(photos, name).exists()

    fun photoFile(name: String): File = File(photos, File(name).name)

    fun thumbFile(name: String): File = File(thumbs, File(name).name).let {
        if (it.exists()) it else photoFile(name)
    }

    /**
     * PDF 보고서에 넣을 사진: 긴 변 1600px 이하 JPEG 의 data URL.
     * 원본은 건드리지 않는다. 읽지 못하면 빈 문자열.
     */
    fun printDataUrl(name: String): String {
        return try {
            val src = photoFile(name)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(src.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ""

            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PRINT_SIDE) sample *= 2

            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = BitmapFactory.decodeFile(src.absolutePath, opts) ?: return ""
            val scaled = scaleTo(bitmap, PRINT_SIDE)
            val upright = applyExif(src, scaled)
            val bytes = ByteArrayOutputStream()
            upright.compress(Bitmap.CompressFormat.JPEG, 82, bytes)
            if (upright !== scaled) upright.recycle()
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            "data:image/jpeg;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        } catch (t: Throwable) {
            Log.w(TAG, "보고서에 넣을 사진을 읽지 못했습니다", t)
            ""
        }
    }

    private fun extensionFor(uri: Uri): String {
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: ""
        return when {
            type.contains("png") -> "png"
            type.contains("webp") -> "webp"
            type.contains("heic") || type.contains("heif") -> "heic"
            type.contains("gif") -> "gif"
            else -> "jpg"
        }
    }

    /** 긴 변 640px 썸네일. 실패하면 그냥 넘어간다(목록은 원본을 축소해 보여 준다). */
    private fun makeThumbnail(src: File, out: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return

        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w / (sample * 2) >= 640 && h / (sample * 2) >= 640) sample *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(src.absolutePath, opts) ?: return
        val scaled = scaleTo(bitmap, 640)
        val upright = applyExif(src, scaled)
        out.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 86, it) }
        if (upright !== scaled) upright.recycle()
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
    }

    private fun scaleTo(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun applyExif(src: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(src.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
    }

    // ---------------------------------------------------------------- 문서(PDF)

    /** 고른 문서를 원본 그대로 복사한다. (저장된 파일 이름, 크기) 를 돌려준다. */
    fun importDoc(uri: Uri): Pair<String, Long>? {
        val ext = docExtension(uri)
        val fileName = UUID.randomUUID().toString().replace("-", "").take(12) + "." + ext
        val target = File(docs, fileName)
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { src -> target.outputStream().use { out -> src.copyTo(out) } }
            if (target.length() <= 0L) {
                target.delete()
                null
            } else {
                fileName to target.length()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "문서를 가져오지 못했습니다", t)
            target.delete()
            null
        }
    }

    fun deleteDoc(fileName: String) {
        runCatching { File(docs, fileName).delete() }
    }

    fun docExists(fileName: String): Boolean = File(docs, fileName).exists()

    fun docFile(fileName: String): File = File(docs, File(fileName).name)

    /** 파일 선택기에서 보여 준 원래 이름. */
    fun displayName(uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        return uri.lastPathSegment ?: "문서.pdf"
    }

    private fun docExtension(uri: Uri): String {
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: ""
        return if (type.contains("pdf")) "pdf" else "pdf"
    }

    companion object {
        private const val TAG = "TripExpense"
        private const val PRINT_SIDE = 1600
    }
}
