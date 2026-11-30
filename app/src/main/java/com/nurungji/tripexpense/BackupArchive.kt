package com.nurungji.tripexpense

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 여행비 정산기 통합 백업.
 *
 * 하나의 `.zip` 안에
 *   - `data.json`   : 모든 내역(사람이 읽을 수 있는 JSON)
 *   - `summary.csv` : 엑셀에서 바로 열리는 요약 표
 *   - `photos/…`    : 영수증·여행 사진 원본
 *   - `docs/…`      : 보관한 일정표·예약증 PDF
 *   - `README.txt`  : 백업 설명
 * 을 담는다. 안드로이드 클래스에 기대지 않아 JVM 테스트에서 왕복을 그대로 검증한다.
 */
object BackupArchive {

    const val DATA_JSON = "data.json"
    const val SUMMARY_CSV = "summary.csv"
    const val README_TXT = "README.txt"
    const val APP_ID = "trip-expense-calc"
    const val FORMAT = 1

    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")
    private val ISO_MIN = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")

    data class Result(
        val file: File,
        val entries: Int,
        val photos: Int,
        val docs: Int
    ) {
        val bytes: Long get() = file.length()
        val name: String get() = file.name
    }

    data class Manifest(
        val tripCount: Int,
        val entryCount: Int,
        val photoCount: Int,
        val docCount: Int,
        val exportedAt: String
    )

    data class RestoreResult(
        val trips: Int,
        val entries: Int,
        val photos: Int,
        val docs: Int
    )

    // ---------------------------------------------------------------- 만들기

    fun create(
        out: File,
        book: TripBook,
        today: LocalDate,
        tripId: String?,
        photosDir: File,
        docsDir: File,
        now: LocalDateTime = LocalDateTime.now()
    ): Result {
        val trips = if (tripId == null) book.trips.toList() else listOfNotNull(book.trip(tripId))
        val photoNames = linkedSetOf<String>()
        val docFiles = linkedMapOf<String, TripDoc>()

        var entryCount = 0
        val tripJson = trips.map { trip ->
            val entries = book.entriesOf(trip.id).sortedWith(compareBy({ it.date }, { it.time }))
            entryCount += entries.size
            val entryJson = entries.map { e ->
                val photos = e.photos.filter { name ->
                    val ok = File(photosDir, name).exists()
                    if (ok) photoNames.add(name)
                    ok
                }
                linkedMapOf<String, Any?>(
                    "id" to e.id,
                    "date" to e.date.toString(),
                    "place" to e.place,
                    "amount" to e.amount,
                    "method" to e.method.key,
                    "memo" to e.memo,
                    "time" to e.time,
                    "photos" to photos
                )
            }
            val docs = book.docsOf(trip.id).filter { d ->
                val ok = File(docsDir, d.fileName).exists()
                if (ok) docFiles[d.fileName] = d
                ok
            }
            val docJson = docs.map { d ->
                linkedMapOf<String, Any?>(
                    "id" to d.id,
                    "name" to d.name,
                    "file" to d.fileName,
                    "size" to d.size,
                    "added" to d.added
                )
            }
            linkedMapOf<String, Any?>(
                "id" to trip.id,
                "name" to trip.name,
                "start" to trip.start.toString(),
                "end" to trip.end.toString(),
                "entries" to entryJson,
                "docs" to docJson
            )
        }

        val total = trips.sumOf { t -> book.entriesOf(t.id).sumOf { it.amount } }
        val card = trips.sumOf { t -> book.entriesOf(t.id).filter { it.method == PayMethod.CARD }.sumOf { it.amount } }
        val cash = total - card

        val data = linkedMapOf<String, Any?>(
            "app" to APP_ID,
            "format" to FORMAT,
            "exportedAt" to now.format(ISO_MIN),
            "trips" to tripJson,
            "totals" to linkedMapOf<String, Any?>(
                "total" to total,
                "card" to card,
                "cash" to cash,
                "count" to entryCount
            )
        )

        out.parentFile?.mkdirs()
        var photoCount = 0
        var docCount = 0
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            putText(zip, DATA_JSON, MiniJson.write(data))
            putText(zip, SUMMARY_CSV, csv(book, trips))
            putText(zip, README_TXT, readme(now, trips.size, entryCount, photoNames.size, docFiles.size))

            for (name in photoNames) {
                val file = File(photosDir, name)
                if (!file.exists()) continue
                zip.putNextEntry(ZipEntry("photos/$name"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                photoCount++
            }
            for ((fileName, _) in docFiles) {
                val file = File(docsDir, fileName)
                if (!file.exists()) continue
                zip.putNextEntry(ZipEntry("docs/$fileName"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                docCount++
            }
        }

        return Result(file = out, entries = entryCount, photos = photoCount, docs = docCount)
    }

    fun defaultFileName(now: LocalDateTime = LocalDateTime.now()): String =
        "trip-backup-" + now.format(STAMP) + ".zip"

    private fun putText(zip: ZipOutputStream, name: String, text: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun csv(book: TripBook, trips: List<Trip>): String {
        val sb = StringBuilder()
        sb.append('\uFEFF') // 엑셀에서 한글이 깨지지 않게
        sb.append("날짜,요일,여행,사용처,결제수단,금액,메모,사진수\n")
        var total = 0
        var card = 0
        var cash = 0
        var count = 0
        for (trip in trips) {
            val entries = book.entriesOf(trip.id).sortedWith(compareBy({ it.date }, { it.time }))
            for (e in entries) {
                total += e.amount
                if (e.method == PayMethod.CASH) cash += e.amount else card += e.amount
                count++
                sb.append(csvCell(e.date.toString())).append(',')
                    .append(csvCell(CardSmsParser.weekdayKo(e.date))).append(',')
                    .append(csvCell(trip.name)).append(',')
                    .append(csvCell(e.place)).append(',')
                    .append(csvCell(e.method.label)).append(',')
                    .append(e.amount).append(',')
                    .append(csvCell(e.memo)).append(',')
                    .append(e.photos.size).append('\n')
            }
        }
        sb.append(csvCell("합계")).append(",,,,,")
            .append(total).append(',')
            .append(csvCell("카드 $card / 현금 $cash")).append(',')
            .append('\n')
        sb.append(csvCell("건수")).append(",").append(count).append("\n")
        return sb.toString()
    }

    private fun csvCell(s: String): String {
        val needsQuote = s.contains(',') || s.contains('"') || s.contains('\n')
        val body = s.replace("\"", "\"\"")
        return if (needsQuote) "\"$body\"" else body
    }

    private fun readme(
        now: LocalDateTime,
        tripCount: Int,
        entryCount: Int,
        photoCount: Int,
        docCount: Int
    ): String = """
        여행비 정산기 백업
        ------------------
        만든 시각: ${now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))}

        data.json   : 여행 ${tripCount}개 · 지출 ${entryCount}건 (복원용 원본 데이터)
        summary.csv : 같은 내용을 엑셀에서 바로 열 수 있게 정리한 표
        photos/     : 영수증·여행 사진 원본 ${photoCount}개
        docs/       : 보관한 일정표·예약증 PDF ${docCount}개

        복원: 앱 → 일자별 내역 아래 '백업 · 복원' → '백업 파일 복원'에서 이 zip 파일을 고르면
        지출 내역과 사진·PDF가 함께 돌아옵니다. 이미 있는 여행은 새로 덧붙지 않고
        같은 번호의 내역만 채워집니다.

        이 파일에는 개인 지출 기록이 들어 있습니다. 남에게 보내거나 공개하지 마세요.
    """.trimIndent() + "\n"

    // ---------------------------------------------------------------- 살펴보기

    fun inspect(zip: File): Manifest {
        ZipFile(zip).use { zf ->
            val dataEntry = zf.getEntry(DATA_JSON)
                ?: throw IllegalArgumentException("data.json 이 없는 파일입니다")
            val text = zf.getInputStream(dataEntry).use { it.readBytes().toString(Charsets.UTF_8) }
            val root = MiniJson.objOf(MiniJson.parse(text))
            val trips = MiniJson.listOf(root["trips"])
            var entries = 0
            var photos = 0
            var docs = 0
            for (t in trips) {
                val trip = MiniJson.objOf(t)
                val es = MiniJson.listOf(trip["entries"])
                entries += es.size
                for (e in es) {
                    photos += MiniJson.listOf(MiniJson.objOf(e)["photos"]).size
                }
                docs += MiniJson.listOf(trip["docs"]).size
            }
            return Manifest(
                tripCount = trips.size,
                entryCount = entries,
                photoCount = photos,
                docCount = docs,
                exportedAt = MiniJson.str(root, "exportedAt")
            )
        }
    }

    // ---------------------------------------------------------------- 복원

    /**
     * zip 을 앱 장부에 합친다.
     *  - 없는 여행은 그대로 추가하고, 이미 있는 여행(같은 id)은 빠진 내역만 채운다.
     *  - 사진·PDF 는 앱 저장소에 없을 때만 복사한다.
     */
    fun restore(zip: File, book: TripBook, photosDir: File, docsDir: File): RestoreResult {
        ZipFile(zip).use { zf ->
            val dataEntry = zf.getEntry(DATA_JSON)
                ?: throw IllegalArgumentException("data.json 이 없는 파일입니다")
            val text = zf.getInputStream(dataEntry).use { it.readBytes().toString(Charsets.UTF_8) }
            val root = MiniJson.objOf(MiniJson.parse(text))
            val app = MiniJson.str(root, "app")
            if (app.isNotEmpty() && app != APP_ID) {
                throw IllegalArgumentException("여행비 정산기 백업 파일이 아닙니다")
            }

            photosDir.mkdirs()
            docsDir.mkdirs()

            var addedTrips = 0
            var addedEntries = 0
            var addedPhotos = 0
            var addedDocs = 0

            for (t in MiniJson.listOf(root["trips"])) {
                val tripJson = MiniJson.objOf(t)
                val start = runCatching { LocalDate.parse(MiniJson.str(tripJson, "start")) }.getOrNull()
                val end = runCatching { LocalDate.parse(MiniJson.str(tripJson, "end")) }.getOrNull()
                if (start == null || end == null) continue
                val name = MiniJson.str(tripJson, "name", "복원한 여행")
                val tripId = MiniJson.str(tripJson, "id").ifBlank {
                    "r" + System.nanoTime().toString().takeLast(9)
                }

                val existing = book.trip(tripId)
                val target = existing ?: Trip(tripId, name, start, end).also {
                    book.trips.add(it)
                    addedTrips++
                }
                if (existing != null) {
                    // 이름·기간은 이미 있는 쪽을 그대로 둔다(사용자가 고쳤을 수 있다)
                }

                for (e in MiniJson.listOf(tripJson["entries"])) {
                    val ej = MiniJson.objOf(e)
                    val date = runCatching { LocalDate.parse(MiniJson.str(ej, "date")) }.getOrNull() ?: continue
                    val amount = MiniJson.int(ej, "amount")
                    if (amount <= 0) continue
                    val entryId = MiniJson.str(ej, "id").ifBlank {
                        "e" + System.nanoTime().toString().takeLast(9)
                    }
                    if (book.findEntry(entryId) != null) continue

                    val photos = MiniJson.listOf(ej["photos"]).mapNotNull { p ->
                        val fileName = p as? String ?: return@mapNotNull null
                        if (copyFromZip(zf, "photos/$fileName", File(photosDir, fileName))) {
                            addedPhotos++
                        }
                        fileName
                    }

                    book.entries.add(
                        Expense(
                            id = entryId,
                            tripId = target.id,
                            date = date,
                            place = MiniJson.str(ej, "place"),
                            amount = amount,
                            method = PayMethod.of(MiniJson.str(ej, "method")),
                            memo = MiniJson.str(ej, "memo"),
                            time = MiniJson.str(ej, "time"),
                            photos = photos
                        )
                    )
                    addedEntries++
                }

                for (d in MiniJson.listOf(tripJson["docs"])) {
                    val dj = MiniJson.objOf(d)
                    val fileName = MiniJson.str(dj, "file")
                    if (fileName.isBlank()) continue
                    if (book.docs.any { it.fileName == fileName && it.tripId == target.id }) continue
                    if (!copyFromZip(zf, "docs/$fileName", File(docsDir, fileName))) continue
                    addedDocs++
                    book.docs.add(
                        TripDoc(
                            id = MiniJson.str(dj, "id").ifBlank { "p" + System.nanoTime().toString().takeLast(9) },
                            tripId = target.id,
                            name = MiniJson.str(dj, "name", fileName),
                            fileName = fileName,
                            size = MiniJson.long(dj, "size"),
                            added = MiniJson.str(dj, "added")
                        )
                    )
                }
            }

            if (book.selectedTripId.isBlank() || book.trip(book.selectedTripId) == null) {
                book.selectedTripId = book.trips.firstOrNull()?.id ?: ""
            }
            return RestoreResult(addedTrips, addedEntries, addedPhotos, addedDocs)
        }
    }

    /** zip 안의 파일을 대상 폴더로 복사한다. 이미 있으면 건너뛰고 true 를 돌려준다. */
    private fun copyFromZip(zf: ZipFile, entryName: String, target: File): Boolean {
        val entry = zf.getEntry(entryName) ?: return false
        if (target.exists() && target.length() > 0) return true
        target.parentFile?.mkdirs()
        return try {
            zf.getInputStream(entry).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.length() > 0
        } catch (t: Throwable) {
            target.delete()
            false
        }
    }
}
