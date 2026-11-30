package com.nurungji.tripexpense

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** 결제수단 — 카드와 현금 둘만 센다. */
enum class PayMethod(val key: String, val label: String) {
    CARD("card", "카드"),
    CASH("cash", "현금");

    companion object {
        fun of(key: String?): PayMethod = if (key == CASH.key) CASH else CARD
    }
}

/** 여행 한 건. 이름과 기간은 화면에서 바꿀 수 있다. */
data class Trip(
    val id: String,
    var name: String,
    var start: LocalDate,
    var end: LocalDate
) {
    val dayCount: Int
        get() = (ChronoUnit.DAYS.between(start, end) + 1).toInt().coerceAtLeast(1)
}

/** 지출 한 건. 법카 앱과 달리 '더한 금액' 하나만 본다.
 *  photos 는 앱 저장소(filesDir/photos) 안의 파일 이름 목록이다(영수증·여행 사진). */
data class Expense(
    val id: String,
    val tripId: String,
    val date: LocalDate,
    val place: String,
    val amount: Int,
    val method: PayMethod,
    val memo: String = "",
    val time: String = "",
    val photos: List<String> = emptyList()
)

/** 여행에 보관하는 문서(PDF). fileName 은 앱 저장소(filesDir/docs) 안의 실제 파일 이름. */
data class TripDoc(
    val id: String,
    val tripId: String,
    val name: String,
    val fileName: String,
    val size: Long,
    val added: String
)

/** 하루치 묶음. dayNo 는 여행 안에서 며칠째인지(기간 밖이면 0). */data class DayGroup(
    val date: LocalDate,
    val dayNo: Int,
    val total: Int,
    val card: Int,
    val cash: Int,
    val entries: List<Expense>
)

/** 상단 요약 카드에 그대로 올라가는 숫자. */
data class TripSummary(
    val trip: Trip,
    val total: Int,
    val card: Int,
    val cash: Int,
    val count: Int,
    val perDay: Int,
    val todaySpent: Int,
    val elapsed: Int,
    val phase: String,
    val days: List<DayGroup>
)

/**
 * 여행비 장부.
 *
 * - 여행(정산 묶음)을 여러 개 두고 하나를 골라 쓴다.
 * - 지출은 '더하기'만 한다. 예산·잔액 개념은 없다(법카 앱과 다른 점).
 * - 저장은 탭 구분 텍스트로 해서 안드로이드 밖(JVM 테스트)에서도 그대로 검증한다.
 */
class TripBook(var selectedTripId: String = "") {

    val trips = mutableListOf<Trip>()
    val entries = mutableListOf<Expense>()
    val docs = mutableListOf<TripDoc>()

    // ---------------------------------------------------------------- 여행

    fun trip(id: String?): Trip? = trips.firstOrNull { it.id == id }

    fun currentTrip(): Trip? = trip(selectedTripId) ?: trips.firstOrNull()

    fun select(id: String): Boolean {
        val found = trip(id) ?: return false
        selectedTripId = found.id
        return true
    }

    fun addTrip(name: String, start: LocalDate, end: LocalDate): Trip {
        val (from, to) = order(start, end)
        val trip = Trip(
            id = UUID.randomUUID().toString().replace("-", "").take(10),
            name = name.trim().ifEmpty { "새 여행" },
            start = from,
            end = to
        )
        trips.add(trip)
        selectedTripId = trip.id
        return trip
    }

    fun updateTrip(id: String, name: String, start: LocalDate, end: LocalDate): Boolean {
        val trip = trip(id) ?: return false
        val (from, to) = order(start, end)
        trip.name = name.trim().ifEmpty { trip.name }
        trip.start = from
        trip.end = to
        return true
    }

    /** 여행을 지우면 그 여행의 지출도 함께 지운다. */
    fun deleteTrip(id: String): Boolean {
        val trip = trip(id) ?: return false
        trips.remove(trip)
        entries.removeAll { it.tripId == id }
        docs.removeAll { it.tripId == id }
        if (selectedTripId == id) selectedTripId = trips.lastOrNull()?.id ?: ""
        return true
    }

    /** 여행이 하나도 없으면 손으로 고칠 수 있는 기본 여행을 하나 만든다. */
    fun ensureSeed(today: LocalDate): Trip {
        currentTrip()?.let { return it }
        return addTrip("제주여행", today, today.plusDays(2))
    }

    // ---------------------------------------------------------------- 지출

    fun entriesOf(tripId: String): List<Expense> = entries.filter { it.tripId == tripId }

    fun addEntry(
        tripId: String,
        date: LocalDate,
        place: String,
        amount: Int,
        method: PayMethod,
        memo: String = "",
        time: String = "",
        photos: List<String> = emptyList()
    ): Expense? {
        if (trip(tripId) == null) return null
        if (amount <= 0) return null
        val entry = Expense(
            id = UUID.randomUUID().toString().replace("-", "").take(10),
            tripId = tripId,
            date = date,
            place = place.trim(),
            amount = amount,
            method = method,
            memo = memo.trim(),
            time = time,
            photos = photos.filter { it.isNotBlank() }.distinct()
        )
        entries.add(entry)
        return entry
    }

    /** 문자에서 읽은 내용을 그대로 등록한다(결제수단은 카드 고정, 화면에서 바꿀 수 있다). */
    fun addParsed(tripId: String, parsed: ParsedSms): Expense? {
        val date = parsed.date ?: return null
        if (parsed.amount <= 0 || parsed.cancelled) return null
        return addEntry(tripId, date, parsed.place, parsed.amount, PayMethod.CARD, "", parsed.time)
    }

    fun findEntry(id: String): Expense? = entries.firstOrNull { it.id == id }

    fun updateEntry(
        id: String,
        date: LocalDate,
        place: String,
        amount: Int,
        method: PayMethod,
        memo: String = "",
        time: String = "",
        photos: List<String>? = null
    ): Boolean {
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0 || amount <= 0) return false
        val old = entries[index]
        entries[index] = old.copy(
            date = date,
            place = place.trim(),
            amount = amount,
            method = method,
            memo = memo.trim(),
            time = time,
            photos = photos?.filter { it.isNotBlank() }?.distinct() ?: old.photos
        )
        return true
    }

    /** 내역을 지울 때 함께 지워야 할 사진 이름들. */
    fun photosOf(id: String): List<String> = findEntry(id)?.photos ?: emptyList()

    fun deleteEntry(id: String): Boolean = entries.removeAll { it.id == id }

    // ---------------------------------------------------------------- 문서(PDF)

    fun docsOf(tripId: String): List<TripDoc> =
        docs.filter { it.tripId == tripId }.sortedByDescending { it.added }

    fun addDoc(tripId: String, name: String, fileName: String, size: Long, added: String): TripDoc? {
        if (trip(tripId) == null || fileName.isBlank()) return null
        val doc = TripDoc(
            id = UUID.randomUUID().toString().replace("-", "").take(10),
            tripId = tripId,
            name = name.trim().ifEmpty { fileName },
            fileName = fileName,
            size = size,
            added = added
        )
        docs.add(doc)
        return doc
    }

    fun findDoc(id: String): TripDoc? = docs.firstOrNull { it.id == id }

    fun deleteDoc(id: String): TripDoc? {
        val doc = findDoc(id) ?: return null
        docs.remove(doc)
        return doc
    }

    // ---------------------------------------------------------------- 계산

    fun summary(tripId: String, today: LocalDate): TripSummary? {
        val trip = trip(tripId) ?: return null
        val list = entriesOf(tripId)

        val total = list.sumOf { it.amount }
        val card = list.filter { it.method == PayMethod.CARD }.sumOf { it.amount }
        val cash = list.filter { it.method == PayMethod.CASH }.sumOf { it.amount }

        val phase = when {
            today.isBefore(trip.start) -> "upcoming"
            today.isAfter(trip.end) -> "past"
            else -> "ongoing"
        }
        val elapsed = when (phase) {
            "upcoming" -> 0
            "past" -> trip.dayCount
            else -> (ChronoUnit.DAYS.between(trip.start, today) + 1).toInt()
        }
        val perDay = if (elapsed > 0) total / elapsed else 0
        val todaySpent = list.filter { it.date == today }.sumOf { it.amount }

        val days = list
            .groupBy { it.date }
            .toSortedMap(reverseOrder())
            .map { (date, dayEntries) ->
                val dayNo = (ChronoUnit.DAYS.between(trip.start, date) + 1).toInt()
                    .takeIf { it in 1..trip.dayCount } ?: 0
                DayGroup(
                    date = date,
                    dayNo = dayNo,
                    total = dayEntries.sumOf { it.amount },
                    card = dayEntries.filter { it.method == PayMethod.CARD }.sumOf { it.amount },
                    cash = dayEntries.filter { it.method == PayMethod.CASH }.sumOf { it.amount },
                    entries = dayEntries.sortedWith(compareBy({ blankLast(it.time) }, { it.time }))
                )
            }

        return TripSummary(
            trip = trip,
            total = total,
            card = card,
            cash = cash,
            count = list.size,
            perDay = perDay,
            todaySpent = todaySpent,
            elapsed = elapsed,
            phase = phase,
            days = days
        )
    }

    /** 시각이 없는 내역은 그 날 맨 뒤에 둔다. */
    private fun blankLast(time: String): Int = if (time.isBlank()) 1 else 0

    private fun order(a: LocalDate, b: LocalDate): Pair<LocalDate, LocalDate> =
        if (a.isAfter(b)) b to a else a to b

    // ---------------------------------------------------------------- 저장

    fun serialize(): String {
        val sb = StringBuilder()
        sb.append("v1\n")
        sb.append("s\t").append(selectedTripId).append('\n')
        for (trip in trips) {
            sb.append("t\t").append(trip.id).append('\t')
                .append(escape(trip.name)).append('\t')
                .append(trip.start).append('\t')
                .append(trip.end).append('\n')
        }
        for (e in entries) {
            sb.append("e\t").append(e.id).append('\t')
                .append(e.tripId).append('\t')
                .append(e.date).append('\t')
                .append(e.amount).append('\t')
                .append(e.method.key).append('\t')
                .append(e.time).append('\t')
                .append(escape(e.place)).append('\t')
                .append(escape(e.memo)).append('\t')
                .append(e.photos.joinToString(";")).append('\n')
        }
        for (d in docs) {
            sb.append("p\t").append(d.id).append('\t')
                .append(d.tripId).append('\t')
                .append(escape(d.name)).append('\t')
                .append(d.fileName).append('\t')
                .append(d.size).append('\t')
                .append(d.added).append('\n')
        }
        return sb.toString()
    }

    companion object {
        private fun escape(s: String): String = s
            .replace("\\", "\\\\")
            .replace("\t", "\\t")
            .replace("\n", "\\n")

        private fun unescape(s: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        't' -> { out.append('\t'); i += 2; continue }
                        'n' -> { out.append('\n'); i += 2; continue }
                        '\\' -> { out.append('\\'); i += 2; continue }
                    }
                }
                out.append(c)
                i++
            }
            return out.toString()
        }

        fun parse(text: String?): TripBook {
            val book = TripBook()
            if (text.isNullOrBlank()) return book
            val lines = text.split('\n')
            if (lines.firstOrNull()?.trim() != "v1") return book
            for (line in lines.drop(1)) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                when (parts[0]) {
                    "s" -> book.selectedTripId = parts.getOrNull(1) ?: ""
                    "t" -> {
                        val id = parts.getOrNull(1) ?: continue
                        val name = unescape(parts.getOrNull(2) ?: "")
                        val start = runCatching { LocalDate.parse(parts.getOrNull(3) ?: "") }.getOrNull() ?: continue
                        val end = runCatching { LocalDate.parse(parts.getOrNull(4) ?: "") }.getOrNull() ?: continue
                        runCatching { book.trips.add(Trip(id, name, start, end)) }
                    }
                    "e" -> {
                        val id = parts.getOrNull(1) ?: continue
                        val tripId = parts.getOrNull(2) ?: continue
                        val date = runCatching { LocalDate.parse(parts.getOrNull(3) ?: "") }.getOrNull() ?: continue
                        val amount = parts.getOrNull(4)?.toIntOrNull() ?: continue
                        val method = PayMethod.of(parts.getOrNull(5))
                        val time = parts.getOrNull(6) ?: ""
                        val place = unescape(parts.getOrNull(7) ?: "")
                        val memo = unescape(parts.getOrNull(8) ?: "")
                        val photos = (parts.getOrNull(9) ?: "")
                            .split(';')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                        runCatching {
                            book.entries.add(Expense(id, tripId, date, place, amount, method, memo, time, photos))
                        }
                    }
                    "p" -> {
                        val id = parts.getOrNull(1) ?: continue
                        val tripId = parts.getOrNull(2) ?: continue
                        val name = unescape(parts.getOrNull(3) ?: "")
                        val fileName = parts.getOrNull(4) ?: continue
                        val size = parts.getOrNull(5)?.toLongOrNull() ?: 0L
                        val added = parts.getOrNull(6) ?: ""
                        runCatching { book.docs.add(TripDoc(id, tripId, name, fileName, size, added)) }
                    }
                }
            }
            return book
        }
    }
}
