package com.nurungji.tripexpense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 정산 PDF 의 배치 계산(PdfLayout) 검사.
 * 실제 PDF 를 그리는 안드로이드 코드와 달리 여기는 순수 코틀린이라 JVM 에서 그대로 돈다.
 * 쪽 나눔·표 줄 높이·사진 칸·쪽 번호까지 앱과 같은 계산을 확인한다.
 */
class PdfLayoutTest {

    private val measure = ApproxPdfMeasure()
    private val layout = PdfLayout(measure)
    private val today = LocalDate.of(2026, 12, 2)

    private fun book(tripName: String = "제주여행"): TripBook {
        val book = TripBook()
        val trip = book.addTrip(tripName, LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2))
        book.select(trip.id)
        return book
    }

    private fun TripBook.entry(
        date: LocalDate,
        place: String,
        amount: Int,
        method: PayMethod = PayMethod.CARD,
        memo: String = "",
        time: String = "",
        photos: List<String> = emptyList()
    ) {
        addEntry(currentTrip()!!.id, date, place, amount, method, memo, time, photos)
    }

    private fun content(book: TripBook, day: LocalDate? = null, photos: Boolean = false): PdfContent =
        PdfContent.of(book, book.currentTrip()!!.id, day, photos, today)!!

    private fun PdfDocument.texts(): List<String> =
        pages.flatten().filterIsInstance<PdfOp.TextOp>().map { it.text }

    private fun PdfDocument.textsOf(page: Int): List<String> =
        pages[page].filterIsInstance<PdfOp.TextOp>().map { it.text }

    // ------------------------------------------------------------ 내용 뽑기

    @Test
    fun `전체 기간은 여행의 모든 지출을 날짜 오름차순으로 담는다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 12, 1), "카페 델문도", 8_500, PayMethod.CARD, "오션뷰", "10:20")
        book.entry(LocalDate.of(2026, 11, 30), "공항 주차비", 12_000, PayMethod.CARD, "2일 주차", "14:10")
        book.entry(LocalDate.of(2026, 11, 30), "고등어횟집", 45_000, PayMethod.CASH, "", "19:15")

        val c = content(book)
        assertEquals("여행 기간 전체", c.scopeLabel)
        assertEquals(3, c.count)
        assertEquals(65_500, c.total)
        assertEquals(20_500, c.card)
        assertEquals(45_000, c.cash)
        assertEquals(listOf(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 1)), c.days.map { it.date })
        assertEquals(listOf(1, 2), c.days.map { it.dayNo })
        // 같은 날은 시각 순서
        assertEquals(listOf("공항 주차비", "고등어횟집"), c.days[0].entries.map { it.place })
    }

    @Test
    fun `하루를 고르면 그 날 지출만 담고 기간 이름을 붙인다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 11, 30), "공항 주차비", 12_000)
        book.entry(LocalDate.of(2026, 12, 1), "카페 델문도", 8_500)

        val c = content(book, LocalDate.of(2026, 12, 1))
        assertTrue(c.oneDay)
        assertEquals("12.01 (화) · 2일차", c.scopeLabel)
        assertEquals(1, c.count)
        assertEquals(8_500, c.total)
        assertEquals(1, c.days.size)
    }

    @Test
    fun `기간 밖 날짜도 기간 밖으로 표시해 담는다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 11, 20), "미리 산 렌터카 쿠폰", 15_000)

        val c = content(book)
        assertEquals(0, c.days.first().dayNo)
        val doc = layout.build(c)
        assertTrue(doc.texts().any { it.startsWith("기간 밖") })
    }

    @Test
    fun `지출이 없는 날을 고르면 내용이 비어 null 이 아니다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 11, 30), "공항 주차비", 12_000)
        val c = content(book, LocalDate.of(2026, 12, 2))
        assertEquals(0, c.count)
        val doc = layout.build(c)
        assertTrue(doc.texts().any { it.contains("기록된 지출이 없습니다") })
    }

    @Test
    fun `없는 여행이면 null`() {
        val book = book()
        assertNull(PdfContent.of(book, "없는여행", null, false, today))
    }

    // ------------------------------------------------------------ 그림 내용

    @Test
    fun `요약·표 머리·합계가 모두 그려진다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 11, 30), "공항 주차비", 12_000, PayMethod.CARD, "2일 주차", "14:10")
        book.entry(LocalDate.of(2026, 11, 30), "고등어횟집", 45_000, PayMethod.CASH)
        book.entry(LocalDate.of(2026, 12, 1), "카페 델문도", 8_500)

        val doc = layout.build(content(book))
        val texts = doc.texts()
        assertTrue(texts.contains("제주여행 정산"))
        assertTrue(texts.contains("총 지출"))
        assertTrue(texts.contains("65,500원"))
        assertTrue(texts.contains("날짜 · 시간"))
        assertTrue(texts.contains("사용처"))
        assertTrue(texts.contains("결제"))
        assertTrue(texts.contains("금액"))
        assertTrue(texts.contains("1일차 · 11.30 (월)"))
        assertTrue(texts.contains("공항 주차비"))
        assertTrue(texts.contains("2일 주차"))
        assertTrue(texts.contains("카드"))
        assertTrue(texts.contains("현금"))
        assertTrue(texts.contains("여행 전체 합계 (3건)"))
        // 날짜별 소계 — 12,000 + 45,000 = 57,000 / 8,500
        assertTrue(texts.contains("57,000원"))
        assertTrue(texts.contains("2건 · 카드 12,000 · 현금 45,000"))
        assertTrue(texts.contains("1건 · 카드 8,500"))
    }

    @Test
    fun `하루만 고르면 그날 합계 문구를 쓴다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 12, 1), "카페 델문도", 8_500)
        val doc = layout.build(content(book, LocalDate.of(2026, 12, 1)))
        val texts = doc.texts()
        assertTrue(texts.contains("그날 지출"))
        assertTrue(texts.contains("그날 합계 (1건)"))
        assertTrue(!texts.contains("여행 전체 합계 (1건)"))
    }

    @Test
    fun `시각이 없으면 날짜만, 있으면 날짜와 시각을 함께 쓴다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 11, 30), "공항 주차비", 12_000, time = "14:10")
        book.entry(LocalDate.of(2026, 11, 30), "고등어횟집", 45_000)
        val texts = layout.build(content(book)).texts()
        assertTrue(texts.contains("11.30 14:10"))
        assertTrue(texts.contains("11.30"))
    }

    // ------------------------------------------------------------ 쪽 나눔

    /** 본문(꼬리말 제외)이 여백을 넘지 않는지 확인한다. */
    private fun assertInsideMargins(doc: PdfDocument) {
        val bottomLimit = doc.height - 46f + 1.5f
        val rightLimit = doc.width - 36f + 1.5f
        doc.pages.forEachIndexed { pageNo, ops ->
            ops.filterNot { it.isFooterOp(doc.height) }.forEach { op ->
                when (op) {
                    is PdfOp.TextOp -> {
                        val width = measure.width(op.text, op.size, op.bold)
                        assertTrue("${pageNo + 1}쪽 글자 왼쪽 초과: ${op.text}", op.x >= 34.5f)
                        assertTrue("${pageNo + 1}쪽 글자 오른쪽 초과: ${op.text} (${op.x + width})", op.x + width <= rightLimit)
                        assertTrue("${pageNo + 1}쪽 글자 아래 초과: ${op.text}", op.y - op.size * 0.82f + op.size <= bottomLimit)
                        assertTrue("${pageNo + 1}쪽 글자 위 초과: ${op.text}", op.y - op.size * 0.82f >= 0f)
                    }
                    is PdfOp.RectOp -> {
                        assertTrue("${pageNo + 1}쪽 상자 오른쪽 초과", op.x + op.w <= rightLimit)
                        assertTrue("${pageNo + 1}쪽 상자 아래 초과 (${op.y + op.h})", op.y + op.h <= bottomLimit)
                    }
                    is PdfOp.ImageOp -> {
                        assertTrue("${pageNo + 1}쪽 사진 오른쪽 초과", op.x + op.w <= rightLimit)
                        assertTrue("${pageNo + 1}쪽 사진 아래 초과", op.y + op.h <= bottomLimit)
                        assertTrue("${pageNo + 1}쪽 사진 왼쪽 초과", op.x >= 34.5f)
                    }
                    is PdfOp.LineOp -> {
                        assertTrue("${pageNo + 1}쪽 선 아래 초과", maxOf(op.y1, op.y2) <= bottomLimit)
                        assertTrue("${pageNo + 1}쪽 선 오른쪽 초과", maxOf(op.x1, op.x2) <= rightLimit)
                    }
                }
            }
        }
    }

    private fun PdfOp.isFooterOp(pageHeight: Float): Boolean = when (this) {
        is PdfOp.TextOp -> y > pageHeight - 40f
        is PdfOp.LineOp -> minOf(y1, y2) > pageHeight - 46f
        else -> false
    }

    @Test
    fun `지출이 많으면 쪽을 나누고 여백을 넘지 않는다`() {
        val book = book()
        repeat(60) { i ->
            book.entry(
                LocalDate.of(2026, 11, 30).plusDays((i / 20).toLong()),
                "사용처 ${i + 1}번째 내역",
                1_000 + i * 100,
                if (i % 2 == 0) PayMethod.CARD else PayMethod.CASH,
                memo = if (i % 3 == 0) "메모가 조금 긴 ${i + 1}번 내역" else "",
                time = "%02d:%02d".format(9 + i % 10, i % 60)
            )
        }
        val doc = layout.build(content(book))
        assertTrue("쪽이 나뉘어야 한다 (${doc.pages.size})", doc.pages.size >= 3)
        assertEquals(doc.pages.size, doc.stats.pageCount)
        assertInsideMargins(doc)
        // 두 쪽 이상이면 이어지는 쪽에 표 머리를 다시 그린다
        assertTrue(doc.textsOf(1).contains("사용처 (이어서)"))
        // 모든 쪽에 쪽 번호가 있다
        doc.pages.forEachIndexed { i, _ ->
            assertTrue(doc.textsOf(i).contains("${i + 1} / ${doc.pages.size}쪽"))
        }
    }

    @Test
    fun `지출 60건이 모두 한 번씩 들어간다`() {
        val book = book()
        val names = (1..60).map { "가맹점$it" }
        names.forEachIndexed { i, name ->
            book.entry(LocalDate.of(2026, 11, 30).plusDays((i / 25).toLong()), name, 1_000 + i)
        }
        val texts = layout.build(content(book)).texts()
        names.forEach { name -> assertEquals("$name 이 한 번만 나와야 한다", 1, texts.count { it == name }) }
    }

    @Test
    fun `긴 사용처는 줄을 나눠 그리고 줄 높이를 늘린다`() {
        val short = book()
        short.entry(LocalDate.of(2026, 11, 30), "주차", 1_000)
        val shortRows = layout.build(content(short)).pages.flatten().filterIsInstance<PdfOp.LineOp>().size

        val long = book()
        long.entry(LocalDate.of(2026, 11, 30), "제주특별자치도 서귀포시 중문관광로 대형 주차장 정산소 3번 출구 앞 매표소", 1_000)
        val doc = layout.build(content(long))
        // 한 줄로 잘리지 않고 여러 줄로 나뉜다
        val placeLines = doc.texts().filter { "중문관광로" in it || "매표소" in it || "정산소" in it || "주차장" in it }
        assertTrue("긴 이름이 여러 줄로 나뉘어야 한다: $placeLines", placeLines.size >= 2)
        assertInsideMargins(doc)
        assertTrue(shortRows >= 1)
    }

    @Test
    fun `날짜 띠가 쪽 맨 아래에 홀로 남지 않는다`() {
        val book = book()
        // 쪽을 거의 채운 뒤 새 날짜가 시작되게 만든다
        repeat(24) { i ->
            book.entry(LocalDate.of(2026, 11, 30), "1일차 사용처 $i", 1_000 + i)
        }
        repeat(5) { i ->
            book.entry(LocalDate.of(2026, 12, 1), "2일차 사용처 $i", 2_000 + i)
        }
        val doc = layout.build(content(book))
        doc.pages.forEachIndexed { pageNo, ops ->
            val bands = ops.filterIsInstance<PdfOp.RectOp>().filter { it.h == 19f }
            if (bands.isNotEmpty()) {
                val lastBand = bands.last()
                val below = ops.filterIsInstance<PdfOp.TextOp>().count { it.y > lastBand.y + 19f && it.y < doc.height - 40f }
                assertTrue("${pageNo + 1}쪽 날짜 띠 아래에 내역이 있어야 한다 ($below)", below >= 1)
            }
        }
    }

    // ------------------------------------------------------------ 사진

    @Test
    fun `사진을 넣지 않으면 사진 칸이 없다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 11, 30), "공항 주차비", 12_000, photos = listOf("a.jpg", "b.jpg"))
        val doc = layout.build(content(book, photos = false))
        assertEquals(0, doc.pages.flatten().filterIsInstance<PdfOp.ImageOp>().size)
        assertEquals(0, doc.stats.photoCount)
        assertTrue(doc.texts().none { it == "첨부 사진" })
    }

    @Test
    fun `사진을 넣으면 장수만큼 칸을 만들고 칸 안에 넣는다`() {
        val book = book()
        book.entry(
            LocalDate.of(2026, 11, 30), "공항 주차비", 12_000, photos = listOf("a.jpg", "b.jpg", "c.jpg")
        )
        book.entry(LocalDate.of(2026, 12, 1), "카페 델문도", 8_500, photos = listOf("d.jpg"))
        val doc = layout.build(content(book, photos = true))
        val images = doc.pages.flatten().filterIsInstance<PdfOp.ImageOp>()
        assertEquals(4, images.size)
        assertEquals(4, doc.stats.photoCount)
        assertEquals(listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg"), images.map { it.name })
        assertTrue(doc.texts().contains("첨부 사진"))
        assertTrue(doc.texts().any { it.contains("4장") })
        // 칸 크기는 3열 기준으로 같고, 쪽 안에 들어간다
        val first = images.first()
        assertTrue(first.w in 160f..175f)
        assertTrue(first.h in 95f..102f)
        assertInsideMargins(doc)
    }

    @Test
    fun `사진이 많으면 쪽을 넘겨 이어 그린다`() {
        val book = book()
        repeat(4) { day ->
            book.entry(
                LocalDate.of(2026, 11, 30).plusDays(day.toLong()),
                "사진 많은 내역 $day",
                10_000,
                photos = (1..6).map { "p$day-$it.jpg" }
            )
        }
        val doc = layout.build(content(book, photos = true))
        assertEquals(24, doc.pages.flatten().filterIsInstance<PdfOp.ImageOp>().size)
        assertTrue("쪽이 나뉘어야 한다", doc.pages.size >= 2)
        assertInsideMargins(doc)
    }

    @Test
    fun `사진 장수 표시는 날짜 띠에도 나온다`() {
        val book = book()
        book.entry(LocalDate.of(2026, 11, 30), "공항 주차비", 12_000, photos = listOf("a.jpg", "b.jpg"))
        val texts = layout.build(content(book, photos = true)).texts()
        assertTrue(texts.contains("사진 2장"))
    }

    // ------------------------------------------------------------ 글자·이름

    @Test
    fun `금액은 세 자리마다 쉼표를 찍는다`() {
        assertEquals("0원", PdfText.money(0))
        assertEquals("12,000원", PdfText.money(12_000))
        assertEquals("1,234,567원", PdfText.money(1_234_567))
        assertEquals("-1,500원", PdfText.money(-1_500))
        assertEquals("999원", PdfText.money(999))
    }

    @Test
    fun `기간 문구는 박 수와 일 수를 함께 쓴다`() {
        assertEquals(
            "2026.11.30 (월) ~ 12.02 (수) · 2박 3일",
            PdfText.period(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2))
        )
        assertEquals(
            "2026.12.05 (토) ~ 12.05 (토) · 당일치기",
            PdfText.period(LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 5))
        )
    }

    @Test
    fun `파일 이름은 여행 이름과 기간을 담고 위험한 글자를 지운다`() {
        val name = PdfText.fileName("제주/가족 여행: 3박4일", null, today)
        assertTrue(name.startsWith("여행비정산_제주가족여행3박4일"))
        assertTrue(name.endsWith("_전체_20261202.pdf"))
        assertTrue(name.none { it in "/\\:*?\"<>| \t" })

        val day = PdfText.fileName("제주여행", LocalDate.of(2026, 12, 1), today)
        assertEquals("여행비정산_제주여행_1201_20261202.pdf", day)

        val long = PdfText.fileName("가".repeat(60), null, today)
        assertTrue(long.length < 60)
    }

    @Test
    fun `사진은 긴 변 480px 로 줄인다`() {
        assertEquals(480 to 360, ImagePlan.fit(4000, 3000))
        assertEquals(360 to 480, ImagePlan.fit(3000, 4000))
        assertEquals(320 to 240, ImagePlan.fit(320, 240))
        assertEquals(480 to 480, ImagePlan.fit(2000, 2000))
        assertEquals(1 to 1, ImagePlan.fit(0, 0))
    }

    @Test
    fun `세로로 선 사진은 줄인 뒤 가로세로를 바꾼다`() {
        assertEquals(480 to 360, ImagePlan.fitOriented(4000, 3000, rotated = false))
        assertEquals(360 to 480, ImagePlan.fitOriented(4000, 3000, rotated = true))
        // 돌아 있어도 긴 변은 그대로 480
        val (w, h) = ImagePlan.fitOriented(3000, 4000, rotated = true)
        assertEquals(480, maxOf(w, h))
    }

    @Test
    fun `압축 결과가 크면 화질을 한 단계 낮춘다`() {
        assertEquals(ImagePlan.QUALITY, ImagePlan.qualityFor(80_000))
        assertEquals(ImagePlan.LIGHT_QUALITY, ImagePlan.qualityFor(ImagePlan.MAX_BYTES + 1))
    }

    @Test
    fun `긴 여행 이름은 자르고 말줄임표를 붙인다`() {
        val book = book("아주아주아주아주아주아주 긴 여행 이름 테스트입니다")
        book.entry(LocalDate.of(2026, 11, 30), "공항 주차비", 12_000)
        val doc = layout.build(content(book))
        val title = doc.texts().first { it.startsWith("아주") }
        assertTrue("제목이 잘려야 한다: $title", title.endsWith("…"))
        assertInsideMargins(doc)
        assertNotNull(doc.texts().firstOrNull())
    }
}
