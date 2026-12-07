package com.ssizz.iclouddrive

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.net.URLDecoder

/**
 * iCloud Drive 를 안드로이드에서 쓰기 위한 앱.
 *
 * Apple 은 안드로이드용 공식 iCloud Drive API/SDK 를 제공하지 않으므로,
 * Apple 이 직접 운영하는 웹 앱(www.icloud.com/iclouddrive)을 WebView 로 띄우고
 * 웹뷰가 기본으로 못 하는 부분(파일 업로드 선택창, 다운로드 저장, 로그인 유지)을
 * 네이티브로 채워 넣는다. 로그인(Apple ID + 2단계 인증)은 Apple 페이지에서 직접 하며
 * 앱은 비밀번호를 보거나 저장하지 않는다.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var defaultUserAgent: String

    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private var desktopMode: Boolean
        get() = prefs.getBoolean(KEY_DESKTOP, false)
        set(value) = prefs.edit().putBoolean(KEY_DESKTOP, value).apply()

    /** 웹 페이지의 <input type="file"> → 안드로이드 파일 선택창 */
    private val fileChooser =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = filePathCallback ?: return@registerForActivityResult
            filePathCallback = null
            val data = result.data
            val uris = mutableListOf<Uri>()
            if (result.resultCode == RESULT_OK && data != null) {
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) uris += clip.getItemAt(i).uri
                } else {
                    data.data?.let { uris += it }
                }
            }
            callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        web = findViewById(R.id.web)
        progress = findViewById(R.id.progress)

        // 안드로이드 WebView 표시("; wv", "Version/4.0")를 빼서 일반 Chrome 처럼 보이게 한다.
        // 일부 Apple 페이지가 임베디드 WebView 를 지원하지 않는 브라우저로 판단하는 것을 막기 위함.
        defaultUserAgent = web.settings.userAgentString
            .replace("; wv", "")
            .replace(Regex("Version/\\d+(\\.\\d+)* "), "")

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false) // 새 창(target=_blank)은 같은 화면에서 연다
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
        }
        applyUserAgent()

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            // Apple 로그인은 idmsa.apple.com iframe 을 쓰므로 서드파티 쿠키가 필요하다.
            setAcceptThirdPartyCookies(web, true)
        }

        web.addJavascriptInterface(Bridge(), BRIDGE_NAME)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, BLOB_HOOK_JS, setOf("*"))
        }

        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            when {
                url.startsWith("blob:") -> downloadBlob(url, null, mimeType)
                url.startsWith("data:") -> saveDataUrl(url, null, mimeType)
                else -> enqueueDownload(url, userAgent, contentDisposition, mimeType)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) {
                    web.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            web.loadUrl(HOME_URL)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush() // 로그인 상태를 디스크에 저장
        web.onPause()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    // ---- 메뉴 ---------------------------------------------------------------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        menu.findItem(R.id.action_desktop).isChecked = desktopMode
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_home -> web.loadUrl(HOME_URL)
            R.id.action_refresh -> web.reload()
            R.id.action_desktop -> {
                desktopMode = !desktopMode
                item.isChecked = desktopMode
                applyUserAgent()
                web.reload()
            }
            R.id.action_downloads -> try {
                startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
            } catch (_: ActivityNotFoundException) {
            }
            R.id.action_logout -> confirmLogout()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun applyUserAgent() {
        web.settings.userAgentString = if (desktopMode) DESKTOP_UA else defaultUserAgent
        web.settings.loadWithOverviewMode = desktopMode
        web.settings.useWideViewPort = true
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setMessage(R.string.logout_confirm)
            .setPositiveButton(R.string.ok) { _, _ ->
                CookieManager.getInstance().removeAllCookies {
                    CookieManager.getInstance().flush()
                    WebStorage.getInstance().deleteAllData()
                    web.clearCache(true)
                    web.clearHistory()
                    web.loadUrl(HOME_URL)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- 다운로드 -----------------------------------------------------------

    /** 일반 https 다운로드: 쿠키를 붙여 시스템 DownloadManager 로 받는다. */
    private fun enqueueDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        val name = fileNameFor(url, contentDisposition, mimeType)
        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                addRequestHeader("User-Agent", userAgent ?: web.settings.userAgentString)
                web.url?.let { addRequestHeader("Referer", it) }
                if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
                setTitle(name)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            }
            getSystemService(DownloadManager::class.java).enqueue(request)
            toast(getString(R.string.download_started, name))
        } catch (e: Exception) {
            toast(getString(R.string.download_failed, e.message ?: name))
        }
    }

    /** blob: URL 은 웹 페이지 안에서만 읽을 수 있으므로 JS 로 읽어 Bridge 로 넘긴다. */
    private fun downloadBlob(url: String, name: String?, mimeType: String?) {
        val js = "($BLOB_READER_JS)(${JSONObject.quote(url)}, ${JSONObject.quote(name ?: "")}, " +
            "${JSONObject.quote(mimeType ?: "")});"
        web.evaluateJavascript(js, null)
    }

    private fun saveDataUrl(dataUrl: String, name: String?, mimeType: String?) {
        Thread {
            try {
                val comma = dataUrl.indexOf(',')
                require(comma > 0) { "잘못된 데이터" }
                val header = dataUrl.substring(5, comma) // "image/png;base64"
                val mime = header.substringBefore(';').ifBlank { mimeType ?: "application/octet-stream" }
                val payload = dataUrl.substring(comma + 1)
                val bytes = if (header.contains(";base64")) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else {
                    URLDecoder.decode(payload, "UTF-8").toByteArray()
                }
                val fileName = sanitize(
                    name?.takeIf { it.isNotBlank() }
                        ?: ("download" + (MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                            ?.let { ".$it" } ?: ""))
                )
                writeToDownloads(fileName, mime, bytes)
                runOnUiThread { toast(getString(R.string.download_saved, fileName)) }
            } catch (e: Exception) {
                runOnUiThread { toast(getString(R.string.download_failed, e.message ?: "")) }
            }
        }.start()
    }

    private fun writeToDownloads(name: String, mime: String, bytes: ByteArray) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("저장 위치를 만들 수 없습니다")
        try {
            resolver.openOutputStream(uri).use { out ->
                requireNotNull(out) { "파일을 열 수 없습니다" }.write(bytes)
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** JS → 네이티브 다리. Apple 도메인 페이지만 앱 안에서 열리므로 그 페이지들만 호출할 수 있다. */
    private inner class Bridge {
        @JavascriptInterface
        fun saveDataUrl(dataUrl: String, name: String, mimeType: String) {
            runOnUiThread { this@MainActivity.saveDataUrl(dataUrl, name, mimeType) }
        }

        @JavascriptInterface
        fun fail(message: String) {
            runOnUiThread { toast(getString(R.string.download_failed, message)) }
        }
    }

    // ---- WebView 클라이언트 ---------------------------------------------------

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            val scheme = uri.scheme ?: return true
            if (scheme == "http" || scheme == "https") {
                if (isAppleHost(uri.host)) return false
                openExternally(uri) // Apple 외 사이트는 기본 브라우저로
                return true
            }
            if (scheme == "blob" || scheme == "data" || scheme == "about") return false
            openExternally(uri) // mailto:, tel:, intent: 등
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            progress.visibility = View.VISIBLE
        }

        override fun onPageFinished(view: WebView, url: String?) {
            progress.visibility = View.GONE
            // DOCUMENT_START_SCRIPT 미지원 기기용 대체 주입
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                view.evaluateJavascript(BLOB_HOOK_JS, null)
            }
            CookieManager.getInstance().flush()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) toast(getString(R.string.offline))
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            progress.progress = newProgress
            progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            supportActionBar?.subtitle = title
        }

        override fun onShowFileChooser(
            webView: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            filePathCallback?.onReceiveValue(null)
            filePathCallback = callback

            val mimeTypes = params.acceptTypes.filter { it.contains('/') }.toTypedArray()
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                if (mimeTypes.isNotEmpty()) putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
                if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
            }
            return try {
                fileChooser.launch(Intent.createChooser(intent, null))
                true
            } catch (_: ActivityNotFoundException) {
                filePathCallback = null
                false
            }
        }
    }

    // ---- 유틸 ---------------------------------------------------------------

    private fun openExternally(uri: Uri) {
        try {
            val intent = if (uri.scheme == "intent") {
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    component = null
                    selector = null
                }
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        const val HOME_URL = "https://www.icloud.com/iclouddrive/"
        private const val KEY_DESKTOP = "desktop_mode"
        private const val BRIDGE_NAME = "ICloudBridge"

        private const val DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/18.1 Safari/605.1.15"

        private val APPLE_DOMAINS = listOf(
            "icloud.com", "icloud.com.cn", "apple.com", "apple.com.cn",
            "icloud-content.com", "apple-cloudkit.com", "cdn-apple.com", "mzstatic.com",
        )

        fun isAppleHost(host: String?): Boolean {
            val h = host?.lowercase() ?: return false
            return APPLE_DOMAINS.any { h == it || h.endsWith(".$it") }
        }

        fun sanitize(name: String): String =
            name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().ifBlank { "download" }

        /** Content-Disposition 의 filename*=UTF-8'' (한글 파일명) 을 우선 해석한다. */
        fun fileNameFor(url: String, contentDisposition: String?, mimeType: String?): String {
            if (contentDisposition != null) {
                Regex("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)", RegexOption.IGNORE_CASE)
                    .find(contentDisposition)?.let {
                        return sanitize(URLDecoder.decode(it.groupValues[1].trim('"'), "UTF-8"))
                    }
                Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    .find(contentDisposition)?.let { return sanitize(it.groupValues[1]) }
            }
            return sanitize(URLUtil.guessFileName(url, contentDisposition, mimeType))
        }

        /** blob URL 을 읽어 data URL 로 바꾼 뒤 네이티브로 넘기는 함수 (url, name, mime) */
        private const val BLOB_READER_JS = """function(u, n, m) {
  try {
    var x = new XMLHttpRequest();
    x.open('GET', u, true);
    x.responseType = 'blob';
    x.onload = function() {
      var r = new FileReader();
      r.onloadend = function() { $BRIDGE_NAME.saveDataUrl(r.result, n, m || x.response.type || ''); };
      r.readAsDataURL(x.response);
    };
    x.onerror = function() { $BRIDGE_NAME.fail(n || 'blob'); };
    x.send();
  } catch (e) { $BRIDGE_NAME.fail(String(e)); }
}"""

        /**
         * 웹 앱이 <a download="이름.ext" href="blob:..."> 를 만들어 click() 하는 방식으로
         * 파일을 내려줄 때, blob 이 해제되기 전에 바로 가로채 원래 파일 이름 그대로 저장한다.
         */
        private const val BLOB_HOOK_JS = """(function() {
  if (window.__icloudDlHook || typeof $BRIDGE_NAME === 'undefined') return;
  window.__icloudDlHook = true;
  var read = $BLOB_READER_JS;
  var orig = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function() {
    try {
      var h = this.href || '';
      if (h.indexOf('blob:') === 0 || (h.indexOf('data:') === 0 && this.hasAttribute('download'))) {
        if (h.indexOf('data:') === 0) { $BRIDGE_NAME.saveDataUrl(h, this.download || '', ''); }
        else { read(h, this.download || '', ''); }
        return;
      }
    } catch (e) {}
    return orig.apply(this, arguments);
  };
})();"""
    }
}
