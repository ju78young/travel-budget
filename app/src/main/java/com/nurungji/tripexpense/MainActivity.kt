package com.nurungji.tripexpense

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File

class MainActivity : Activity() {

    lateinit var webView: WebView
        private set

    private lateinit var bridge: ExpenseBridge
    private val media: MediaStore by lazy { MediaStore(this) }

    private var pendingShare: String? = null
    private var pendingBackupName: String? = null
    private var pendingPdfName: String? = null
    private var pageReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.statusBarColor = Color.parseColor("#0F2E4C")
        window.navigationBarColor = Color.parseColor("#EFF3F8")

        webView = findViewById(R.id.webView)
        setupWebView()
        // 다리는 반드시 loadUrl 전에 넣는다. 웹 화면은 이 객체의 메서드를
        // 수신자를 다리 자신으로 해서만 부를 수 있다(apply(bridge, ...)).
        bridge = ExpenseBridge(this, media)
        try {
            webView.addJavascriptInterface(bridge, "TripBridge")
        } catch (t: Throwable) {
            Log.e(TAG, "TripBridge 등록 실패 — 웹은 기기 저장 모드로 동작합니다", t)
        }
        webView.loadUrl("file:///android_asset/www/index.html")

        // 문자 앱에서 공유해 들어온 경우
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            if (text.isNotBlank()) {
                pendingShare = text
                flushShare()
            }
        }
    }

    private fun flushShare() {
        if (!pageReady) return
        val text = pendingShare ?: return
        pendingShare = null
        webView.evaluateJavascript(
            "(function(){try{window.TripApp&&window.TripApp.onSharedText(${StateJson.quote(text)});}catch(e){}})()",
            null
        )
    }

    /** 웹 화면이 준비됐다는 신호 — 그 전에 들어온 공유 문자를 넘긴다. */
    fun onPageReady() {
        pageReady = true
        flushShare()
    }

    fun readClipboard(): String {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = manager.primaryClip ?: return ""
        if (clip.itemCount == 0) return ""
        return clip.getItemAt(0).coerceToText(this)?.toString() ?: ""
    }

    // ---------------------------------------------------------------- 사진·문서 고르기

    /** 갤러리·파일 앱에서 사진을 여러 장 고른다. */
    fun pickPhotos() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        if (!startPicker(intent, REQ_PHOTOS)) {
            val fallback = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            startPicker(fallback, REQ_PHOTOS)
        }
    }

    /** 파일 앱에서 PDF(일정표·예약증)를 고른다. */
    fun pickDoc() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
        }
        if (!startPicker(intent, REQ_DOC)) {
            startPicker(Intent(Intent.ACTION_GET_CONTENT).apply { type = "application/pdf" }, REQ_DOC)
        }
    }

    private fun startPicker(intent: Intent, code: Int): Boolean = try {
        startActivityForResult(intent, code)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "파일 선택기를 열지 못했습니다", t)
        false
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return

        when (requestCode) {
            REQ_PHOTOS -> {
                val uris = mutableListOf<Uri>()
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let { uris.add(it) }
                } else {
                    data.data?.let { uris.add(it) }
                }
                if (uris.isEmpty()) return
                toastJs("사진 " + uris.size + "장을 가져오는 중…")
                Thread {
                    val names = uris.mapNotNull { uri -> runCatching { media.importPhoto(uri) }.getOrNull() }
                    runOnUiThread {
                        if (names.isEmpty()) {
                            toastJs("사진을 가져오지 못했습니다")
                        } else {
                            val json = names.joinToString(",", "[", "]") { name ->
                                "{\"name\":" + StateJson.quote(name) +
                                    ",\"url\":" + StateJson.quote(media.photoUrl(name)) +
                                    ",\"thumb\":" + StateJson.quote(media.thumbUrl(name)) + "}"
                            }
                            webView.evaluateJavascript(
                                "(function(){try{window.TripApp&&window.TripApp.onPhotosPicked($json);}catch(e){}})()",
                                null
                            )
                        }
                    }
                }.start()
            }

            REQ_DOC -> {
                val uri = data.data ?: return
                toastJs("문서를 가져오는 중…")
                Thread {
                    val displayName = media.displayName(uri)
                    val imported = runCatching { media.importDoc(uri) }.getOrNull()
                    runOnUiThread {
                        if (imported == null) {
                            toastJs("문서를 가져오지 못했습니다")
                        } else {
                            val state = bridge.attachDoc(displayName, imported.first, imported.second)
                            pushState(state)
                            toastJs("문서를 보관함에 넣었습니다")
                        }
                    }
                }.start()
            }

            REQ_SAVE_BACKUP -> {
                val target = data.data ?: return
                val name = pendingBackupName ?: return
                Thread {
                    val ok = runCatching {
                        val source = File(File(cacheDir, "backup"), name)
                        contentResolver.openOutputStream(target)?.use { out ->
                            source.inputStream().use { it.copyTo(out) }
                        } != null
                    }.getOrDefault(false)
                    runOnUiThread {
                        toastJs(if (ok) "백업 파일을 저장했습니다" else "백업 파일을 저장하지 못했습니다")
                    }
                }.start()
            }

            REQ_SAVE_PDF -> {
                val target = data.data ?: return
                val name = pendingPdfName ?: return
                Thread {
                    val ok = runCatching {
                        val source = File(File(cacheDir, "pdf"), name)
                        contentResolver.openOutputStream(target)?.use { out ->
                            source.inputStream().use { it.copyTo(out) }
                        } != null
                    }.getOrDefault(false)
                    runOnUiThread {
                        toastJs(if (ok) "PDF를 저장했습니다" else "PDF를 저장하지 못했습니다")
                    }
                }.start()
            }

            REQ_BACKUP -> {
                val uri = data.data ?: return
                toastJs("백업 파일을 읽는 중…")
                Thread {
                    val local = File(File(cacheDir, "backup").apply { mkdirs() }, "restore-${System.currentTimeMillis()}.zip")
                    val copied = runCatching {
                        contentResolver.openInputStream(uri)?.use { input ->
                            local.outputStream().use { output -> input.copyTo(output) }
                        } != null && local.length() > 0
                    }.getOrDefault(false)
                    val result = if (copied) bridge.restoreFrom(local) else null
                    runOnUiThread {
                        local.delete()
                        if (result == null) {
                            toastJs("백업 파일을 읽지 못했습니다")
                        } else {
                            pushRestoreResult(result)
                        }
                    }
                }.start()
            }
        }
    }

    fun pushState(stateJson: String) {
        webView.evaluateJavascript(
            "(function(){try{window.TripApp&&window.TripApp.onState($stateJson);}catch(e){}})()",
            null
        )
    }

    /** 복원 결과(성공: 새 화면 상태 포함 / 실패: 안내 문구). */
    private fun pushRestoreResult(resultJson: String) {
        webView.evaluateJavascript(
            "(function(){try{window.TripApp&&window.TripApp.onRestoreResult($resultJson);}catch(e){}})()",
            null
        )
    }

    fun rememberBackupName(name: String) {
        pendingBackupName = name
    }

    fun rememberPdfName(name: String) {
        pendingPdfName = name
    }

    fun toastJs(message: String) {
        webView.evaluateJavascript(
            "(function(){try{window.TripApp&&window.TripApp.onPickerMessage(${StateJson.quote(message)});}catch(e){}})()",
            null
        )
    }

    /** 보관한 PDF 를 PDF 뷰어 앱에서 연다(읽기 권한만 잠깐 넘긴다). */
    fun openPdf(fileName: String) {
        val uri = LocalFilesProvider.uriFor(this, "docs", fileName)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toastJs("PDF를 열 수 있는 앱이 없습니다 — 파일 앱에서 설치해 주세요")
        } catch (t: Throwable) {
            Log.w(TAG, "PDF 열기 실패", t)
            toastJs("PDF를 열지 못했습니다")
        }
    }

    // ---------------------------------------------------------------- 백업 파일 저장·공유·복원

    /** 만든 zip 을 폰의 원하는 곳에 저장한다. */
    fun saveBackup(name: String) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, name)
        }
        if (!startPicker(intent, REQ_SAVE_BACKUP)) {
            toastJs("저장할 곳을 열지 못했습니다")
        }
    }

    /** 만든 zip 을 메일·메신저로 공유한다. */
    fun shareBackup(name: String) {
        val uri = LocalFilesProvider.uriFor(this, "backup", name)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "여행비 정산기 백업")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, "백업 파일 공유"))
        } catch (t: Throwable) {
            Log.w(TAG, "백업 공유 실패", t)
            toastJs("공유할 앱을 열지 못했습니다")
        }
    }

    // ---------------------------------------------------------------- PDF 내보내기

    /** 만든 정산 PDF 를 폰의 원하는 곳에 저장한다. */
    fun savePdf(name: String) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, name)
        }
        if (!startPicker(intent, REQ_SAVE_PDF)) {
            toastJs("저장할 곳을 열지 못했습니다")
        }
    }

    /** 만든 정산 PDF 를 메일·메신저(카카오톡 등)·드라이브로 공유한다. */
    fun sharePdf(name: String) {
        val uri = LocalFilesProvider.uriFor(this, "pdf", name)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "여행비 정산서")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, "정산 PDF 공유"))
        } catch (t: Throwable) {
            Log.w(TAG, "PDF 공유 실패", t)
            toastJs("공유할 앱을 열지 못했습니다")
        }
    }

    /** 복원할 zip 을 고른다. */
    fun pickBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
        }
        if (!startPicker(intent, REQ_BACKUP)) {
            startPicker(Intent(Intent.ACTION_GET_CONTENT).apply { type = "application/zip" }, REQ_BACKUP)
        }
    }

    private fun setupWebView() {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = true
        s.allowContentAccess = true
        @Suppress("DEPRECATION")
        s.allowFileAccessFromFileURLs = true
        s.textZoom = 100
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.mediaPlaybackRequiresUserGesture = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = false

        // 웹 쪽 오류를 logcat 에 남겨 실기기 문제를 바로 볼 수 있게 한다
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                Log.i(TAG, "[web] ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                return true
            }
        }

        webView.setBackgroundColor(Color.parseColor("#EFF3F8"))
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url ?: return false
                if (url.scheme == "file") return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                    true
                } catch (t: Throwable) {
                    true
                }
            }
        }
    }

    companion object {
        private const val TAG = "TripExpense"
        private const val REQ_PHOTOS = 4001
        private const val REQ_DOC = 4002
        private const val REQ_SAVE_BACKUP = 4003
        private const val REQ_BACKUP = 4004
        private const val REQ_SAVE_PDF = 4005
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        webView.evaluateJavascript(
            "(function(){try{return (window.TripApp && window.TripApp.handleBack()) ? 'true' : 'false';}catch(e){return 'false';}})()"
        ) { value ->
            if (value == null || !value.contains("true")) finish()
        }
    }
}
