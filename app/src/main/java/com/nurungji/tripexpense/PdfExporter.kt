package com.nurungji.tripexpense

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.ExifInterface
import android.graphics.pdf.PdfDocument
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate

/**
 * 여행비 정산 PDF 를 만든다.
 *
 * 배치(쪽 나눔·표 줄·사진 칸)는 [PdfLayout] 이 계산하고, 여기서는 그 명령(PdfOp)을
 * 안드로이드 Canvas 에 옮겨 그리기만 한다. 그래서 쪽 나눔 규칙은 JVM 테스트로 검증되고,
 * 실제 PDF 는 기기의 한글 글꼴로 또렷하게 그려진다(글자는 벡터로 들어간다).
 *
 * 사진은 원본 그대로 넣지 않는다 — 긴 변 [ImagePlan.MAX_SIDE]px 로 줄여 넣어
 * 정산 표가 주인공인 가벼운 PDF 를 만든다.
 */
class PdfExporter(
    private val context: Context,
    private val media: MediaStore
) {

    data class Result(
        val file: File,
        val pages: Int,
        val entries: Int,
        val photos: Int
    )

    private val outDir: File = File(context.cacheDir, "pdf").apply { mkdirs() }

    fun outFile(name: String): File = File(outDir, File(name).name)

    /**
     * 고른 기간(전체 또는 하루)의 정산 PDF 를 만든다.
     * 지출이 하나도 없으면 null.
     */
    fun export(
        book: TripBook,
        tripId: String,
        day: LocalDate?,
        includePhotos: Boolean,
        today: LocalDate
    ): Result? {
        val content = PdfContent.of(book, tripId, day, includePhotos, today) ?: return null
        if (content.count == 0) return null

        val layout = PdfLayout(AndroidPdfMeasure())
        val document = layout.build(content)
        val target = outFile(PdfText.fileName(content.tripName, day, today))

        // 이전에 만든 PDF 는 지운다(같은 파일 이름을 다시 쓰므로 남은 파일이 쌓이지 않게)
        outDir.listFiles()?.forEach { old -> if (old.isFile && old.extension.lowercase() == "pdf") old.delete() }

        val pdf = PdfDocument()
        try {
            document.pages.forEachIndexed { index, ops ->
                val info = PdfDocument.PageInfo.Builder(
                    document.width.toInt(),
                    document.height.toInt(),
                    index + 1
                ).create()
                val page = pdf.startPage(info)
                try {
                    page.canvas.drawColor(Color.WHITE)
                    for (op in ops) draw(page.canvas, op)
                } finally {
                    pdf.finishPage(page)
                }
            }
            FileOutputStream(target).use { out -> pdf.writeTo(out) }
        } catch (t: Throwable) {
            Log.w(TAG, "PDF 를 만들지 못했습니다", t)
            runCatching { target.delete() }
            throw t
        } finally {
            pdf.close()
        }

        if (!target.exists() || target.length() <= 0L) return null
        return Result(target, document.stats.pageCount, document.stats.entryCount, document.stats.photoCount)
    }

    // ------------------------------------------------------------ 그리기

    private fun draw(canvas: Canvas, op: PdfOp) {
        when (op) {
            is PdfOp.TextOp -> {
                val paint = textPaint(op.size, op.bold, op.color)
                canvas.drawText(op.text, op.x, op.y, paint)
            }
            is PdfOp.LineOp -> {
                val paint = strokePaint(op.color, op.width)
                canvas.drawLine(op.x1, op.y1, op.x2, op.y2, paint)
            }
            is PdfOp.RectOp -> {
                val rect = RectF(op.x, op.y, op.x + op.w, op.y + op.h)
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = argb(op.fill)
                }
                if (op.radius > 0f) canvas.drawRoundRect(rect, op.radius, op.radius, fill)
                else canvas.drawRect(rect, fill)
                op.stroke?.let { stroke ->
                    val line = strokePaint(stroke, 0.9f)
                    if (op.radius > 0f) canvas.drawRoundRect(rect, op.radius, op.radius, line)
                    else canvas.drawRect(rect, line)
                }
            }
            is PdfOp.ImageOp -> drawPhoto(canvas, op)
        }
    }

    private fun textPaint(size: Float, bold: Boolean, color: Int): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.color = argb(color)
            textSize = size
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            textAlign = Paint.Align.LEFT
        }

    private fun strokePaint(color: Int, width: Float): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = argb(color)
            strokeWidth = width
            style = Paint.Style.STROKE
        }

    private fun argb(rgb: Int): Int = 0xFF000000.toInt() or (rgb and 0xFFFFFF)

    /** 사진 한 장 — 칸 안에 비율을 지켜 가운데 놓는다. */
    private fun drawPhoto(canvas: Canvas, op: PdfOp.ImageOp) {
        val bitmap = runCatching { photoBitmap(op.name) }.getOrNull() ?: return
        try {
            val boxW = op.w
            val boxH = op.h
            val scale = minOf(boxW / bitmap.width, boxH / bitmap.height)
            val w = bitmap.width * scale
            val h = bitmap.height * scale
            val dst = RectF(op.x + (boxW - w) / 2f, op.y + (boxH - h) / 2f, op.x + (boxW + w) / 2f, op.y + (boxH + h) / 2f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(bitmap, null, dst, paint)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * 사진을 긴 변 [ImagePlan.MAX_SIDE]px 로 줄여 읽는다.
     * 원본 화질은 앱 목록·확대 보기에만 쓰고, PDF 에는 작은 사본만 넣는다.
     */
    private fun photoBitmap(name: String): Bitmap? {
        val file = media.photoFile(name)
        if (!file.exists() || file.length() <= 0L) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val orientation = exifOrientation(file)
        val rotated = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270
        val (targetW, targetH) = ImagePlan.fitOriented(bounds.outWidth, bounds.outHeight, rotated)

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW * 2 && bounds.outHeight / (sample * 2) >= targetH * 2) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        val upright = applyExif(file, raw)
        val scaled = if (upright.width == targetW && upright.height == targetH) upright
        else Bitmap.createScaledBitmap(upright, targetW, targetH, true)
        if (scaled !== upright) upright.recycle()

        // 한 번 JPEG 로 눌러 담는다 — 사진의 거친 잡음이 줄어 PDF 안에서도 가볍고,
        // 투명도 없는 16비트 색이 되어 쪽 용량이 내려간다.
        var jpeg = compress(scaled, ImagePlan.QUALITY)
        if (jpeg.size > ImagePlan.MAX_BYTES) {
            jpeg = compress(scaled, ImagePlan.qualityFor(jpeg.size))
        }
        scaled.recycle()
        val options2 = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options2)
    }

    private fun compress(bitmap: Bitmap, quality: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return out.toByteArray()
    }

    private fun exifOrientation(file: File): Int = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyExif(file: File, bitmap: Bitmap): Bitmap {
        val orientation = exifOrientation(file)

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

    /** 글자 폭은 기기 글꼴로 잰다 — 화면·PDF 가 같은 글꼴을 쓴다. */
    private inner class AndroidPdfMeasure : PdfMeasure {
        private val paints = HashMap<Long, Paint>()

        override fun width(text: String, size: Float, bold: Boolean): Float {
            val key = (size * 100).toLong() * 2 + if (bold) 1 else 0
            val paint = paints.getOrPut(key) {
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = size
                    typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                }
            }
            return paint.measureText(text)
        }
    }

    companion object {
        private const val TAG = "TripExpense"
    }
}
