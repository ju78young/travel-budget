package com.nurungji.tripexpense

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * 정산 PDF 의 배치 계산.
 *
 * 이 파일은 안드로이드 클래스를 하나도 쓰지 않는다. 그래서 JVM 단위 테스트에서
 * 쪽 나눔·표 줄 높이·여백·사진 칸 배치를 실제 앱과 똑같이 검사할 수 있다.
 * 안드로이드 쪽(PdfExporter)은 여기서 나온 그리기 명령(PdfOp)을 Canvas 에 그대로 옮겨 그린다.
 *
 * PDF 는 A4 세로(595 x 842 pt). 좌표·글자 크기 단위는 모두 pt.
 */

enum class PdfAlign { LEFT, CENTER, RIGHT }

/** PDF 한 장에 그릴 명령 하나. 좌표는 pt, 색은 0xRRGGBB. */
sealed class PdfOp {
    data class TextOp(
        val x: Float,
        val y: Float,
        val text: String,
        val size: Float,
        val bold: Boolean = false,
        val color: Int = PdfColors.INK
    ) : PdfOp()

    data class LineOp(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val color: Int,
        val width: Float = 0.7f
    ) : PdfOp()

    data class RectOp(
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
        val fill: Int,
        val stroke: Int? = null,
        val radius: Float = 0f
    ) : PdfOp()

    /** name 은 앱 저장소(filesDir/photos) 안의 사진 파일 이름. */
    data class ImageOp(val name: String, val x: Float, val y: Float, val w: Float, val h: Float) : PdfOp()
}

object PdfColors {
    const val INK = 0x1F2A3A
    const val MUTED = 0x6B7A90
    const val LINE = 0xD8E1EE
    const val BAND = 0xE8EFF9
    const val SOFT = 0xF5F8FD
    const val ACCENT = 0x14509E
    const val CARD = 0x1565C0
    const val CASH = 0x1B7F5E
    const val WHITE = 0xFFFFFF
}

/** 글자 폭을 재는 방법. 앱에서는 Paint, 테스트에서는 근사 계산을 쓴다. */
interface PdfMeasure {
    fun width(text: String, size: Float, bold: Boolean): Float
}

/**
 * 글꼴 파일 없이 쓰는 근사 폭 계산 — 한글은 정사각(1em), 그 밖의 글자는 절반 폭으로 본다.
 * 앱에서는 쓰지 않고 테스트·미리보기에서만 쓴다.
 */
class ApproxPdfMeasure : PdfMeasure {
    override fun width(text: String, size: Float, bold: Boolean): Float {
        var w = 0f
        for (ch in text) {
            w += when {
                ch.code >= 0x2E80 -> size          // 한글·한자·전각
                ch == ' ' -> size * 0.28f
                ch in "il.,:'|![]()" -> size * 0.28f
                ch in "mwMW@" -> size * 0.85f
                ch.isDigit() -> size * 0.55f
                ch in 'A'..'Z' -> size * 0.66f
                else -> size * 0.55f
            }
        }
        return if (bold) w * 1.03f else w
    }
}

/** PDF 에 넣을 하루치. dayNo 가 0 이면 여행 기간 밖 날짜. */
data class PdfDay(val date: LocalDate, val dayNo: Int, val entries: List<Expense>)

/** PDF 로 내보낼 내용 묶음. 화면에서 고른 기간·사진 포함 여부가 여기에 담긴다. */
data class PdfContent(
    val tripName: String,
    val tripStart: LocalDate,
    val tripEnd: LocalDate,
    val scopeLabel: String,
    val oneDay: Boolean,
    val days: List<PdfDay>,
    val total: Int,
    val card: Int,
    val cash: Int,
    val count: Int,
    val includePhotos: Boolean,
    val exportedOn: LocalDate
) {
    val photoCount: Int
        get() = if (!includePhotos) 0 else days.sumOf { d -> d.entries.sumOf { it.photos.size } }

    companion object {
        /** 장부에서 고른 기간(전체 또는 하루)만 뽑아 PDF 내용으로 만든다. */
        fun of(
            book: TripBook,
            tripId: String,
            day: LocalDate?,
            includePhotos: Boolean,
            today: LocalDate
        ): PdfContent? {
            val trip = book.trip(tripId) ?: return null
            val picked = book.entriesOf(tripId)
                .filter { day == null || it.date == day }
                .sortedWith(compareBy({ it.date }, { blankLast(it.time) }, { it.time }))

            val groups = picked.groupBy { it.date }.toSortedMap()
                .map { (date, list) ->
                    val no = (ChronoUnit.DAYS.between(trip.start, date) + 1).toInt()
                    PdfDay(date, if (no in 1..trip.dayCount) no else 0, list)
                }

            val scope = when {
                day == null -> "여행 기간 전체"
                else -> {
                    val no = (ChronoUnit.DAYS.between(trip.start, day) + 1).toInt()
                    val dayLabel = if (no in 1..trip.dayCount) "${no}일차" else "기간 밖"
                    "${PdfText.md(day)} (${CardSmsParser.weekdayKo(day)}) · $dayLabel"
                }
            }

            return PdfContent(
                tripName = trip.name,
                tripStart = trip.start,
                tripEnd = trip.end,
                scopeLabel = scope,
                oneDay = day != null,
                days = groups,
                total = picked.sumOf { it.amount },
                card = picked.filter { it.method == PayMethod.CARD }.sumOf { it.amount },
                cash = picked.filter { it.method == PayMethod.CASH }.sumOf { it.amount },
                count = picked.size,
                includePhotos = includePhotos,
                exportedOn = today
            )
        }

        private fun blankLast(time: String): Int = if (time.isBlank()) 1 else 0
    }
}

/** 만든 PDF 한 벌. */
data class PdfDocument(
    val pages: List<List<PdfOp>>,
    val width: Float,
    val height: Float,
    val stats: PdfStats
)

data class PdfStats(
    val pageCount: Int,
    val entryCount: Int,
    val photoCount: Int,
    val total: Int,
    val card: Int,
    val cash: Int
)

/** PDF 안에서 쓰는 글자 표현 — 화면(JS)과 같은 규칙으로 맞춘다. */
object PdfText {
    fun money(amount: Int): String = group(amount) + "원"

    fun group(amount: Int): String {
        val negative = amount < 0
        val digits = Math.abs(amount.toLong()).toString()
        val sb = StringBuilder()
        for ((i, ch) in digits.withIndex()) {
            if (i > 0 && (digits.length - i) % 3 == 0) sb.append(',')
            sb.append(ch)
        }
        return (if (negative) "-" else "") + sb
    }

    fun md(date: LocalDate): String = "${date.monthValue}.${date.dayOfMonth.toString().padStart(2, '0')}"

    fun ymd(date: LocalDate): String =
        "${date.year}.${date.monthValue.toString().padStart(2, '0')}.${date.dayOfMonth.toString().padStart(2, '0')}"

    fun mdWeek(date: LocalDate): String = "${md(date)} (${CardSmsParser.weekdayKo(date)})"

    fun koreanDate(date: LocalDate): String =
        "${date.year}년 ${date.monthValue}월 ${date.dayOfMonth}일 (${CardSmsParser.weekdayKo(date)})"

    /** 2026.11.30 (일) ~ 12.02 (수) · 2박 3일 */
    fun period(start: LocalDate, end: LocalDate): String {
        val days = (ChronoUnit.DAYS.between(start, end) + 1).toInt().coerceAtLeast(1)
        val tail = if (days == 1) "당일치기" else "${days - 1}박 ${days}일"
        return "${ymd(start)} (${CardSmsParser.weekdayKo(start)}) ~ ${md(end)} (${CardSmsParser.weekdayKo(end)}) · $tail"
    }

    fun fileName(tripName: String, day: LocalDate?, exportedOn: LocalDate): String {
        val safeTrip = tripName.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "")
            .replace(Regex("\\s+"), "")
            .take(24)
            .ifEmpty { "여행" }
        val scope = if (day == null) "전체" else md(day).replace(".", "")
        val stamp = exportedOn.toString().replace("-", "")
        return "여행비정산_${safeTrip}_${scope}_$stamp.pdf"
    }
}

/**
 * 사진을 PDF 에 넣을 크기 계산.
 * 원본 사진을 그대로 넣으면 PDF 가 무거워지고 정산에 방해되므로,
 * 긴 변을 [maxSide] px 로 줄이고 JPEG 품질을 낮춘다.
 */
object ImagePlan {
    const val MAX_SIDE = 480
    const val QUALITY = 72
    const val LIGHT_QUALITY = 60
    const val MAX_BYTES = 160_000

    /** 사진이 EXIF 로 90/270도 돌아 있으면 줄인 뒤 가로·세로를 바꿔야 찌그러지지 않는다. */
    fun fitOriented(srcWidth: Int, srcHeight: Int, rotated: Boolean, maxSide: Int = MAX_SIDE): Pair<Int, Int> {
        val (w, h) = fit(srcWidth, srcHeight, maxSide)
        return if (rotated) h to w else w to h
    }

    /** 긴 변을 maxSide 이하로 맞춘 (width, height). 원본이 작으면 그대로 둔다. */
    fun fit(srcWidth: Int, srcHeight: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0) return 1 to 1
        val longest = maxOf(srcWidth, srcHeight)
        if (longest <= maxSide) return srcWidth to srcHeight
        val ratio = maxSide.toFloat() / longest
        val w = (srcWidth * ratio).roundToInt().coerceAtLeast(1)
        val h = (srcHeight * ratio).roundToInt().coerceAtLeast(1)
        return w to h
    }

    /** 한 번 압축한 결과가 너무 크면 품질을 한 단계 더 낮춘다. */
    fun qualityFor(firstPassBytes: Int): Int = if (firstPassBytes > MAX_BYTES) LIGHT_QUALITY else QUALITY
}

/**
 * PDF 배치를 계산한다. 결과는 쪽마다의 그리기 명령 목록이다.
 */
class PdfLayout(
    private val measure: PdfMeasure = ApproxPdfMeasure(),
    val pageWidth: Float = 595f,
    val pageHeight: Float = 842f,
    private val marginX: Float = 36f,
    private val marginTop: Float = 40f,
    private val marginBottom: Float = 46f
) {
    private val cw: Float get() = pageWidth - marginX * 2

    // 표 열 위치 (왼쪽 기준)
    private val colDate = marginX + 6f
    private val colDateW = 74f
    private val colPlace = colDate + colDateW
    private val colPlaceW = 286f
    private val colPay = colPlace + colPlaceW + 6f
    private val colPayW = 40f
    private val colAmount = marginX + cw - 6f

    private val rowPadV = 4.2f
    private val rowText = 9.2f
    private val rowMemo = 8.2f
    private val lineH = 11.4f
    private val bandH = 19f
    private val headerRowH = 20f

    fun build(content: PdfContent): PdfDocument {
        val b = Builder()
        drawTitle(b, content)
        drawSummary(b, content)
        if (content.count == 0) {
            drawEmpty(b)
        } else {
            drawTable(b, content)
            if (content.includePhotos) drawPhotos(b, content)
        }
        drawFooters(b.pages, content)
        return PdfDocument(
            pages = b.pages,
            width = pageWidth,
            height = pageHeight,
            stats = PdfStats(
                pageCount = b.pages.size,
                entryCount = content.count,
                photoCount = content.photoCount,
                total = content.total,
                card = content.card,
                cash = content.cash
            )
        )
    }

    // ------------------------------------------------------------ 머리말·요약

    private fun drawTitle(b: Builder, content: PdfContent) {
        val top = b.y
        val title = ellipsize("${content.tripName} 정산", cw * 0.6f, 21f, true)
        b.text(marginX, top, title, 21f, bold = true)
        b.text(marginX, top + 26f, PdfText.period(content.tripStart, content.tripEnd), 10.2f, color = PdfColors.MUTED)
        b.text(marginX, top + 1f, content.scopeLabel, 10f, bold = true, color = PdfColors.ACCENT, align = PdfAlign.RIGHT, width = cw)
        b.text(marginX, top + 15f, "내보낸 날 ${PdfText.koreanDate(content.exportedOn)}", 9f, color = PdfColors.MUTED, align = PdfAlign.RIGHT, width = cw)
        b.line(marginX, top + 44f, marginX + cw, top + 44f, PdfColors.LINE, 1f)
        b.y = top + 44f
    }

    private fun drawSummary(b: Builder, content: PdfContent) {
        val top = b.y + 12f
        val h = 74f
        b.op(PdfOp.RectOp(marginX, top, cw, h, PdfColors.SOFT, PdfColors.LINE, 10f))
        b.text(marginX + 14f, top + 9f, if (content.oneDay) "그날 지출" else "총 지출", 9.5f, bold = true, color = PdfColors.MUTED)
        b.text(marginX + 14f, top + 22f, PdfText.money(content.total), 25f, bold = true)

        val cellW = 88f
        val startX = marginX + cw - 14f - cellW * 3
        val cells = listOf(
            Triple("카드", PdfText.money(content.card), PdfColors.CARD),
            Triple("현금", PdfText.money(content.cash), PdfColors.CASH),
            Triple("건수", "${content.count}건", PdfColors.INK)
        )
        cells.forEachIndexed { i, (label, value, color) ->
            val x = startX + cellW * i
            b.text(x, top + 12f, label, 9f, bold = true, color = PdfColors.MUTED)
            b.text(x, top + 28f, value, 11.5f, bold = true, color = color)
            if (i > 0) b.line(x - 10f, top + 12f, x - 10f, top + h - 14f, PdfColors.LINE, 0.7f)
        }
        b.y = top + h
    }

    private fun drawEmpty(b: Builder) {
        b.y += 40f
        b.text(marginX, b.y, "이 기간에 기록된 지출이 없습니다.", 12f, color = PdfColors.MUTED, align = PdfAlign.CENTER, width = cw)
        b.y += 24f
    }

    // ------------------------------------------------------------ 표

    private fun drawTable(b: Builder, content: PdfContent) {
        b.y += 18f
        b.ensure(headerRowH + bandH + rowMinHeight() * 2)
        tableHeader(b)
        content.days.forEachIndexed { index, day ->
            val last = index == content.days.lastIndex
            // 날짜 띠는 아래에 최소 두 줄이 남을 때만 그린다(띠만 남고 잘리는 것 방지)
            if (b.space() < bandH + rowMinHeight() * 2 + 12f) {
                b.newPage()
                tableHeader(b, continued = true)
            }
            dayBand(b, day, content.includePhotos)
            day.entries.forEach { entry ->
                val h = rowHeight(entry)
                if (b.space() < h) {
                    b.newPage()
                    tableHeader(b, continued = true)
                }
                entryRow(b, entry)
            }
            if (content.days.size > 1) daySubtotal(b, day)
            if (last) b.ensure(46f)
        }
        grandTotal(b, content)
    }

    private fun tableHeader(b: Builder, continued: Boolean = false) {
        val top = b.y
        b.op(PdfOp.RectOp(marginX, top, cw, headerRowH, PdfColors.BAND))
        b.text(colDate, top + 5f, "날짜 · 시간", 8.6f, bold = true, color = PdfColors.ACCENT)
        b.text(colPlace, top + 5f, if (continued) "사용처 (이어서)" else "사용처", 8.6f, bold = true, color = PdfColors.ACCENT)
        b.text(colPay, top + 5f, "결제", 8.6f, bold = true, color = PdfColors.ACCENT)
        b.text(colAmount, top + 5f, "금액", 8.6f, bold = true, color = PdfColors.ACCENT, align = PdfAlign.RIGHT, width = 0f)
        b.line(marginX, top + headerRowH, marginX + cw, top + headerRowH, PdfColors.LINE, 0.8f)
        b.y = top + headerRowH
    }

    private fun dayBand(b: Builder, day: PdfDay, photosOn: Boolean) {
        val top = b.y
        b.op(PdfOp.RectOp(marginX, top, cw, bandH, PdfColors.SOFT))
        val label = dayLabel(day)
        b.text(colDate, top + 4f, label, 9.4f, bold = true)
        if (photosOn) {
            val shots = day.entries.sumOf { it.photos.size }
            if (shots > 0) b.text(colAmount, top + 4.6f, "사진 ${shots}장", 8.2f, color = PdfColors.MUTED, align = PdfAlign.RIGHT, width = 0f)
        }
        b.y = top + bandH
    }

    private fun dayLabel(day: PdfDay): String =
        if (day.dayNo > 0) "${day.dayNo}일차 · ${PdfText.mdWeek(day.date)}"
        else "기간 밖 · ${PdfText.mdWeek(day.date)}"

    private fun rowHeight(entry: Expense): Float {
        val placeLines = wrap(entry.place.ifBlank { "사용처 없음" }, colPlaceW, rowText, false).size
        val extra = if (entry.memo.isBlank()) 0 else wrap(entry.memo, colPlaceW, rowMemo, false).size
        val lines = (placeLines + extra).coerceAtLeast(1)
        return (lines * lineH + rowPadV * 2).coerceAtLeast(rowMinHeight())
    }

    private fun rowMinHeight(): Float = lineH + rowPadV * 2

    private fun entryRow(b: Builder, entry: Expense) {
        val top = b.y
        val h = rowHeight(entry)
        val dateText = if (entry.time.isBlank()) PdfText.md(entry.date) else "${PdfText.md(entry.date)} ${entry.time}"
        b.text(colDate, top + rowPadV, dateText, 8.8f, color = PdfColors.MUTED)
        var y = top + rowPadV
        for (line in wrap(entry.place.ifBlank { "사용처 없음" }, colPlaceW, rowText, false)) {
            b.text(colPlace, y, line, rowText, color = if (entry.place.isBlank()) PdfColors.MUTED else PdfColors.INK)
            y += lineH
        }
        if (entry.memo.isNotBlank()) {
            for (line in wrap(entry.memo, colPlaceW, rowMemo, false)) {
                b.text(colPlace, y, line, rowMemo, color = PdfColors.MUTED)
                y += lineH - 1.4f
            }
        }
        val payColor = if (entry.method == PayMethod.CASH) PdfColors.CASH else PdfColors.CARD
        b.text(colPay, top + rowPadV, entry.method.label, 8.8f, bold = true, color = payColor)
        b.text(colAmount, top + rowPadV, PdfText.money(entry.amount), 9.6f, bold = true, align = PdfAlign.RIGHT, width = 0f)
        b.line(marginX, top + h, marginX + cw, top + h, PdfColors.LINE, 0.4f)
        b.y = top + h
    }

    private fun daySubtotal(b: Builder, day: PdfDay) {
        val h = 17f
        if (b.space() < h + 40f) b.newPage()
        val y = b.y
        val card = day.entries.filter { it.method == PayMethod.CARD }.sumOf { it.amount }
        val cash = day.entries.filter { it.method == PayMethod.CASH }.sumOf { it.amount }
        val parts = mutableListOf("${day.entries.size}건")
        if (card > 0) parts.add("카드 ${PdfText.group(card)}")
        if (cash > 0) parts.add("현금 ${PdfText.group(cash)}")
        b.text(colDate, y + 4f, "소계", 8.6f, bold = true, color = PdfColors.MUTED)
        b.text(colPlace, y + 4f, parts.joinToString(" · "), 8.4f, color = PdfColors.MUTED)
        b.text(colAmount, y + 3.4f, PdfText.money(day.entries.sumOf { it.amount }), 9.4f, bold = true, color = PdfColors.ACCENT, align = PdfAlign.RIGHT, width = 0f)
        b.y = y + h
    }

    private fun grandTotal(b: Builder, content: PdfContent) {
        b.ensure(64f)
        b.y += 8f
        val top = b.y
        val h = 46f
        b.op(PdfOp.RectOp(marginX, top, cw, h, PdfColors.BAND, null, 8f))
        val label = if (content.oneDay) "그날 합계" else "여행 전체 합계"
        b.text(marginX + 12f, top + 8f, "$label (${content.count}건)", 10f, bold = true)
        b.text(
            marginX + 12f, top + 24f,
            "카드 ${PdfText.money(content.card)} · 현금 ${PdfText.money(content.cash)}",
            8.8f, color = PdfColors.MUTED
        )
        b.text(colAmount - 12f, top + 13f, PdfText.money(content.total), 15f, bold = true, color = PdfColors.ACCENT, align = PdfAlign.RIGHT, width = 0f)
        b.y = top + h
    }

    // ------------------------------------------------------------ 사진

    private data class Shot(val entry: Expense, val name: String, val day: PdfDay)

    private fun drawPhotos(b: Builder, content: PdfContent) {
        val shots = content.days.flatMap { d -> d.entries.flatMap { e -> e.photos.map { Shot(e, it, d) } } }
        if (shots.isEmpty()) return

        b.ensure(70f)
        b.y += 20f
        b.text(marginX, b.y, "첨부 사진", 13f, bold = true)
        b.text(marginX + 74f, b.y + 2f, "${shots.size}장 · 원본을 줄여 넣었습니다", 8.6f, color = PdfColors.MUTED)
        b.y += 20f

        val gap = 8f
        val cols = 3
        val cellW = (cw - gap * (cols - 1)) / cols
        val imgH = 104f
        val captionH = 21f
        val cellH = imgH + captionH

        shots.groupBy { it.day }.forEach { (day, dayShots) ->
            if (b.space() < 20f + cellH) {
                b.newPage()
            }
            b.text(marginX, b.y, dayLabel(day), 9.2f, bold = true, color = PdfColors.ACCENT)
            b.line(marginX, b.y + 15f, marginX + cw, b.y + 15f, PdfColors.LINE, 0.7f)
            b.y += 19f
            dayShots.chunked(cols).forEach { rowShots ->
                if (b.space() < cellH) b.newPage()
                val top = b.y
                rowShots.forEachIndexed { i, shot ->
                    val x = marginX + (cellW + gap) * i
                    b.op(PdfOp.RectOp(x, top, cellW, imgH, 0xF3F6FB, PdfColors.LINE, 4f))
                    b.op(PdfOp.ImageOp(shot.name, x + 1.6f, top + 1.6f, cellW - 3.2f, imgH - 3.2f))
                    val place = ellipsize(shot.entry.place.ifBlank { "사진" }, cellW - 2f, 7.9f, false)
                    b.text(x + 1f, top + imgH + 2f, place, 7.9f, color = PdfColors.INK)
                    val pay = if (shot.entry.method == PayMethod.CASH) "현금" else "카드"
                    b.text(x + 1f, top + imgH + 11.4f, "${PdfText.money(shot.entry.amount)} · $pay", 7.6f, color = PdfColors.MUTED)
                }
                b.y = top + cellH + 6f
            }
            b.y += 4f
        }
    }

    // ------------------------------------------------------------ 꼬리말

    private fun drawFooters(pages: List<MutableList<PdfOp>>, content: PdfContent) {
        pages.forEachIndexed { i, ops ->
            val y = pageHeight - 30f
            ops.add(PdfOp.LineOp(marginX, y - 10f, marginX + cw, y - 10f, PdfColors.LINE, 0.7f))
            val left = "여행비 정산기 · ${content.tripName}"
            ops.add(PdfOp.TextOp(marginX, y, ellipsize(left, cw * 0.7f, 8f, false), 8f, false, PdfColors.MUTED))
            val total = "${i + 1} / ${pages.size}쪽"
            val w = measure.width(total, 8f, false)
            ops.add(PdfOp.TextOp(marginX + cw - w, y, total, 8f, false, PdfColors.MUTED))
        }
    }

    // ------------------------------------------------------------ 도우미

    private fun wrap(text: String, maxWidth: Float, size: Float, bold: Boolean): List<String> {
        if (text.isBlank()) return listOf("")
        val out = mutableListOf<String>()
        var line = ""
        for (word in text.trim().split(' ')) {
            var rest = word
            while (rest.isNotEmpty()) {
                val candidate = if (line.isEmpty()) rest else "$line $rest"
                if (measure.width(candidate, size, bold) <= maxWidth) {
                    line = candidate
                    rest = ""
                    continue
                }
                if (line.isNotEmpty()) {
                    out.add(line)
                    line = ""
                    continue
                }
                // 한 단어가 폭보다 길면 글자 단위로 끊는다
                val buffer = StringBuilder()
                var i = 0
                while (i < rest.length) {
                    val next = buffer.toString() + rest[i]
                    if (buffer.isNotEmpty() && measure.width(next, size, bold) > maxWidth) break
                    buffer.append(rest[i])
                    i++
                }
                out.add(buffer.toString())
                rest = rest.substring(i)
            }
        }
        if (line.isNotEmpty()) out.add(line)
        return if (out.isEmpty()) listOf("") else out
    }

    private fun ellipsize(text: String, maxWidth: Float, size: Float, bold: Boolean): String {
        if (measure.width(text, size, bold) <= maxWidth) return text
        var cut = text
        while (cut.isNotEmpty() && measure.width("$cut…", size, bold) > maxWidth) {
            cut = cut.substring(0, cut.length - 1)
        }
        return if (cut.isEmpty()) "…" else "$cut…"
    }

    /** 한 쪽씩 그리면서 커서(y)를 내려 가는 그리기 도우미. */
    private inner class Builder {
        val pages = mutableListOf<MutableList<PdfOp>>()
        private var ops = mutableListOf<PdfOp>()
        var y = marginTop

        init {
            pages.add(ops)
        }

        fun space(): Float = (pageHeight - marginBottom) - y

        fun ensure(h: Float) {
            if (space() < h) newPage()
        }

        fun newPage() {
            if (ops.isEmpty() && pages.size == 1) {
                y = marginTop
                return
            }
            ops = mutableListOf()
            pages.add(ops)
            y = marginTop
        }

        fun op(op: PdfOp) {
            ops.add(op)
        }

        fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float) {
            ops.add(PdfOp.LineOp(x1, y1, x2, y2, color, width))
        }

        fun text(
            x: Float,
            top: Float,
            text: String,
            size: Float,
            bold: Boolean = false,
            color: Int = PdfColors.INK,
            align: PdfAlign = PdfAlign.LEFT,
            width: Float = 0f
        ) {
            if (text.isEmpty()) return
            val w = if (align == PdfAlign.LEFT) 0f else measure.width(text, size, bold)
            val tx = when (align) {
                PdfAlign.LEFT -> x
                PdfAlign.CENTER -> x + width / 2f - w / 2f
                PdfAlign.RIGHT -> x + width - w
            }
            ops.add(PdfOp.TextOp(tx, top + size * 0.82f, text, size, bold, color))
        }
    }
}
