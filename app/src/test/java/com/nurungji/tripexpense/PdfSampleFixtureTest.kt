package com.nurungji.tripexpense

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * PDF 견본을 만들 때 쓰는 배치 JSON 을 앱과 같은 코드(PdfLayout)로 뽑아 둔다.
 *
 * tools/pdf_preview.py 가 이 JSON 을 A4 종이에 그대로 옮겨 그려
 * shots/pdf_page_*.png 와 sample 폴더의 PDF 를 만든다. 그래서 견본의 쪽 나눔·표 줄·사진 칸은
 * 실제 앱이 만드는 PDF 와 같은 계산에서 나온다(글꼴만 견본용 Noto Sans CJK).
 *
 * 사진은 앱 자산의 가짜 예시 이미지다 — 실제 영수증이 아니다.
 */
class PdfSampleFixtureTest {

    private val today = LocalDate.of(2026, 12, 2)

    private fun TripBook.add(
        tripId: String,
        date: LocalDate,
        place: String,
        amount: Int,
        method: PayMethod,
        memo: String = "",
        time: String = "",
        photos: List<String> = emptyList()
    ) = addEntry(tripId, date, place, amount, method, memo, time, photos)

    private fun trip(): TripBook {
        val book = TripBook()
        val trip = book.addTrip("제주여행", LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2))
        val id = trip.id
        val d0 = LocalDate.of(2026, 11, 30)
        val d1 = LocalDate.of(2026, 12, 1)
        val d2 = LocalDate.of(2026, 12, 2)

        book.add(id, d0, "공항 주차비 (P3)", 24_000, PayMethod.CARD, "2박 3일", "06:20", listOf("sample_receipt.jpg"))
        book.add(id, d0, "아침 김밥", 8_500, PayMethod.CASH, "", "07:40")
        book.add(id, d0, "렌터카 인수 · 주유", 65_000, PayMethod.CARD, "주유 full", "11:30", listOf("sample_trip.jpg"))
        book.add(id, d0, "점심 고기국수", 24_000, PayMethod.CASH, "2인", "12:40")
        book.add(id, d0, "카페 아이스커피", 9_800, PayMethod.CARD, "", "15:10")
        book.add(id, d0, "숙소 1박", 180_000, PayMethod.CARD, "서귀포 호텔", "16:00")
        book.add(id, d0, "저녁 횟집", 96_000, PayMethod.CARD, "2인 모둠", "19:20", listOf("sample_receipt.jpg"))
        book.add(id, d1, "편의점 생수·간식", 6_300, PayMethod.CASH, "", "08:10")
        book.add(id, d1, "주차비", 3_000, PayMethod.CASH, "", "10:05")
        book.add(id, d1, "오름 입장료", 4_000, PayMethod.CASH, "2인", "10:40")
        book.add(id, d1, "점심 흑돼지", 58_000, PayMethod.CARD, "2인", "12:30", listOf("sample_trip.jpg"))
        book.add(id, d1, "카페 델문도", 13_500, PayMethod.CARD, "오션뷰", "15:00")
        book.add(id, d1, "주유", 42_000, PayMethod.CARD, "", "17:50", listOf("sample_receipt.jpg"))
        book.add(id, d1, "숙소 1박", 180_000, PayMethod.CARD, "서귀포 호텔", "18:00")
        book.add(id, d1, "야식 치킨", 23_000, PayMethod.CASH, "", "22:10")
        book.add(id, d2, "아침 빵·커피", 11_800, PayMethod.CARD, "", "08:20")
        book.add(id, d2, "기념품 감귤초콜릿", 18_000, PayMethod.CARD, "가족 선물", "10:30", listOf("sample_trip.jpg", "sample_receipt.jpg"))
        book.add(id, d2, "공항 렌터카 반납 주유", 15_000, PayMethod.CARD, "", "11:10")
        book.add(id, d2, "공항 식당", 21_000, PayMethod.CARD, "2인", "12:10")
        book.select(id)
        return book
    }

    private fun encode(doc: PdfDocument): String {
        val sb = StringBuilder()
        sb.append('{')
        sb.append("\"width\":").append(doc.width).append(',')
        sb.append("\"height\":").append(doc.height).append(',')
        sb.append("\"pages\":[")
        doc.pages.forEachIndexed { pageIndex, ops ->
            if (pageIndex > 0) sb.append(',')
            sb.append('[')
            ops.forEachIndexed { i, op ->
                if (i > 0) sb.append(',')
                when (op) {
                    is PdfOp.TextOp -> sb.append('{')
                        .append("\"t\":\"text\",\"x\":").append(op.x)
                        .append(",\"y\":").append(op.y)
                        .append(",\"text\":").append(StateJson.quote(op.text))
                        .append(",\"size\":").append(op.size)
                        .append(",\"bold\":").append(op.bold)
                        .append(",\"color\":").append(StateJson.quote(hex(op.color)))
                        .append('}')
                    is PdfOp.LineOp -> sb.append('{')
                        .append("\"t\":\"line\",\"x1\":").append(op.x1)
                        .append(",\"y1\":").append(op.y1)
                        .append(",\"x2\":").append(op.x2)
                        .append(",\"y2\":").append(op.y2)
                        .append(",\"w\":").append(op.width)
                        .append(",\"color\":").append(StateJson.quote(hex(op.color)))
                        .append('}')
                    is PdfOp.RectOp -> sb.append('{')
                        .append("\"t\":\"rect\",\"x\":").append(op.x)
                        .append(",\"y\":").append(op.y)
                        .append(",\"w\":").append(op.w)
                        .append(",\"h\":").append(op.h)
                        .append(",\"fill\":").append(StateJson.quote(hex(op.fill)))
                        .append(",\"stroke\":").append(op.stroke?.let { StateJson.quote(hex(it)) } ?: "null")
                        .append(",\"radius\":").append(op.radius)
                        .append('}')
                    is PdfOp.ImageOp -> sb.append('{')
                        .append("\"t\":\"image\",\"name\":").append(StateJson.quote(op.name))
                        .append(",\"x\":").append(op.x)
                        .append(",\"y\":").append(op.y)
                        .append(",\"w\":").append(op.w)
                        .append(",\"h\":").append(op.h)
                        .append('}')
                }
            }
            sb.append(']')
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun hex(color: Int): String = "#%06X".format(color and 0xFFFFFF)

    @Test
    fun `PDF 견본 배치를 만든다`() {
        val book = trip()
        val id = book.currentTrip()!!.id
        val dir = System.getProperty("tripexpense.projectDir")?.let { File(it) } ?: return

        val full = PdfContent.of(book, id, null, true, today)!!
        assertEquals(19, full.count)
        val day = PdfContent.of(book, id, LocalDate.of(2026, 12, 1), false, today)!!
        assertEquals(8, day.count)

        val layout = PdfLayout()
        File(dir, "pdf_sample_full.json").writeText(encode(layout.build(full)), Charsets.UTF_8)
        File(dir, "pdf_sample_day.json").writeText(encode(layout.build(day)), Charsets.UTF_8)

        // 견본 숫자 고정 — 표 합계가 실제 계산과 같은지
        val total = 24_000 + 8_500 + 65_000 + 24_000 + 9_800 + 180_000 + 96_000 +
            6_300 + 3_000 + 4_000 + 58_000 + 13_500 + 42_000 + 180_000 + 23_000 +
            11_800 + 18_000 + 15_000 + 21_000
        assertEquals(total, full.total)
        assertEquals(7, full.photoCount)
    }
}
