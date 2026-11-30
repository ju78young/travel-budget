package com.nurungji.tripexpense

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.LinkedHashMap

/**
 * 미리보기 화면(preview_*.png)을 만들 때 쓰는 상태 JSON 을 앱과 똑같은 코드로 뽑아 둔다.
 * 그래서 미리보기의 숫자와 실제 앱의 계산이 어긋날 수 없다.
 *
 * 사진은 앱 자산(assets/www/img)에 들어가는 예시 이미지를 가리킨다 — 실제 영수증이 아니다.
 */
class PreviewFixtureTest {

    private val today = LocalDate.of(2026, 11, 30) // 월요일

    private val media = MediaUrls(
        photo = { name -> "img/$name" },
        thumb = { name -> "img/$name" }
    )

    private fun photo(name: String) = mapOf("name" to name, "url" to "img/$name", "thumb" to "img/$name")

    private fun mainBook(): TripBook {
        val book = TripBook()
        val jeju = book.addTrip("제주여행", LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2))
        book.addEntry(
            jeju.id, today, "공항 주차비", 12_000, PayMethod.CARD, "2일 주차", "14:10",
            listOf("sample_receipt.jpg")
        )
        book.addEntry(jeju.id, today, "고등어횟집", 45_000, PayMethod.CASH, "", "19:15")
        book.addEntry(
            jeju.id, LocalDate.of(2026, 12, 1), "카페 델문도", 8_500, PayMethod.CARD, "오션뷰", "10:20",
            listOf("sample_trip.jpg", "sample_receipt.jpg")
        )
        book.addDoc(jeju.id, "제주여행 일정표.pdf", "itinerary.pdf", 245_000, "2026-11-30")
        book.addTrip("부산 나들이", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 21))
        book.select(jeju.id)
        return book
    }

    @Test
    fun `미리보기 상태 파일을 만든다`() {
        val book = mainBook()
        val json = StateJson.state(book, today, media)
        val jeju = book.currentTrip()!!

        // 기준 확인: 12,000 + 45,000 + 8,500 = 65,500
        val s = book.summary(jeju.id, today)!!
        assertEquals(65_500, s.total)
        assertEquals(20_500, s.card)
        assertEquals(45_000, s.cash)

        val dir = System.getProperty("tripexpense.projectDir")?.let { File(it) }
        if (dir != null) {
            File(dir, "preview_state.json").writeText(json, Charsets.UTF_8)
        }
    }

    @Test
    fun `여러 상황의 미리보기 상태를 만든다`() {
        val states = LinkedHashMap<String, String>()

        // 1) 기준 화면
        val main = mainBook()
        states["main"] = StateJson.state(main, today, media)

        // 2) 지출이 하나도 없는 여행
        val empty = TripBook()
        empty.addTrip("제주여행", LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2))
        states["empty"] = StateJson.state(empty, today, media)

        // 3) 많은 금액(자리수 확인)
        val big = TripBook()
        val bigTrip = big.addTrip("제주여행", LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2))
        big.addEntry(bigTrip.id, today, "숙소 결제", 1_234_500, PayMethod.CARD, "3박", "15:00")
        big.addEntry(bigTrip.id, today, "렌터카", 320_000, PayMethod.CASH, "", "17:00")
        states["big"] = StateJson.state(big, today, media)

        // 4) 여행 전
        val upcoming = TripBook()
        val up = upcoming.addTrip("제주여행", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22))
        upcoming.addEntry(up.id, LocalDate.of(2026, 12, 20), "항공권", 89_000, PayMethod.CARD)
        states["upcoming"] = StateJson.state(upcoming, today, media)

        // 5) 긴 이름·사진 여러 장
        val long = TripBook()
        val longTrip = long.addTrip("제주 가족여행 3박4일", LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 3))
        long.addEntry(
            longTrip.id, today, "부산광역시 해운대구 대형마트 문화센터 식당", 12_300, PayMethod.CARD, "", "12:01",
            listOf("sample_receipt.jpg", "sample_trip.jpg", "sample_receipt.jpg")
        )
        long.addEntry(longTrip.id, today, "GS25 제주공항점", 4_800, PayMethod.CASH, "생수", "22:10")
        states["long"] = StateJson.state(long, today, media)

        // 6) 기간 밖 날짜
        val outside = TripBook()
        val ot = outside.addTrip("제주여행", LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2))
        outside.addEntry(ot.id, LocalDate.of(2026, 11, 20), "미리 산 렌터카 쿠폰", 15_000, PayMethod.CARD)
        outside.addEntry(ot.id, today, "공항 주차비", 12_000, PayMethod.CARD)
        states["outside"] = StateJson.state(outside, today, media)

        val sb = StringBuilder("{")
        states.entries.forEachIndexed { i, (k, v) ->
            if (i > 0) sb.append(',')
            sb.append(StateJson.quote(k)).append(':').append(v)
        }
        sb.append('}')

        val dir = System.getProperty("tripexpense.projectDir")?.let { File(it) }
        if (dir != null) {
            File(dir, "preview_states.json").writeText(sb.toString(), Charsets.UTF_8)
        }
    }

    @Test
    fun `문자 파싱 결과 고정본을 만든다`() {
        val sms = "[Web발신]\n신한카드 1234 승인\n김*수님\n11/30 14:10\n12,000원 일시불\n제주공항 주차장"
        val parsed = CardSmsParser.parse(sms, today)
        val dir = System.getProperty("tripexpense.projectDir")?.let { File(it) } ?: return
        File(dir, "preview_parsed.json").writeText(StateJson.parseResult(parsed, today), Charsets.UTF_8)
    }
}
