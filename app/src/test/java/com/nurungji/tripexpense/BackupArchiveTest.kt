package com.nurungji.tripexpense

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.zip.ZipFile

/** ZIP 하나로 묶는 백업 — 만들기 → 살펴보기 → 복원 왕복을 그대로 검증한다. */
class BackupArchiveTest {

    private val today = LocalDate.of(2026, 11, 30)
    private val root = File(System.getProperty("java.io.tmpdir"), "trip-backup-test-" + System.nanoTime())
    private val photosDir = File(root, "photos")
    private val docsDir = File(root, "docs")

    private fun prepare(): TripBook {
        photosDir.mkdirs()
        docsDir.mkdirs()
        File(photosDir, "r1.jpg").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        File(photosDir, "r2.jpg").writeBytes(byteArrayOf(6, 7, 8))
        File(docsDir, "itinerary.pdf").writeBytes("%PDF-1.4 test".toByteArray())

        val book = TripBook()
        val jeju = book.addTrip("제주여행", today, today.plusDays(2))
        book.addEntry(jeju.id, today, "공항 주차비", 12_000, PayMethod.CARD, "이틀치", "14:10", listOf("r1.jpg"))
        book.addEntry(jeju.id, today, "고등어횟집", 45_000, PayMethod.CASH, "", "19:15", listOf("r2.jpg"))
        book.addEntry(jeju.id, today.plusDays(1), "카페 델문도", 8_500, PayMethod.CARD)
        book.addDoc(jeju.id, "제주여행 일정표.pdf", "itinerary.pdf", 15L, "2026-11-30")

        val busan = book.addTrip("부산 나들이", today.plusDays(20), today.plusDays(21))
        book.addEntry(busan.id, today.plusDays(20), "돼지국밥", 9_000, PayMethod.CASH)
        book.select(jeju.id)
        return book
    }

    @After
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun `한 여행을 백업하면 zip 안에 data json 과 csv 와 사진이 들어 있다`() {
        val book = prepare()
        val zip = File(root, "backup.zip")
        val result = BackupArchive.create(
            out = zip, book = book, today = today,
            tripId = book.currentTrip()!!.id,
            photosDir = photosDir, docsDir = docsDir,
            now = LocalDateTime.of(2026, 11, 30, 15, 5)
        )

        assertTrue(zip.exists())
        assertEquals(3, result.entries)
        assertEquals(2, result.photos)
        assertEquals(1, result.docs)

        ZipFile(zip).use { zf ->
            assertNotNull(zf.getEntry("data.json"))
            assertNotNull(zf.getEntry("summary.csv"))
            assertNotNull(zf.getEntry("README.txt"))
            assertNotNull(zf.getEntry("photos/r1.jpg"))
            assertNotNull(zf.getEntry("photos/r2.jpg"))
            assertNotNull(zf.getEntry("docs/itinerary.pdf"))
            // 이 여행만 백업했으므로 다른 여행(부산) 기록은 들어가지 않는다
            val json = zf.getInputStream(zf.getEntry("data.json")).use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue(json.contains("제주여행"))
            assertFalse(json.contains("돼지국밥"))
        }
    }

    @Test
    fun `전체 백업에는 모든 여행이 들어간다`() {
        val book = prepare()
        val zip = File(root, "all.zip")
        BackupArchive.create(zip, book, today, null, photosDir, docsDir, LocalDateTime.of(2026, 11, 30, 15, 5))
        val manifest = BackupArchive.inspect(zip)
        assertEquals(2, manifest.tripCount)
        assertEquals(4, manifest.entryCount)
        assertEquals(2, manifest.photoCount)
        assertEquals(1, manifest.docCount)
        assertEquals("2026-11-30T15:05", manifest.exportedAt)
    }

    @Test
    fun `csv 에 금액과 카드 현금 합계가 사람이 읽을 수 있게 들어간다`() {
        val book = prepare()
        val zip = File(root, "csv.zip")
        BackupArchive.create(zip, book, today, null, photosDir, docsDir)
        val csv = ZipFile(zip).use { zf ->
            zf.getInputStream(zf.getEntry("summary.csv")).use { it.readBytes().toString(Charsets.UTF_8) }
        }
        assertTrue(csv.startsWith("\uFEFF"))                    // 엑셀 한글
        assertTrue(csv.contains("공항 주차비"))
        assertTrue(csv.contains("12000"))
        assertTrue(csv.contains("카드"))                        // 결제수단
        assertTrue(csv.contains("합계"))
        assertTrue(csv.contains("74500"))                      // 전체 합계(12,000+45,000+8,500+9,000)
    }

    @Test
    fun `빈 장부도 백업 파일이 만들어진다`() {
        val book = TripBook()
        val zip = File(root, "empty.zip")
        val result = BackupArchive.create(zip, book, today, null, photosDir, docsDir)
        assertEquals(0, result.entries)
        assertTrue(zip.exists())
        assertEquals(0, BackupArchive.inspect(zip).entryCount)
    }

    @Test
    fun `백업을 새 장부로 복원하면 지출 사진 PDF 가 모두 돌아온다`() {
        val book = prepare()
        val zip = File(root, "restore.zip")
        BackupArchive.create(zip, book, today, null, photosDir, docsDir)

        // 새 폰: 빈 장부
        val fresh = TripBook()
        val newPhotos = File(root, "new-photos").apply { mkdirs() }
        val newDocs = File(root, "new-docs").apply { mkdirs() }
        val result = BackupArchive.restore(zip, fresh, newPhotos, newDocs)

        assertEquals(2, result.trips)
        assertEquals(4, result.entries)
        assertEquals(2, result.photos)
        assertEquals(1, result.docs)

        val jeju = fresh.trips.first { it.name == "제주여행" }
        val summary = fresh.summary(jeju.id, today)!!
        assertEquals(65_500, summary.total)
        assertEquals(20_500, summary.card)
        assertEquals(45_000, summary.cash)
        assertEquals(3, summary.count)

        val entry = fresh.entries.first { it.place == "공항 주차비" }
        assertEquals(listOf("r1.jpg"), entry.photos)
        assertEquals("이틀치", entry.memo)
        assertEquals("14:10", entry.time)
        assertTrue(File(newPhotos, "r1.jpg").exists())
        assertTrue(File(newDocs, "itinerary.pdf").exists())
        assertEquals(1, fresh.docsOf(jeju.id).size)
        assertEquals("제주여행 일정표.pdf", fresh.docsOf(jeju.id).first().name)
        assertTrue(fresh.selectedTripId.isNotEmpty())
    }

    @Test
    fun `같은 백업을 두 번 복원해도 내역이 늘지 않는다`() {
        val book = prepare()
        val zip = File(root, "twice.zip")
        BackupArchive.create(zip, book, today, null, photosDir, docsDir)

        val fresh = TripBook()
        val p = File(root, "p2").apply { mkdirs() }
        val d = File(root, "d2").apply { mkdirs() }
        BackupArchive.restore(zip, fresh, p, d)
        val second = BackupArchive.restore(zip, fresh, p, d)
        assertEquals(4, fresh.entries.size)
        assertEquals(0, second.entries)
        assertEquals(1, fresh.docs.size)
    }

    @Test
    fun `다른 앱의 zip 은 복원하지 않는다`() {
        val zip = File(root, "other.zip")
        zip.parentFile.mkdirs()
        java.util.zip.ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(java.util.zip.ZipEntry("data.json"))
            out.write("{\"app\":\"other-app\",\"trips\":[]}".toByteArray())
            out.closeEntry()
        }
        val book = TripBook()
        var failed = false
        try {
            BackupArchive.restore(zip, book, photosDir, docsDir)
        } catch (e: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(0, book.entries.size)
    }

    @Test
    fun `백업이 아닌 파일은 살펴보기에서 걸러진다`() {
        val zip = File(root, "junk.zip")
        zip.parentFile.mkdirs()
        java.util.zip.ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(java.util.zip.ZipEntry("hello.txt"))
            out.write("hi".toByteArray())
            out.closeEntry()
        }
        var failed = false
        try {
            BackupArchive.inspect(zip)
        } catch (e: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun `읽을 수 있는 data json 이 들어 있다`() {
        val book = prepare()
        val zip = File(root, "readable.zip")
        BackupArchive.create(zip, book, today, null, photosDir, docsDir)
        val text = ZipFile(zip).use { zf ->
            zf.getInputStream(zf.getEntry("data.json")).use { it.readBytes().toString(Charsets.UTF_8) }
        }
        val rootJson = MiniJson.objOf(MiniJson.parse(text))
        assertEquals(BackupArchive.APP_ID, MiniJson.str(rootJson, "app"))
        assertEquals(1, MiniJson.int(rootJson, "format"))
        val trips = MiniJson.listOf(rootJson["trips"])
        assertEquals(2, trips.size)
        val first = MiniJson.objOf(trips.first { MiniJson.str(MiniJson.objOf(it), "name") == "제주여행" })
        assertEquals("2026-11-30", MiniJson.str(first, "start"))
        assertEquals("2026-12-02", MiniJson.str(first, "end"))
    }
}
