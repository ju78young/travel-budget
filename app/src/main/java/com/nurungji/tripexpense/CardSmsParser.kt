package com.nurungji.tripexpense

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 카드 승인 문자에서 뽑아낸 결과. ok=false 면 금액을 못 찾았거나 취소 문자다. */
data class ParsedSms(
    val ok: Boolean,
    val cancelled: Boolean,
    val amount: Int,
    val date: LocalDate?,
    val place: String,
    val time: String,
    val warning: String,
    val raw: String
)

/**
 * 한국 카드사 승인 문자 파서.
 *
 * 지원하는 형태(실제 문자 변형):
 *  - `[Web발신] 우리카드 1234 승인 홍*동님 11/30 08:32 20,000원 일시불 뚱이한우국밥`
 *  - 날짜: `MM/DD`, `MM.DD`, `YYYY/MM/DD`, `YYYY.MM.DD`, `11월 30일`
 *  - 금액: `20,000원`, `20,000 원`, `20000원`, `150,000원 3개월 할부`
 *  - 사용처: 날짜·금액·카드사·마스킹 이름을 걷어낸 뒤 남는 가맹점 줄
 *  - 취소/승인취소 문자는 cancelled=true 로 표시하고 등록을 막는다.
 */
object CardSmsParser {

    private val AMOUNT_WON = Regex("""(?<![\d,])(\d{1,3}(?:,\d{3})+|\d{4,9})\s*원""")
    private val AMOUNT_NEAR = Regex("""(?<![\d,])(\d{1,3}(?:,\d{3})+|\d{4,9})(?=\s*(?:일시불|할부|승인|결제))""")
    private val AMOUNT_COMMA = Regex("""(?<![\d,])(\d{1,3}(?:,\d{3})+)(?![\d,])""")
    private val YMD = Regex("""(?<!\d)(20\d{2})\s*[.\-/년]\s*(\d{1,2})\s*[.\-/월]\s*(\d{1,2})\s*일?""")
    private val MD = Regex("""(?<![\d:.,/\-])(\d{1,2})\s*[/.]\s*(\d{1,2})(?![\d:])""")
    private val KMD = Regex("""(?<!\d)(\d{1,2})\s*월\s*(\d{1,2})\s*일""")
    private val TIME = Regex("""(?<!\d)(\d{1,2})\s*:\s*(\d{2})(?!\d)""")

    private val BRACKET = Regex("""\[[^\]\n]{0,28}\]""")
    private val CARD_NO = Regex("""\d[\d*]{1,5}(?:-[\d*]{1,6}){2,4}""")
    private val STARS = Regex("""\*{2,}""")
    private val MONTHS_INSTALLMENT = Regex("""\d+\s*개월""")
    private val LONG_DIGITS = Regex("""(?<!\d)\d{4,}(?!\d)""")
    private val MASKED_NAME = Regex("""[가-힣A-Za-z]{0,4}\*{1,4}[가-힣A-Za-z]{0,4}님?""")
    private val MERCHANT_PREFIX = Regex("""^(?:가맹점|사용처|이용처|상호|가맹점명)\s*[:：]?\s*""")
    private val HANGUL = Regex("""[가-힣]""")
    private val LATIN_WORD = Regex("""[A-Za-z]{2,}""")

    private val BAD_AMOUNT_BEFORE = listOf(
        "잔액", "누적", "잔여", "한도", "포인트", "적립", "합계", "총액", "이용가능", "가능금액"
    )

    private val KEYWORDS = listOf(
        "Web발신", "web발신", "WEB발신", "웹발신", "승인취소", "부분취소", "매입취소",
        "승인번호", "승인", "취소", "거절", "일시불", "할부", "무이자", "유이자",
        "국내", "해외", "정상", "결제", "이용", "완료", "사용내역", "내역", "금액",
        "잔액", "누적", "포인트", "한도", "알림", "안내", "입니다", "님",
        "체크카드", "신용카드", "법인카드", "개인카드", "직불카드", "체크", "카드"
    )

    private val ISSUERS = listOf(
        "신한카드", "삼성카드", "현대카드", "국민카드", "KB국민카드", "롯데카드", "하나카드",
        "우리카드", "농협카드", "NH카드", "비씨카드", "BC카드", "IBK카드", "기업카드",
        "카카오뱅크", "카카오카드", "토스뱅크", "토스카드", "케이뱅크", "씨티카드",
        "우체국카드", "새마을금고", "수협카드", "광주카드", "전북카드", "제주카드"
    )

    private val WEEKDAYS = arrayOf("월", "화", "수", "목", "금", "토", "일")

    fun weekdayKo(date: LocalDate): String = WEEKDAYS[date.dayOfWeek.value - 1]

    fun parse(raw: String, today: LocalDate): ParsedSms {
        val text = normalize(raw)
        val cancelled = text.contains("취소")

        val amountHit = findAmount(text)
        val dateHit = findDate(text, today)
        val timeHit = TIME.find(text)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val mi = m.groupValues[2].toIntOrNull() ?: 0
            if (h in 0..23 && mi in 0..59) "%02d:%02d".format(h, mi) else null
        }

        var warning = ""
        val date: LocalDate = when {
            dateHit != null -> dateHit
            else -> {
                warning = "날짜를 읽지 못해 오늘 날짜로 등록합니다"
                today
            }
        }

        val place = findPlace(text, amountHit, timeHit)
        if (place.isEmpty()) {
            warning = listOf(warning, "사용처를 읽지 못했습니다 — 직접 입력해 주세요")
                .filter { it.isNotEmpty() }.joinToString(" / ")
        }

        val amount = amountHit?.value ?: 0
        val ok = amount > 0 && !cancelled
        if (amount <= 0) {
            warning = listOf(warning, "금액을 찾지 못했습니다").filter { it.isNotEmpty() }.joinToString(" / ")
        }

        return ParsedSms(
            ok = ok,
            cancelled = cancelled,
            amount = amount,
            date = date,
            place = place,
            time = timeHit ?: "",
            warning = warning,
            raw = raw
        )
    }

    // ---------------------------------------------------------------- 금액

    private data class AmountHit(val value: Int, val text: String, val start: Int, val score: Int)

    private fun findAmount(text: String): AmountHit? {
        val hits = mutableListOf<AmountHit>()

        for (m in AMOUNT_WON.findAll(text)) {
            val cleaned = m.groupValues[0].replace(" ", "")
            val value = cleaned.removeSuffix("원").replace(",", "").toIntOrNull() ?: continue
            if (value <= 0) continue
            var score = 0
            if (m.groupValues[1].contains(",")) score += 2
            val after = text.substring(m.range.last + 1, minOf(text.length, m.range.last + 14))
            if (after.contains("일시불") || after.contains("할부")) score += 3
            val before = text.substring(maxOf(0, m.range.first - 8), m.range.first)
            if (BAD_AMOUNT_BEFORE.any { before.contains(it) }) score -= 12
            hits.add(AmountHit(value, m.groupValues[0], m.range.first, score))
        }

        if (hits.isEmpty()) {
            for (m in AMOUNT_NEAR.findAll(text)) {
                val cleaned = m.groupValues[0].replace(",", "")
                val value = cleaned.toIntOrNull() ?: continue
                if (value <= 0) continue
                val before = text.substring(maxOf(0, m.range.first - 8), m.range.first)
                val bad = BAD_AMOUNT_BEFORE.any { before.contains(it) }
                hits.add(AmountHit(value, m.groupValues[0], m.range.first, if (bad) -12 else 1))
            }
        }

        if (hits.isEmpty()) {
            for (m in AMOUNT_COMMA.findAll(text)) {
                val value = m.groupValues[1].replace(",", "").toIntOrNull() ?: continue
                val before = text.substring(maxOf(0, m.range.first - 8), m.range.first)
                val bad = BAD_AMOUNT_BEFORE.any { before.contains(it) }
                hits.add(AmountHit(value, m.groupValues[0], m.range.first, if (bad) -12 else 0))
            }
        }

        if (hits.isEmpty()) return null
        return hits.sortedWith(compareByDescending<AmountHit> { it.score }.thenBy { it.start }).first()
            .takeIf { it.score > -10 }
    }

    // ---------------------------------------------------------------- 날짜

    private fun findDate(text: String, today: LocalDate): LocalDate? {
        YMD.find(text)?.let { m ->
            val y = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val d = m.groupValues[3].toInt()
            return safeDate(y, mo, d)
        }
        KMD.find(text)?.let { m ->
            val mo = m.groupValues[1].toInt()
            val d = m.groupValues[2].toInt()
            return resolveYear(mo, d, today)
        }
        MD.find(text)?.let { m ->
            var mo = m.groupValues[1].toInt()
            var d = m.groupValues[2].toInt()
            // 12를 넘는 앞자리는 일/월이 뒤집힌 표기로 본다 (예: 30/11)
            if (mo > 12 && d in 1..12) { val t = mo; mo = d; d = t }
            return resolveYear(mo, d, today)
        }
        return null
    }

    /** 연도가 없는 문자는 '오늘과 가장 가까운 연도'로 붙인다. */
    fun resolveYear(month: Int, day: Int, today: LocalDate = LocalDate.now()): LocalDate? {
        if (month !in 1..12 || day !in 1..31) return null
        val thisYear = safeDate(today.year, month, day) ?: return null
        val candidate = when {
            ChronoUnit.DAYS.between(today, thisYear) > 180 -> thisYear.minusYears(1)
            ChronoUnit.DAYS.between(thisYear, today) > 300 -> thisYear.plusYears(1)
            else -> thisYear
        }
        return if (candidate in today.minusDays(400)..today.plusDays(400)) candidate else thisYear
    }

    private fun safeDate(y: Int, m: Int, d: Int): LocalDate? =
        try { LocalDate.of(y, m, d) } catch (t: Throwable) { null }

    // ---------------------------------------------------------------- 사용처

    private fun findPlace(
        text: String,
        amount: AmountHit?,
        time: String?
    ): String {
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val dateTexts = mutableListOf<String>()
        YMD.find(text)?.let { dateTexts.add(it.groupValues[0].trim()) }
        KMD.find(text)?.let { dateTexts.add(it.groupValues[0].trim()) }
        MD.find(text)?.let { if (dateTexts.isEmpty()) dateTexts.add(it.groupValues[0].trim()) }

        var best = ""
        var bestScore = Int.MIN_VALUE

        for (line in lines) {
            val hadMerchantLabel = MERCHANT_PREFIX.containsMatchIn(line)
            var s = line
            s = MERCHANT_PREFIX.replace(s, "")
            s = BRACKET.replace(s, " ")
            s = CARD_NO.replace(s, " ")
            if (amount != null) s = s.replace(amount.text, " ")
            if (time != null) s = s.replace(time, " ")
            for (dt in dateTexts) s = s.replace(dt, " ")
            s = MASKED_NAME.replace(s, " ")
            s = STARS.replace(s, " ")
            s = MONTHS_INSTALLMENT.replace(s, " ")
            // 카드사 이름을 먼저 지워야 '우리카드'가 '우리'로 남지 않는다
            for (i in ISSUERS) s = s.replace(i, " ")
            for (k in KEYWORDS) s = s.replace(k, " ")
            s = LONG_DIGITS.replace(s, " ")
            s = s.replace(Regex("""[,，]"""), " ")
            s = s.replace(Regex("""\s+"""), " ")
            s = s.trim(' ', ':', '·', '-', '|', '.', '/', '[', ']', '(', ')', '*', '_', '>', '<')

            var score = scorePlace(s)
            if (score < 0) continue
            if (hadMerchantLabel) score += 6
            // 사용처는 보통 날짜/금액 다음 줄에 온다 — 여러 후보면 뒤쪽 줄을 살짝 우대
            if (score > bestScore || (score == bestScore && s.length > best.length)) {
                best = s
                bestScore = score
            }
        }
        return best
    }

    private val ISSUER_SHORT = listOf(
        "신한", "삼성", "현대", "국민", "롯데", "하나", "우리", "농협", "비씨", "BC", "NH", "KB", "IBK"
    )

    private fun scorePlace(s: String): Int {
        if (s.length < 2 || s.length > 32) return -1
        if (ISSUER_SHORT.any { it.equals(s, ignoreCase = true) }) return -1
        if (s.contains('*')) return -1
        if (s.count { it.isLetter() } < 2) return -1
        if (s.all { it.isDigit() || it.isWhitespace() }) return -1
        var score = 0
        if (HANGUL.containsMatchIn(s)) score += 4
        if (LATIN_WORD.containsMatchIn(s)) score += 2
        if (s.none { it.isDigit() }) score += 2 else score -= 1
        if (s.length in 3..20) score += 1
        // 대문자 약어만 남은 카드사/부가정보 줄은 걸러낸다
        if (s.none { it.isDigit() } && s.uppercase() == s && s.length <= 12) score -= 4
        return score
    }

    private fun normalize(raw: String): String = raw
        .replace('\u00A0', ' ')
        .replace('　', ' ')
        .replace("，", ",")
        .replace("．", ".")
        .replace("：", ":")
        .replace("\r\n", "\n")
        .replace('\r', '\n')
}
