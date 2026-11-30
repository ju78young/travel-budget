package com.nurungji.tripexpense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CardSmsParserTest {

    private val today = LocalDate.of(2026, 11, 30) // 월요일

    private fun parse(text: String, todayDate: LocalDate = today) = CardSmsParser.parse(text, todayDate)

    // ---------------------------------------------------------------- 기본 예시

    @Test
    fun `대표적인 승인 문자에서 날짜 요일 사용처 금액을 뽑는다`() {
        val sms = """
            [Web발신]
            MY COMPANY 1234 승인
            홍*동님
            11/30 08:32
            20,000원 일시불
            뚱이한우국밥
        """.trimIndent()

        val r = parse(sms)
        assertTrue(r.ok)
        assertFalse(r.cancelled)
        assertEquals(20_000, r.amount)
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
        assertEquals("월", CardSmsParser.weekdayKo(r.date!!))
        assertEquals("뚱이한우국밥", r.place)
        assertEquals("08:32", r.time)
    }

    @Test
    fun `Web발신 줄이 없어도 같게 읽는다`() {
        val r = parse("MY COMPANY 1234 승인\n홍*동님\n11/30 08:32\n20,000원 일시불\n뚱이한우국밥")
        assertEquals(20_000, r.amount)
        assertEquals("뚱이한우국밥", r.place)
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
    }

    // ---------------------------------------------------------------- 날짜 변형

    @Test
    fun `점으로 구분한 날짜 MM_DD`() {
        val r = parse("신한카드 승인\n홍*동님\n11.30 08:32\n20,000원 일시불\n뚱이한우국밥")
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
    }

    @Test
    fun `연도가 붙은 날짜 YYYY_MM_DD`() {
        val r = parse("2026/11/30 08:32 20,000원 승인 뚱이한우국밥")
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
        assertEquals(20_000, r.amount)
    }

    @Test
    fun `한글 날짜 11월 30일`() {
        val r = parse("11월 30일 20,000원 승인 뚱이한우국밥")
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
    }

    @Test
    fun `연말 문자를 새해에 받으면 지난해로 붙인다`() {
        val r = parse("12/31 09:00 10,000원 승인 김밥천국", LocalDate.of(2027, 1, 3))
        assertEquals(LocalDate.of(2026, 12, 31), r.date)
    }

    @Test
    fun `날짜가 없으면 오늘로 등록하고 경고를 남긴다`() {
        val r = parse("20,000원 승인 뚱이한우국밥")
        assertEquals(today, r.date)
        assertTrue(r.warning.contains("날짜"))
        assertTrue(r.ok)
    }

    @Test
    fun `시각은 날짜로 오인하지 않는다`() {
        val r = parse("08:32 20,000원 승인 뚱이한우국밥\n11/30")
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
        assertEquals("08:32", r.time)
    }

    // ---------------------------------------------------------------- 금액 변형

    @Test
    fun `원과 금액 사이에 공백이 있어도 읽는다`() {
        val r = parse("11/30 12:00 8,500 원 일시불 스타벅스 서면점")
        assertEquals(8_500, r.amount)
        assertEquals("스타벅스 서면점", r.place)
    }

    @Test
    fun `쉼표 없는 금액`() {
        val r = parse("11/30 12:00 20000원 일시불 뚱이한우국밥")
        assertEquals(20_000, r.amount)
    }

    @Test
    fun `할부 결제도 금액과 사용처를 읽는다`() {
        val r = parse("11/30 15:20 150,000원 3개월 할부 이마트 서면점")
        assertEquals(150_000, r.amount)
        assertEquals("이마트 서면점", r.place)
    }

    @Test
    fun `백만원대 금액`() {
        val r = parse("11/30 09:00 1,234,567원 일시불 하이마트")
        assertEquals(1_234_567, r.amount)
    }

    @Test
    fun `누적 잔액이 함께 와도 사용 금액을 고른다`() {
        val r = parse("11/30 08:32 20,000원 승인 뚱이한우국밥\n누적 350,000원")
        assertEquals(20_000, r.amount)
    }

    @Test
    fun `승인번호 숫자를 금액으로 오인하지 않는다`() {
        val r = parse("11/30 08:32 20,000원 승인 뚱이한우국밥\n승인번호 12345678")
        assertEquals(20_000, r.amount)
    }

    @Test
    fun `금액이 없으면 ok 가 아니다`() {
        val r = parse("11/30 08:32 승인 뚱이한우국밥")
        assertFalse(r.ok)
        assertEquals(0, r.amount)
        assertTrue(r.warning.contains("금액"))
    }

    // ---------------------------------------------------------------- 사용처 변형

    @Test
    fun `카드사와 마스킹 이름 줄은 사용처로 쓰지 않는다`() {
        val r = parse("삼성카드 승인\n홍*동님\n11/30 08:32\n20,000원 일시불\n뚱이한우국밥")
        assertEquals("뚱이한우국밥", r.place)
    }

    @Test
    fun `한 줄로 붙은 문자에서도 사용처를 뽑는다`() {
        val r = parse("[삼성카드] 12/01 12:10 8,500원 일시불 스타벅스 서면점")
        assertEquals("스타벅스 서면점", r.place)
        assertEquals(LocalDate.of(2026, 12, 1), r.date)
        assertEquals("화", CardSmsParser.weekdayKo(r.date!!))
    }

    @Test
    fun `금액 뒤에 사용처가 오는 형태`() {
        val r = parse("승인 20,000원 뚱이한우국밥")
        assertEquals("뚱이한우국밥", r.place)
    }

    @Test
    fun `사용처가 금액 앞에 오는 형태`() {
        val r = parse("뚱이한우국밥 20,000원 승인 11/30 08:32")
        assertEquals("뚱이한우국밥", r.place)
        assertEquals(20_000, r.amount)
    }

    @Test
    fun `숫자가 들어간 상호 GS25`() {
        val r = parse("11/30 21:05 4,800원 일시불 GS25 서면점")
        assertEquals("GS25 서면점", r.place)
    }

    @Test
    fun `영문 상호`() {
        val r = parse("11/30 09:10 6,000원 승인 STARBUCKS 부산서면점")
        assertEquals("STARBUCKS 부산서면점", r.place)
    }

    @Test
    fun `가맹점 라벨이 붙은 형태`() {
        val r = parse("11/30 13:00 9,000원 승인\n가맹점: 뚱이한우국밥")
        assertEquals("뚱이한우국밥", r.place)
    }

    @Test
    fun `카드번호 줄은 사용처로 쓰지 않는다`() {
        val r = parse("신한카드 1234-56**-****-7890\n11/30 08:32 20,000원 승인 뚱이한우국밥")
        assertEquals("뚱이한우국밥", r.place)
    }

    // ---------------------------------------------------------------- 취소·기타

    @Test
    fun `취소 문자는 등록 불가로 표시한다`() {
        val r = parse("11/30 08:32 20,000원 승인취소 뚱이한우국밥")
        assertTrue(r.cancelled)
        assertFalse(r.ok)
    }

    @Test
    fun `주말 결제도 날짜와 요일을 읽는다`() {
        val r = parse("12/05 12:00 15,000원 승인 뚱이한우국밥")
        assertEquals(LocalDate.of(2026, 12, 5), r.date)
        assertEquals("토", CardSmsParser.weekdayKo(r.date!!))
    }

    @Test
    fun `전각 쉼표가 섞여 있어도 금액을 읽는다`() {
        val r = parse("11/30 08:32 20，000원 일시불 뚱이한우국밥")
        assertEquals(20_000, r.amount)
    }

    @Test
    fun `원문은 그대로 보존한다`() {
        val raw = "11/30 08:32 20,000원 일시불 뚱이한우국밥"
        assertEquals(raw, parse(raw).raw)
    }

    @Test
    fun `빈 문자`() {
        val r = parse("   ")
        assertFalse(r.ok)
        assertNotNull(r.date)
    }

    @Test
    fun `카드사 이름이 대괄호로 붙고 승인 줄이 맨 뒤에 오는 형태`() {
        val r = parse("[Web발신]\n[신한카드] 홍*동님\n11/30 08:32\n20,000원 일시불\n뚱이한우국밥\n승인")
        assertEquals(20_000, r.amount)
        assertEquals("뚱이한우국밥", r.place)
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
    }

    @Test
    fun `누적 금액이 마지막 줄에 있어도 사용 금액을 고른다`() {
        val r = parse("삼성카드 승인\n홍*동님\n12/01 09:15\n15,000원 일시불\n스타벅스 서면점\n누적 1,234,000원")
        assertEquals(15_000, r.amount)
        assertEquals("스타벅스 서면점", r.place)
    }

    @Test
    fun `모든 정보가 한 줄에 몰린 형태`() {
        val r = parse("우리카드 승인 홍*동 20,000원 11.30 08:32 뚱이한우국밥")
        assertEquals(20_000, r.amount)
        assertEquals("뚱이한우국밥", r.place)
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
    }

    @Test
    fun `결제 안내라는 제목 줄이 있어도 사용처를 읽는다`() {
        val r = parse("카드결제 안내\n11/30 08:32\n뚱이한우국밥\n20,000원")
        assertEquals(20_000, r.amount)
        assertEquals("뚱이한우국밥", r.place)
    }

    @Test
    fun `알림 머리말이 붙은 문자도 그대로 읽는다`() {
        // 실기기에서 받은 문자 모양: 맨 앞에 '알림' 줄이 하나 더 붙어 있다
        val sms = """알림
            [Web발신]
            MY COMPANY 1234 승인
            홍*동님
            11/30 08:32
            20,000원 일시불
            뚱이한우국밥"""

        val r = parse(sms)
        assertTrue(r.ok)
        assertFalse(r.cancelled)
        assertEquals(20_000, r.amount)
        assertEquals(LocalDate.of(2026, 11, 30), r.date)
        assertEquals("08:32", r.time)
        assertEquals("뚱이한우국밥", r.place)
        assertEquals("", r.warning)
    }

    @Test
    fun `알림 줄이 금액이나 사용처로 새지 않는다`() {
        val r = parse("알림\n11/30 08:32\n20,000원 일시불\n뚱이한우국밥")
        assertEquals(20_000, r.amount)
        assertEquals("뚱이한우국밥", r.place)
        assertFalse(r.place.contains("알림"))
    }

    @Test
    fun `체크카드 승인도 사용처를 읽는다`() {
        val r = parse("홍*동님 11/30 08:32 20,000원 체크카드 승인 뚱이한우국밥")
        assertEquals(20_000, r.amount)
        assertEquals("뚱이한우국밥", r.place)
    }
}
