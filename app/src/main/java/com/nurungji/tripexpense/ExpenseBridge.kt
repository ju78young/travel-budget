package com.nurungji.tripexpense

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import java.io.File
import java.time.LocalDate

/**
 * 웹 화면(assets/www/app.js)이 부르는 다리.
 * 모든 함수는 JSON 문자열을 돌려주고, 웹은 그 JSON 하나로 화면을 다시 그린다.
 */
class ExpenseBridge(
    private val activity: MainActivity,
    private val media: MediaStore
) {

    private val store = ExpenseStore(activity)
    private val book: TripBook = store.load().also { it.ensureSeed(LocalDate.now()) }
    private val pdfExporter by lazy { PdfExporter(activity, media) }
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val mediaUrls = MediaUrls(
        photo = { name -> media.photoUrl(name) },
        thumb = { name -> media.thumbUrl(name) }
    )

    init {
        store.save(book)
    }

    private fun saveAndState(): String {
        store.save(book)
        return state()
    }

    fun state(): String = StateJson.state(book, LocalDate.now(), mediaUrls)

    @JavascriptInterface
    fun appReady(): String {
        main.post { activity.onPageReady() }
        return synchronized(lock) { state() }
    }

    @JavascriptInterface
    fun getState(): String = synchronized(lock) { state() }

    // ---------------------------------------------------------------- 여행

    @JavascriptInterface
    fun selectTrip(id: String): String = synchronized(lock) {
        book.select(id)
        saveAndState()
    }

    @JavascriptInterface
    fun addTrip(name: String, start: String, end: String): String = synchronized(lock) {
        val from = runCatching { LocalDate.parse(start) }.getOrNull()
        val to = runCatching { LocalDate.parse(end) }.getOrNull()
        if (from != null && to != null) book.addTrip(name, from, to)
        saveAndState()
    }

    @JavascriptInterface
    fun updateTrip(id: String, name: String, start: String, end: String): String = synchronized(lock) {
        val from = runCatching { LocalDate.parse(start) }.getOrNull()
        val to = runCatching { LocalDate.parse(end) }.getOrNull()
        if (from != null && to != null) book.updateTrip(id, name, from, to)
        saveAndState()
    }

    @JavascriptInterface
    fun deleteTrip(id: String): String = synchronized(lock) {
        book.entriesOf(id).flatMap { it.photos }.forEach { media.deletePhoto(it) }
        book.docsOf(id).forEach { media.deleteDoc(it.fileName) }
        book.deleteTrip(id)
        book.ensureSeed(LocalDate.now())
        saveAndState()
    }

    // ---------------------------------------------------------------- 지출

    @JavascriptInterface
    fun addEntry(
        dateKey: String,
        place: String,
        amount: Int,
        method: String,
        memo: String,
        time: String,
        photos: String
    ): String = synchronized(lock) {
        val date = runCatching { LocalDate.parse(dateKey) }.getOrNull()
        val trip = book.currentTrip()
        if (date != null && trip != null) {
            book.addEntry(
                trip.id, date, place, amount, PayMethod.of(method), memo, time,
                photos = photoList(photos)
            )
        }
        saveAndState()
    }

    @JavascriptInterface
    fun updateEntry(
        id: String,
        dateKey: String,
        place: String,
        amount: Int,
        method: String,
        memo: String,
        time: String,
        photos: String
    ): String = synchronized(lock) {
        val date = runCatching { LocalDate.parse(dateKey) }.getOrNull()
        val before = book.findEntry(id)?.photos ?: emptyList()
        val after = photoList(photos)
        if (date != null) {
            book.updateEntry(id, date, place, amount, PayMethod.of(method), memo, time, after)
        }
        // 화면에서 뺀 사진은 파일도 지운다
        before.filterNot { it in after }.forEach { media.deletePhoto(it) }
        saveAndState()
    }

    @JavascriptInterface
    fun deleteEntry(id: String): String = synchronized(lock) {
        book.photosOf(id).forEach { media.deletePhoto(it) }
        book.deleteEntry(id)
        saveAndState()
    }

    private fun photoList(csv: String): List<String> =
        csv.split(';').map { it.trim() }.filter { it.isNotEmpty() && media.photoExists(it) }

    // ---------------------------------------------------------------- 사진

    /**
     * 웹 화면이 file:// 사진을 못 읽는 기기가 있을 때의 마지막 수단.
     * 사진 파일을 data URL 로 넘겨 화면에 반드시 보이게 한다(목록은 축소본, 크게 보기는 원본).
     */
    @JavascriptInterface
    fun imageData(name: String, thumb: Boolean): String {
        return try {
            val file = if (thumb) media.thumbFile(name) else media.photoFile(name)
            if (!file.exists() || file.length() <= 0L || file.length() > 14L * 1024 * 1024) return ""
            val mime = when (file.extension.lowercase()) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> "image/jpeg"
            }
            val b64 = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
            "data:$mime;base64,$b64"
        } catch (t: Throwable) {
            ""
        }
    }

    /** 갤러리·파일 앱에서 사진 고르기(고른 뒤 window.TripApp.onPhotosPicked 로 돌아온다). */
    @JavascriptInterface
    fun addPhotos() {
        main.post { activity.pickPhotos() }
    }

    /** 시트를 취소해 실제로 쓰이지 않게 된 사진 파일을 지운다. */
    @JavascriptInterface
    fun discardPhotos(csv: String): String {
        csv.split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { media.deletePhoto(it) }
        return "{\"ok\":true}"
    }

    // ---------------------------------------------------------------- 문서(PDF)

    @JavascriptInterface
    fun addDoc() {
        main.post { activity.pickDoc() }
    }

    /** 파일 선택기에서 고른 PDF 를 지금 여행 보관함에 넣는다(메인 스레드에서 호출). */
    fun attachDoc(displayName: String, fileName: String, size: Long): String = synchronized(lock) {
        val trip = book.currentTrip()
        if (trip != null) {
            book.addDoc(
                tripId = trip.id,
                name = displayName,
                fileName = fileName,
                size = size,
                added = LocalDate.now().toString()
            )
        }
        saveAndState()
    }

    @JavascriptInterface
    fun openDoc(id: String): String {
        val doc = synchronized(lock) { book.findDoc(id) } ?: return "{\"ok\":false}"
        main.post { activity.openPdf(doc.fileName) }
        return "{\"ok\":true}"
    }

    @JavascriptInterface
    fun deleteDoc(id: String): String = synchronized(lock) {
        val doc = book.deleteDoc(id)
        if (doc != null) media.deleteDoc(doc.fileName)
        saveAndState()
    }

    // ---------------------------------------------------------------- PDF 내보내기

    /**
     * 정산 PDF 를 만든다. dateKey 가 비어 있으면 여행 기간 전체, 아니면 그 하루만.
     * 사진은 includePhotos=true 일 때만 작게 줄여 넣는다.
     */
    @JavascriptInterface
    fun createPdf(dateKey: String, includePhotos: Boolean): String {
        val day: LocalDate? = if (dateKey.isBlank()) null else runCatching { LocalDate.parse(dateKey) }.getOrNull()
        val trip = synchronized(lock) { book.currentTrip() }
            ?: return "{\"ok\":false,\"message\":${StateJson.quote("여행을 먼저 만들어 주세요")}}"
        return try {
            val result = pdfExporter.export(book, trip.id, day, includePhotos, LocalDate.now())
                ?: return "{\"ok\":false,\"message\":${StateJson.quote("이 기간에는 내보낼 지출이 없습니다")}}"
            val scope = if (day == null) "여행 기간 전체" else "${PdfText.mdWeek(day)} · 1일"
            "{" +
                "\"ok\":true," +
                "\"name\":${StateJson.quote(result.file.name)}," +
                "\"size\":${result.file.length()}," +
                "\"sizeLabel\":${StateJson.quote(sizeLabel(result.file.length()))}," +
                "\"pages\":${result.pages}," +
                "\"entries\":${result.entries}," +
                "\"photos\":${result.photos}," +
                "\"scope\":${StateJson.quote(scope)}" +
                "}"
        } catch (t: Throwable) {
            android.util.Log.w("TripExpense", "PDF 내보내기 실패", t)
            "{\"ok\":false,\"message\":${StateJson.quote("PDF 를 만들지 못했습니다")}}"
        }
    }

    /** 만든 PDF 를 폰의 원하는 폴더에 저장(SAF). */
    @JavascriptInterface
    fun savePdf(name: String) {
        main.post {
            activity.rememberPdfName(name)
            activity.savePdf(name)
        }
    }

    /** 만든 PDF 를 카카오톡·메일·드라이브로 공유. */
    @JavascriptInterface
    fun sharePdf(name: String) {
        main.post { activity.sharePdf(name) }
    }

    // ---------------------------------------------------------------- 백업·복원

    /**
     * 지출·사진·PDF 를 zip 하나로 묶는다.
     * all=true 면 모든 여행, false 면 지금 보고 있는 여행만.
     */
    @JavascriptInterface
    fun createBackup(all: Boolean): String = synchronized(lock) {
        val tripId = if (all) null else book.currentTrip()?.id
        val dir = File(activity.cacheDir, "backup").apply { mkdirs() }
        val out = File(dir, BackupArchive.defaultFileName())
        try {
            val result = BackupArchive.create(
                out = out,
                book = book,
                today = LocalDate.now(),
                tripId = tripId,
                photosDir = media.photosDir,
                docsDir = media.docsDir
            )
            val scope = if (all) "전체 여행" else (book.currentTrip()?.name ?: "이 여행")
            "{" +
                "\"ok\":true," +
                "\"name\":${StateJson.quote(result.name)}," +
                "\"scope\":${StateJson.quote(scope)}," +
                "\"size\":${result.bytes}," +
                "\"sizeLabel\":${StateJson.quote(sizeLabel(result.bytes))}," +
                "\"entries\":${result.entries}," +
                "\"photos\":${result.photos}," +
                "\"docs\":${result.docs}" +
                "}"
        } catch (t: Throwable) {
            "{\"ok\":false,\"message\":${StateJson.quote("백업을 만들지 못했습니다")}}"
        }
    }

    /** 만든 zip 을 폰의 원하는 폴더에 저장(SAF). */
    @JavascriptInterface
    fun saveBackup(name: String) {
        main.post {
            activity.rememberBackupName(name)
            activity.saveBackup(name)
        }
    }

    /** 만든 zip 을 메일·메신저로 공유. */
    @JavascriptInterface
    fun shareBackup(name: String) {
        main.post { activity.shareBackup(name) }
    }

    /** zip 파일을 골라 복원한다(고른 뒤 MainActivity 가 restoreFrom 을 부른다). */
    @JavascriptInterface
    fun restoreBackup() {
        main.post { activity.pickBackup() }
    }

    /** 복원 실행 — 파일을 읽어 장부에 합치고 새 화면 상태를 돌려준다. */
    fun restoreFrom(file: File): String = synchronized(lock) {
        try {
            val result = BackupArchive.restore(file, book, media.photosDir, media.docsDir)
            store.save(book)
            "{" +
                "\"ok\":true," +
                "\"trips\":${result.trips}," +
                "\"entries\":${result.entries}," +
                "\"photos\":${result.photos}," +
                "\"docs\":${result.docs}," +
                "\"state\":${state()}" +
                "}"
        } catch (t: Throwable) {
            "{\"ok\":false,\"message\":${StateJson.quote("복원하지 못했습니다 — 여행비 정산기 백업 파일인지 확인해 주세요")}}"
        }
    }

    private fun sizeLabel(bytes: Long): String = when {
        bytes <= 0L -> "0B"
        bytes < 1024 -> "${bytes}B"
        bytes < 1024 * 1024 -> "${bytes / 1024}KB"
        else -> String.format("%.1fMB", bytes / 1024.0 / 1024.0)
    }

    /** 클립보드는 메인 스레드에서만 읽을 수 있어 읽은 뒤 자바스크립트로 되돌려 준다. */
    @JavascriptInterface
    fun requestClipboard() {
        main.post {
            val text = runCatching { activity.readClipboard() }.getOrElse { "" }
            val js = "(function(){try{window.TripApp&&window.TripApp.onClipboard(${StateJson.quote(text)});}catch(e){}})()"
            activity.webView.evaluateJavascript(js, null)
        }
    }
}
