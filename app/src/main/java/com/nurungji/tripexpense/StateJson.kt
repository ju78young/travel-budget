package com.nurungji.tripexpense

import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 웹 화면(assets/www)이 그대로 읽는 JSON을 만든다.
 * 안드로이드 클래스에 기대지 않으므로 JVM 단위 테스트에서도 같은 JSON을 검증/생성할 수 있다.
 */
/**
 * 사진 파일을 웹 화면이 읽을 수 있는 주소로 바꿔 준다.
 * 앱에서는 filesDir/photos 아래를 file:// 주소로, 미리보기·테스트에서는 임시 경로를 쓴다.
 */
data class MediaUrls(
    val photo: (String) -> String = { "file:///android_asset/www/img/$it" },
    val thumb: (String) -> String = { "file:///android_asset/www/img/$it" }
) {
    companion object {
        val preview = MediaUrls()
    }
}

object StateJson {

    private val MM_DD = DateTimeFormatter.ofPattern("M/d")

    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    fun state(
        book: TripBook,
        today: LocalDate,
        media: MediaUrls = MediaUrls.preview
    ): String {
        val trip = book.currentTrip()
        val summary = trip?.let { book.summary(it.id, today) }

        val sb = StringBuilder()
        sb.append('{')
        sb.append("\"ok\":true,")
        sb.append("\"today\":").append(quote(today.toString())).append(',')
        sb.append("\"todayLabel\":").append(quote(label(today))).append(',')
        sb.append("\"appVersion\":").append(quote(BuildInfo.VERSION_NAME)).append(',')

        if (summary == null) {
            sb.append("\"trip\":null,")
            sb.append("\"total\":0,\"card\":0,\"cash\":0,\"count\":0,\"perDay\":0,")
            sb.append("\"todaySpent\":0,\"dayNo\":0,\"phase\":\"none\",")
            sb.append("\"days\":[],\"docs\":[],")
            sb.append("\"trips\":[],")
            sb.append("\"entryCount\":0")
            sb.append('}')
            return sb.toString()
        }

        sb.append("\"trip\":{")
        sb.append("\"id\":").append(quote(summary.trip.id)).append(',')
        sb.append("\"name\":").append(quote(summary.trip.name)).append(',')
        sb.append("\"start\":").append(quote(summary.trip.start.toString())).append(',')
        sb.append("\"end\":").append(quote(summary.trip.end.toString())).append(',')
        sb.append("\"startLabel\":").append(quote(mmdd(summary.trip.start))).append(',')
        sb.append("\"endLabel\":").append(quote(mmdd(summary.trip.end))).append(',')
        sb.append("\"period\":").append(quote(periodLabel(summary.trip.start, summary.trip.end))).append(',')
        sb.append("\"dayCount\":").append(summary.trip.dayCount)
        sb.append("},")

        sb.append("\"total\":").append(summary.total).append(',')
        sb.append("\"card\":").append(summary.card).append(',')
        sb.append("\"cash\":").append(summary.cash).append(',')
        sb.append("\"count\":").append(summary.count).append(',')
        sb.append("\"perDay\":").append(summary.perDay).append(',')
        sb.append("\"todaySpent\":").append(summary.todaySpent).append(',')
        sb.append("\"dayNo\":").append(if (summary.phase == "ongoing") summary.elapsed else 0).append(',')
        sb.append("\"phase\":").append(quote(summary.phase)).append(',')

        sb.append("\"days\":[")
        summary.days.forEachIndexed { i, d ->
            if (i > 0) sb.append(',')
            sb.append('{')
            sb.append("\"date\":").append(quote(d.date.toString())).append(',')
            sb.append("\"mmdd\":").append(quote(mmdd(d.date))).append(',')
            sb.append("\"weekday\":").append(quote(CardSmsParser.weekdayKo(d.date))).append(',')
            sb.append("\"dayNo\":").append(d.dayNo).append(',')
            sb.append("\"total\":").append(d.total).append(',')
            sb.append("\"card\":").append(d.card).append(',')
            sb.append("\"cash\":").append(d.cash).append(',')
            sb.append("\"isToday\":").append(d.date == today).append(',')
            sb.append("\"entries\":[")
            d.entries.forEachIndexed { j, e ->
                if (j > 0) sb.append(',')
                sb.append('{')
                sb.append("\"id\":").append(quote(e.id)).append(',')
                sb.append("\"date\":").append(quote(e.date.toString())).append(',')
                sb.append("\"place\":").append(quote(e.place)).append(',')
                sb.append("\"amount\":").append(e.amount).append(',')
                sb.append("\"method\":").append(quote(e.method.key)).append(',')
                sb.append("\"methodLabel\":").append(quote(e.method.label)).append(',')
                sb.append("\"memo\":").append(quote(e.memo)).append(',')
                sb.append("\"time\":").append(quote(e.time)).append(',')
                sb.append("\"photos\":[")
                e.photos.forEachIndexed { k, name ->
                    if (k > 0) sb.append(',')
                    sb.append('{')
                    sb.append("\"name\":").append(quote(name)).append(',')
                    sb.append("\"url\":").append(quote(media.photo(name))).append(',')
                    sb.append("\"thumb\":").append(quote(media.thumb(name)))
                    sb.append('}')
                }
                sb.append(']')
                sb.append('}')
            }
            sb.append("]}")
        }
        sb.append("],")

        // 여행 문서(PDF) 보관함
        sb.append("\"docs\":[")
        book.docsOf(summary.trip.id).forEachIndexed { i, d ->
            if (i > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":").append(quote(d.id)).append(',')
            sb.append("\"name\":").append(quote(d.name)).append(',')
            sb.append("\"fileName\":").append(quote(d.fileName)).append(',')
            sb.append("\"size\":").append(d.size).append(',')
            sb.append("\"sizeLabel\":").append(quote(sizeLabel(d.size))).append(',')
            sb.append("\"added\":").append(quote(d.added))
            sb.append('}')
        }
        sb.append("],")

        // 여행 전환 목록 (여행마다 합계를 함께 보여 준다)
        sb.append("\"trips\":[")
        book.trips.forEachIndexed { i, t ->
            if (i > 0) sb.append(',')
            val s = book.summary(t.id, today)
            sb.append('{')
            sb.append("\"id\":").append(quote(t.id)).append(',')
            sb.append("\"name\":").append(quote(t.name)).append(',')
            sb.append("\"period\":").append(quote(periodLabel(t.start, t.end))).append(',')
            sb.append("\"start\":").append(quote(t.start.toString())).append(',')
            sb.append("\"end\":").append(quote(t.end.toString())).append(',')
            sb.append("\"total\":").append(s?.total ?: 0).append(',')
            sb.append("\"count\":").append(s?.count ?: 0).append(',')
            sb.append("\"selected\":").append(t.id == summary.trip.id)
            sb.append('}')
        }
        sb.append("],")

        sb.append("\"entryCount\":").append(book.entries.size)
        sb.append('}')
        return sb.toString()
    }

    fun parseResult(p: ParsedSms, today: LocalDate): String {
        val date = p.date
        val sb = StringBuilder()
        sb.append('{')
        sb.append("\"ok\":").append(p.ok).append(',')
        sb.append("\"cancelled\":").append(p.cancelled).append(',')
        sb.append("\"amount\":").append(p.amount).append(',')
        sb.append("\"date\":").append(if (date == null) "null" else quote(date.toString())).append(',')
        sb.append("\"mmdd\":").append(if (date == null) "\"\"" else quote(mmdd(date))).append(',')
        sb.append("\"weekday\":").append(if (date == null) "\"\"" else quote(CardSmsParser.weekdayKo(date))).append(',')
        sb.append("\"place\":").append(quote(p.place)).append(',')
        sb.append("\"time\":").append(quote(p.time)).append(',')
        sb.append("\"warning\":").append(quote(p.warning)).append(',')
        sb.append("\"today\":").append(quote(today.toString()))
        sb.append('}')
        return sb.toString()
    }

    private fun sizeLabel(bytes: Long): String = when {
        bytes <= 0L -> ""
        bytes < 1024 -> "${bytes}B"
        bytes < 1024 * 1024 -> "${bytes / 1024}KB"
        else -> String.format("%.1fMB", bytes / 1024.0 / 1024.0)
    }

    private fun label(date: LocalDate): String =
        "${date.monthValue}월 ${date.dayOfMonth}일 ${CardSmsParser.weekdayKo(date)}요일"

    private fun mmdd(date: LocalDate): String = date.format(MM_DD)

    fun periodLabel(start: LocalDate, end: LocalDate): String {
        val left = "${start.monthValue}.${String.format("%02d", start.dayOfMonth)}(${CardSmsParser.weekdayKo(start)})"
        val right = "${end.monthValue}.${String.format("%02d", end.dayOfMonth)}(${CardSmsParser.weekdayKo(end)})"
        return "$left ~ $right"
    }
}

/** 화면에 표시할 앱 버전 (build.gradle.kts 의 versionName 과 맞춘다). */
object BuildInfo {
    const val VERSION_NAME = "1.0.0"
}
