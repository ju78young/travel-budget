package com.nurungji.tripexpense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 여행 장부 — 여행 전환·더하기 집계·카드/현금 구분·사진·문서·저장/불러오기. */
class TripBookTest {

    private val today = LocalDate.of(2026, 11, 30)

    private fun book(): TripBook {
        val b = TripBook()
        b.addTrip("제주여행", LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2))
        return b
    }

    // ---------------------------------------------------------------- 여행

    @Test
    fun `여행을 만들면 그 여행이 선택된다`() {
        val b = book()
        assertEquals("제주여행", b.currentTrip()?.name)
        assertEquals(3, b.currentTrip()?.dayCount)
    }

    @Test
    fun `여러 여행을 만들고 바꿔 쓸 수 있다`() {
        val b = book()
        val first = b.currentTrip()!!.id
        b.addTrip("부산 나들이", today, today.plusDays(1))
        val second = b.currentTrip()!!.id
        assertTrue(b.select(first))
        assertEquals("제주여행", b.currentTrip()?.name)
        assertTrue(b.select(second))
        assertEquals("부산 나들이", b.currentTrip()?.name)
    }

    @Test
    fun `시작일이 종료일보다 뒤면 순서를 바로잡는다`() {
        val b = TripBook()
        b.addTrip("뒤집힌 여행", LocalDate.of(2026, 12, 2), LocalDate.of(2026, 11, 30))
        assertEquals(LocalDate.of(2026, 11, 30), b.currentTrip()?.start)
        assertEquals(LocalDate.of(2026, 12, 2), b.currentTrip()?.end)
    }

    @Test
    fun `여행 이름과 기간을 고친다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        assertTrue(b.updateTrip(id, "제주 3박4일", LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 3)))
        assertEquals("제주 3박4일", b.currentTrip()?.name)
        assertEquals(4, b.currentTrip()?.dayCount)
    }

    @Test
    fun `여행을 지우면 그 여행 지출도 함께 지워진다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.addEntry(id, today, "공항 주차비", 12_000, PayMethod.CARD)
        b.addTrip("다른 여행", today, today)
        b.addEntry(b.currentTrip()!!.id, today, "커피", 5_000, PayMethod.CASH)
        assertTrue(b.deleteTrip(id))
        assertEquals(1, b.entries.size)
        assertEquals("다른 여행", b.currentTrip()?.name)
    }

    @Test
    fun `여행이 없으면 기본 여행을 만든다`() {
        val b = TripBook()
        val seed = b.ensureSeed(today)
        assertEquals(today, seed.start)
        assertEquals(today.plusDays(2), seed.end)
        assertEquals(1, b.trips.size)
        // 다시 불러도 여행이 늘지 않는다
        b.ensureSeed(today)
        assertEquals(1, b.trips.size)
    }

    // ---------------------------------------------------------------- 더하기 집계

    @Test
    fun `카드와 현금을 나눠 더한다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.addEntry(id, today, "공항 주차비", 12_000, PayMethod.CARD)
        b.addEntry(id, today, "고등어횟집", 45_000, PayMethod.CASH)
        b.addEntry(id, today.plusDays(1), "카페", 8_500, PayMethod.CARD)

        val s = b.summary(id, today)!!
        assertEquals(65_500, s.total)
        assertEquals(20_500, s.card)
        assertEquals(45_000, s.cash)
        assertEquals(3, s.count)
        assertEquals(57_000, s.todaySpent)
    }

    @Test
    fun `지출이 없으면 0원이다`() {
        val b = book()
        val s = b.summary(b.currentTrip()!!.id, today)!!
        assertEquals(0, s.total)
        assertEquals(0, s.count)
        assertTrue(s.days.isEmpty())
    }

    @Test
    fun `나흘째 날 하루 평균은 4로 나눈다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.updateTrip(id, "제주여행", LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 2))
        b.addEntry(id, today, "점심", 40_000, PayMethod.CARD)
        val s = b.summary(id, today)!!
        assertEquals(3, s.elapsed)       // 11/28·29·30 → 3일째
        assertEquals(13_333, s.perDay)   // 40,000 / 3
    }

    @Test
    fun `날짜별로 묶고 최근 날짜가 위로 온다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.addEntry(id, LocalDate.of(2026, 11, 30), "주차비", 12_000, PayMethod.CARD, time = "14:10")
        b.addEntry(id, LocalDate.of(2026, 12, 1), "카페", 8_500, PayMethod.CARD, time = "10:00")
        b.addEntry(id, LocalDate.of(2026, 12, 1), "횟집", 30_000, PayMethod.CASH, time = "19:00")

        val days = b.summary(id, today)!!.days
        assertEquals(2, days.size)
        assertEquals(LocalDate.of(2026, 12, 1), days[0].date)
        assertEquals(2, days[0].dayNo)
        assertEquals(38_500, days[0].total)
        assertEquals(8_500, days[0].card)
        assertEquals(30_000, days[0].cash)
        assertEquals(2, days[0].entries.size)
        assertEquals("카페", days[0].entries[0].place)  // 시각 순
        assertEquals(1, days[1].dayNo)
    }

    @Test
    fun `여행 기간 밖 날짜는 dayNo 0 으로 표시된다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.addEntry(id, LocalDate.of(2026, 12, 20), "집 근처 마트", 5_000, PayMethod.CARD)
        val day = b.summary(id, today)!!.days.first()
        assertEquals(0, day.dayNo)
    }

    @Test
    fun `여행 전에는 0일차이고 하루 평균은 0이다`() {
        val b = book()
        val s = b.summary(b.currentTrip()!!.id, LocalDate.of(2026, 11, 25))!!
        assertEquals("upcoming", s.phase)
        assertEquals(0, s.elapsed)
        assertEquals(0, s.perDay)
    }

    @Test
    fun `여행이 끝나면 past 이고 전체 일수로 나눈다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.addEntry(id, LocalDate.of(2026, 12, 1), "카페", 9_000, PayMethod.CARD)
        val s = b.summary(id, LocalDate.of(2026, 12, 10))!!
        assertEquals("past", s.phase)
        assertEquals(3, s.elapsed)
        assertEquals(3_000, s.perDay)
    }

    // ---------------------------------------------------------------- 수정·삭제

    @Test
    fun `합계가 0 이하인 지출은 넣지 않는다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        assertNull(b.addEntry(id, today, "실수", 0, PayMethod.CARD))
        assertNull(b.addEntry(id, today, "실수", -100, PayMethod.CASH))
        assertNull(b.addEntry("없는여행", today, "실수", 100, PayMethod.CARD))
        assertEquals(0, b.entries.size)
    }

    @Test
    fun `지출을 고치면 결제수단과 금액이 바뀐다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        val entry = b.addEntry(id, today, "주차비", 12_000, PayMethod.CARD)!!
        assertTrue(b.updateEntry(entry.id, today, "주차비", 15_000, PayMethod.CASH, "이틀치"))
        val s = b.summary(id, today)!!
        assertEquals(15_000, s.total)
        assertEquals(0, s.card)
        assertEquals(15_000, s.cash)
        assertEquals("이틀치", b.findEntry(entry.id)?.memo)
    }

    @Test
    fun `지출을 지운다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        val entry = b.addEntry(id, today, "주차비", 12_000, PayMethod.CARD)!!
        assertTrue(b.deleteEntry(entry.id))
        assertEquals(0, b.summary(id, today)!!.count)
        assertFalse(b.deleteEntry(entry.id))
    }

    // ---------------------------------------------------------------- 사진

    @Test
    fun `사진 이름을 중복 없이 붙인다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        val entry = b.addEntry(
            id, today, "숙소", 120_000, PayMethod.CARD,
            photos = listOf("a.jpg", "a.jpg", " ", "b.jpg")
        )!!
        assertEquals(listOf("a.jpg", "b.jpg"), entry.photos)
    }

    @Test
    fun `사진 목록을 고칠 수 있다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        val entry = b.addEntry(id, today, "숙소", 120_000, PayMethod.CARD, photos = listOf("a.jpg"))!!
        b.updateEntry(entry.id, today, "숙소", 120_000, PayMethod.CARD, photos = listOf("b.jpg", "c.jpg"))
        assertEquals(listOf("b.jpg", "c.jpg"), b.photosOf(entry.id))
        // 사진 목록을 넘기지 않으면 그대로 둔다
        b.updateEntry(entry.id, today, "숙소", 130_000, PayMethod.CARD)
        assertEquals(listOf("b.jpg", "c.jpg"), b.photosOf(entry.id))
    }

    // ---------------------------------------------------------------- 문서

    @Test
    fun `문서를 보관하고 지운다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        val doc = b.addDoc(id, "제주여행 일정표.pdf", "abc.pdf", 123_456, "2026-11-30")!!
        assertEquals(1, b.docsOf(id).size)
        assertEquals("제주여행 일정표.pdf", b.docsOf(id).first().name)
        assertNotNull(b.findDoc(doc.id))
        assertNotNull(b.deleteDoc(doc.id))
        assertTrue(b.docsOf(id).isEmpty())
    }

    @Test
    fun `여행을 지우면 문서도 함께 지워진다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.addDoc(id, "일정표.pdf", "abc.pdf", 1_000, "2026-11-30")
        b.deleteTrip(id)
        assertTrue(b.docs.isEmpty())
    }

    @Test
    fun `문서 없는 여행도 목록이 비어 있을 뿐 오류가 없다`() {
        val b = book()
        assertTrue(b.docsOf(b.currentTrip()!!.id).isEmpty())
    }

    // ---------------------------------------------------------------- 저장/불러오기

    @Test
    fun `장부를 저장했다 그대로 불러온다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.addEntry(id, today, "공항 주차비", 12_000, PayMethod.CARD, "이틀치", "14:10", listOf("p1.jpg"))
        b.addEntry(id, today, "고등어횟집", 45_000, PayMethod.CASH)
        b.addDoc(id, "일정표.pdf", "doc1.pdf", 2_048, "2026-11-30")
        b.addTrip("부산 나들이", today.plusDays(10), today.plusDays(11))

        val restored = TripBook.parse(b.serialize())
        assertEquals(2, restored.trips.size)
        assertEquals(2, restored.entries.size)
        assertEquals(1, restored.docs.size)
        assertEquals(b.selectedTripId, restored.selectedTripId)

        val first = restored.entries.first { it.place == "공항 주차비" }
        assertEquals(12_000, first.amount)
        assertEquals("이틀치", first.memo)
        assertEquals("14:10", first.time)
        assertEquals(listOf("p1.jpg"), first.photos)
        assertEquals(PayMethod.CASH, restored.entries.first { it.place == "고등어횟집" }.method)
        assertEquals("일정표.pdf", restored.docs.first().name)
    }

    @Test
    fun `빈 문자열이나 깨진 저장값은 빈 장부로 시작한다`() {
        assertEquals(0, TripBook.parse("").trips.size)
        assertEquals(0, TripBook.parse("v1\n알 수 없는 줄\n").trips.size)
        assertEquals(0, TripBook.parse(null).trips.size)
    }

    @Test
    fun `탭과 줄바꿈이 든 사용처도 그대로 살아난다`() {
        val b = book()
        val id = b.currentTrip()!!.id
        b.addEntry(id, today, "이름\t특이한\n가게", 1_000, PayMethod.CARD)
        val restored = TripBook.parse(b.serialize())
        assertEquals("이름\t특이한\n가게", restored.entries.first().place)
    }
}
