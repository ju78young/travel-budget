package com.nurungji.tripexpense

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Log
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * 정산 보고서(HTML)를 안드로이드 인쇄 화면으로 넘긴다.
 * 사용자는 거기서 "PDF로 저장"을 골라 원하는 폴더에 저장한다. 권한도 외부 라이브러리도 필요 없다.
 */
class PdfReport(
    private val activity: Activity,
    private val media: MediaStore
) {

    /** 인쇄가 끝날 때까지 WebView 가 사라지지 않게 붙잡아 둔다. */
    private var printView: WebView? = null
    private var busy = false

    /** 메인 스레드에서 호출한다. */
    fun print(jobName: String, html: String, onError: (String) -> Unit) {
        if (busy) return
        busy = true
        Thread {
            // 사진을 줄여 넣는 일은 오래 걸릴 수 있어 뒤에서 한다
            val filled = runCatching { embedPhotos(html) }
            activity.runOnUiThread {
                filled.fold(
                    onSuccess = { render(jobName, it, onError) },
                    onFailure = { fail(it, onError) }
                )
            }
        }.start()
    }

    private fun embedPhotos(html: String): String {
        val cache = HashMap<String, String>()
        return PHOTO.replace(html) { match ->
            val name = match.groupValues[1]
            cache.getOrPut(name) { media.printDataUrl(name) }
        }
    }

    private fun render(jobName: String, html: String, onError: (String) -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) {
            busy = false
            return
        }
        try {
            val view = WebView(activity)
            var started = false
            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(page: WebView, url: String?) {
                    if (started) return
                    started = true
                    try {
                        val manager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
                        val attributes = PrintAttributes.Builder()
                            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                            .build()
                        manager.print(jobName, page.createPrintDocumentAdapter(jobName), attributes)
                        busy = false
                    } catch (t: Throwable) {
                        fail(t, onError)
                    }
                }
            }
            printView = view
            view.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        } catch (t: Throwable) {
            fail(t, onError)
        }
    }

    private fun fail(t: Throwable, onError: (String) -> Unit) {
        busy = false
        Log.w(TAG, "PDF 내보내기 실패", t)
        onError("PDF를 만들지 못했습니다")
    }

    companion object {
        private const val TAG = "TripExpense"
        private val PHOTO = Regex("trip-photo:([A-Za-z0-9._-]+)")
    }
}
