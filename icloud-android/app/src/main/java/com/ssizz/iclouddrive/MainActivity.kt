package com.ssizz.iclouddrive

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.util.Base64
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.snackbar.Snackbar
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * iCloud Drive 를 안드로이드에서 쓰기 위한 앱.
 *
 * Apple 은 안드로이드용 공식 iCloud Drive API/SDK 를 제공하지 않으므로,
 * Apple 이 직접 운영하는 웹 앱(www.icloud.com/iclouddrive)을 WebView 로 띄우고
 * 웹뷰가 기본으로 못 하는 부분(업로드 선택창, 다운로드 저장, 로그인 유지, 공유로 올리기,
 * 전체 화면 동영상)을 네이티브로 채운다. 로그인(Apple ID + 2단계 인증)은 Apple 페이지에서
 * 직접 하며 앱은 비밀번호를 보거나 저장하지 않는다.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var errorView: View
    private lateinit var errorDetail: TextView
    private lateinit var defaultUserAgent: String

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pageError = false

    /** 다른 앱에서 공유받아 다음 업로드 때 넘길 파일들 */
    private var pendingUploads: List<Uri> = emptyList()
    private var uploadBar: Snackbar? = null

    /** 전체 화면 동영상 */
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    /** 파일 쓰기는 이 스레드 하나에서만 (조각 순서 보장) */
    private val io = Executors.newSingleThreadExecutor()
    private val sink by lazy { DownloadSink(contentResolver) }

    /** 이 앱이 DownloadManager 에 맡긴 다운로드 id → 파일 이름 */
    private val ourDownloads = HashMap<Long, String>()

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

    /** DownloadManager 다운로드가 끝나면 "열기" 버튼을 보여준다. */
    private val downloadDone = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
            val name = ourDownloads.remove(id) ?: return
            val dm = getSystemService(DownloadManager::class.java)
            val ok = dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                c.moveToFirst() &&
                    c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) ==
                    DownloadManager.STATUS_SUCCESSFUL
            } ?: false
            val uri = if (ok) dm.getUriForDownloadedFile(id) else null
            if (uri != null) {
                showSaved(name, uri, dm.getMimeTypeForDownloadedFile(id) ?: DownloadSink.mimeFromName(name))
            } else {
                snack(getString(R.string.download_failed, name))
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        // 제목에 버전을 붙여 어떤 버전이 깔렸는지 바로 보이게 한다.
        supportActionBar?.title = getString(R.string.app_name) + " v" +
            packageManager.getPackageInfo(packageName, 0).versionName
        // 상단 막대 왼쪽 ← 뒤로가기 버튼 (항상 표시, 누르면 이전 화면으로)
        toolbar.setNavigationIcon(R.drawable.ic_back)
        toolbar.navigationContentDescription = getString(R.string.back)
        toolbar.setNavigationOnClickListener { goBack() }

        root = findViewById(R.id.root)
        web = findViewById(R.id.web)
        progress = findViewById(R.id.progress)
        errorView = findViewById(R.id.error_view)
        errorDetail = findViewById(R.id.error_detail)
        findViewById<Button>(R.id.retry).setOnClickListener {
            errorView.visibility = View.GONE
            if (web.url.isNullOrBlank()) web.loadUrl(HOME_URL) else web.reload()
        }

        // 안드로이드 WebView 표시("; wv", "Version/4.0")를 빼서 일반 Chrome 처럼 보이게 한다.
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

        // 다운로드 다리: iCloud 도메인 페이지에만 주입되고, 보낸 곳(origin)도 다시 확인한다.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(web, InjectedJs.BRIDGE, ICLOUD_ORIGINS, ::onBridgeMessage)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, InjectedJs.DOWNLOAD_HOOK, ICLOUD_ORIGINS)
        }

        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                saveInPage(url, mimeType)
            } else {
                enqueueDownload(url, userAgent, contentDisposition, mimeType)
            }
        }

        ContextCompat.registerReceiver(
            this, downloadDone,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED, // 시스템 DownloadManager 가 보내는 방송
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> exitFullscreen()
                    web.canGoBack() -> web.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            web.loadUrl(HOME_URL)
        }
        if (savedInstanceState == null) handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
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
        unregisterReceiver(downloadDone)
        io.shutdown()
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

    /** 상단 ← 버튼: 이전 화면으로. 더 갈 곳이 없으면 알려 준다. */
    private fun goBack() {
        when {
            customView != null -> exitFullscreen()
            web.canGoBack() -> web.goBack()
            else -> toast(getString(R.string.no_back))
        }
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

    // ---- 공유받은 파일 업로드 --------------------------------------------------

    private fun handleShareIntent(intent: Intent?) {
        intent ?: return
        val uris = when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        if (uris.isEmpty()) return
        pendingUploads = uris
        uploadBar?.dismiss()
        uploadBar = Snackbar.make(root, getString(R.string.upload_pending, uris.size), Snackbar.LENGTH_INDEFINITE)
            .setAction(R.string.cancel) { pendingUploads = emptyList() }
            .also { it.show() }
        if (web.url?.contains("/iclouddrive") != true) web.loadUrl(HOME_URL)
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
            ourDownloads[getSystemService(DownloadManager::class.java).enqueue(request)] = name
            snack(getString(R.string.download_started, name))
        } catch (e: Exception) {
            snack(getString(R.string.download_failed, e.message ?: name))
        }
    }

    /** DownloadListener 로 넘어온 blob:/data: URL 을 페이지 안 스크립트로 읽게 한다. */
    private fun saveInPage(url: String, mimeType: String?) {
        val js = "(window.__icloudSaveUrl ? window.__icloudSaveUrl(" +
            "${JSONObject.quote(url)}, '', ${JSONObject.quote(mimeType ?: "")}) : false)"
        web.evaluateJavascript(js) { result ->
            if (result != "true") snack(getString(R.string.download_failed, url.substringBefore(':')))
        }
    }

    /** 페이지 스크립트(InjectedJs)가 보내는 조각 저장 요청. UI 스레드에서 불린다. */
    @Suppress("UNUSED_PARAMETER")
    private fun onBridgeMessage(
        view: WebView,
        message: WebMessageCompat,
        sourceOrigin: Uri,
        isMainFrame: Boolean,
        reply: JavaScriptReplyProxy,
    ) {
        if (!isICloudHost(sourceOrigin.host) || sourceOrigin.scheme != "https") return
        val m = try {
            JSONObject(message.data ?: return)
        } catch (_: Exception) {
            return
        }
        val id = m.optString("id")
        fun answer(ok: Boolean) = runOnUiThread {
            if (!isDestroyed) reply.postMessage(JSONObject().put("id", id).put("ok", ok).toString())
        }
        when (m.optString("t")) {
            "begin" -> {
                val name = m.optString("name")
                val mime = m.optString("mime")
                io.execute {
                    val result = runCatching { sink.begin(id, name, mime) }
                    runOnUiThread {
                        result.onSuccess { s -> snack(getString(R.string.download_progress, s.name), Snackbar.LENGTH_INDEFINITE) }
                            .onFailure { e -> snack(getString(R.string.download_failed, e.message ?: name)) }
                    }
                    answer(result.isSuccess)
                }
            }
            "chunk" -> {
                val data = m.optString("data")
                io.execute {
                    val result = runCatching { sink.append(id, Base64.decode(data, Base64.DEFAULT)) }
                    result.onFailure { e -> runOnUiThread { snack(getString(R.string.download_failed, e.message ?: "")) } }
                    answer(result.isSuccess)
                }
            }
            "end" -> io.execute {
                val result = runCatching { sink.finish(id) }
                runOnUiThread {
                    result.onSuccess { s -> showSaved(s.name, s.uri, s.mime) }
                        .onFailure { e -> snack(getString(R.string.download_failed, e.message ?: "")) }
                }
                answer(result.isSuccess)
            }
            "fail" -> {
                io.execute { sink.abort(id) }
                snack(getString(R.string.download_failed, m.optString("msg")))
            }
        }
    }

    private fun showSaved(name: String, uri: Uri, mime: String) {
        Snackbar.make(root, getString(R.string.download_saved, name), Snackbar.LENGTH_LONG)
            .setAction(R.string.open) { openFile(uri, mime) }
            .show()
    }

    private fun openFile(uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.no_app_to_open))
        }
    }

    // ---- 전체 화면 동영상 -----------------------------------------------------

    private fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        supportActionBar?.hide()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun exitFullscreen() {
        val view = customView ?: return
        root.removeView(view)
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        supportActionBar?.show()
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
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
            pageError = false
            progress.visibility = View.VISIBLE
        }

        override fun onPageFinished(view: WebView, url: String?) {
            progress.visibility = View.GONE
            errorView.visibility = if (pageError) View.VISIBLE else View.GONE
            // DOCUMENT_START_SCRIPT 미지원 기기용 대체 주입
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
                isICloudHost(url?.let { Uri.parse(it).host })
            ) {
                view.evaluateJavascript(InjectedJs.DOWNLOAD_HOOK, null)
            }
            CookieManager.getInstance().flush()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            pageError = true
            errorDetail.text = getString(R.string.error_offline)
            errorView.visibility = View.VISIBLE
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            progress.progress = newProgress
            progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) = enterFullscreen(view, callback)

        override fun onHideCustomView() = exitFullscreen()

        override fun onShowFileChooser(
            webView: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            filePathCallback?.onReceiveValue(null)
            filePathCallback = null

            // 다른 앱에서 공유받은 파일이 있으면 선택창 없이 바로 넘긴다.
            if (pendingUploads.isNotEmpty()) {
                val uris = if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                    pendingUploads
                } else {
                    pendingUploads.take(1)
                }
                pendingUploads = pendingUploads.drop(uris.size)
                callback.onReceiveValue(uris.toTypedArray())
                uploadBar?.dismiss()
                uploadBar = null
                snack(getString(R.string.upload_attached, uris.size))
                return true
            }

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

    private fun snack(msg: String, duration: Int = Snackbar.LENGTH_LONG) {
        if (uploadBar?.isShown == true) {
            toast(msg) // 업로드 대기 안내를 가리지 않도록
        } else {
            Snackbar.make(root, msg, duration).show()
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        const val HOME_URL = "https://www.icloud.com/iclouddrive/"
        private const val KEY_DESKTOP = "desktop_mode"

        private const val DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/18.1 Safari/605.1.15"

        /** 다운로드 스크립트와 다리를 넣어 줄 페이지 */
        private val ICLOUD_ORIGINS = setOf(
            "https://icloud.com", "https://*.icloud.com",
            "https://icloud.com.cn", "https://*.icloud.com.cn",
        )

        /** 앱 안에서 열어도 되는 도메인 (그 밖은 기본 브라우저로) */
        private val APPLE_DOMAINS = listOf(
            "icloud.com", "icloud.com.cn", "apple.com", "apple.com.cn",
            "icloud-content.com", "apple-cloudkit.com", "cdn-apple.com", "mzstatic.com",
        )

        private fun hostMatches(host: String?, domains: List<String>): Boolean {
            val h = host?.lowercase() ?: return false
            return domains.any { h == it || h.endsWith(".$it") }
        }

        fun isAppleHost(host: String?) = hostMatches(host, APPLE_DOMAINS)

        fun isICloudHost(host: String?) = hostMatches(host, listOf("icloud.com", "icloud.com.cn"))

        /** Content-Disposition 의 filename*=UTF-8'' (한글 파일명) 을 우선 해석한다. */
        fun fileNameFor(url: String, contentDisposition: String?, mimeType: String?): String {
            if (contentDisposition != null) {
                Regex("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)", RegexOption.IGNORE_CASE)
                    .find(contentDisposition)?.let {
                        return sanitizeFileName(URLDecoder.decode(it.groupValues[1].trim('"'), "UTF-8"))
                    }
                Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    .find(contentDisposition)?.let { return sanitizeFileName(it.groupValues[1]) }
            }
            return sanitizeFileName(URLUtil.guessFileName(url, contentDisposition, mimeType))
        }
    }
}
