package tr.com.novaindirici.mesaj

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.FrameLayout
import java.io.File

/**
 * VOXIVA Android uygulaması.
 * Web uygulamasını tam ekran açar; dosya seçme, kamera, mikrofon (sesli mesaj),
 * indirme ve yerel bildirimleri Android'e bağlar.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraUri: Uri? = null
    private var pendingPermission: PermissionRequest? = null
    private val appUrl: String = BuildConfig.APP_URL
    private val host: String = Uri.parse(BuildConfig.APP_URL).host ?: ""

    companion object {
        const val CHANNEL_ID = "messages"
        const val EXTRA_CONV = "conv"
    }

    // ---- izin ve dosya seçici sonuçları
    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = fileCallback ?: return@registerForActivityResult
        fileCallback = null
        if (res.resultCode != RESULT_OK) { cb.onReceiveValue(null); return@registerForActivityResult }
        val data = res.data
        val uris = mutableListOf<Uri>()
        data?.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
        data?.data?.let { if (uris.isEmpty()) uris.add(it) }
        if (uris.isEmpty()) cameraUri?.let { uris.add(it) }
        cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val req = pendingPermission ?: return@registerForActivityResult
        pendingPermission = null
        val allowed = req.resources.filter { r ->
            (r == PermissionRequest.RESOURCE_AUDIO_CAPTURE && granted[Manifest.permission.RECORD_AUDIO] != false &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ||
            (r == PermissionRequest.RESOURCE_VIDEO_CAPTURE &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        }
        if (allowed.isEmpty()) req.deny() else req.grant(allowed.toTypedArray())
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Toast.makeText(this, "Bildirim izni verilmedi", Toast.LENGTH_SHORT).show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        createChannels(this)
        if (getSharedPreferences("nm", Context.MODE_PRIVATE).getBoolean("bg_on", false)) NotifyService.start(this)

        web = WebView(this)
        // Android 15+ (API 35/36) uygulamayı kenardan kenara çizer: durum çubuğu, gezinme çubuğu
        // ve klavye kadar boşluk bırakıp WebView'i bunların arasına yerleştiriyoruz.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = FrameLayout(this).apply { setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.brand)) }
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, false)
        }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(false)
            userAgentString = "$userAgentString NovaMesajAndroid/${BuildConfig.VERSION_NAME}"
        }
        web.addJavascriptInterface(Bridge(), "NovaAndroid")
        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, ua, disposition, mime, _ -> download(url, ua, disposition, mime) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })

        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl(startUrl(intent))

        // Bağlantı geri gelince sayfayı yenile
        (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread { if (web.url == null || web.url == "about:blank") web.loadUrl(appUrl) }
            }
        })
    }

    private fun startUrl(i: Intent?): String {
        val conv = i?.getIntExtra(EXTRA_CONV, 0) ?: 0
        val data = i?.data
        return when {
            conv > 0 -> "$appUrl?c=$conv"
            data != null && data.host == host -> data.toString()
            else -> appUrl
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val conv = intent.getIntExtra(EXTRA_CONV, 0)
        if (conv > 0) web.evaluateJavascript("window.novaOpenConv && window.novaOpenConv($conv)", null)
        else intent.data?.let { if (it.host == host) web.loadUrl(it.toString()) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onPause() { super.onPause(); NotifyService.appVisible = false; CookieManager.getInstance().flush() }

    // ---------------------------------------------------------------- sayfa yönetimi
    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
            val uri = req.url
            if ((uri.host == host || uri.host == "mesaj.novaindirici.com.tr" || uri.host == "www.voxiva.com.tr") && !uri.path.orEmpty().contains("ad_click")) return false
            // Dış bağlantılar ve reklamlar tarayıcıda açılır
            return try { startActivity(Intent(Intent.ACTION_VIEW, uri)); true } catch (e: ActivityNotFoundException) { true }
        }

        override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
            if (req.isForMainFrame) {
                view.loadDataWithBaseURL(null, offlineHtml(), "text/html", "utf-8", null)
            }
        }
    }

    private fun offlineHtml() = """
        <html><body style="background:#111b21;color:#e9edef;font-family:sans-serif;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;padding:24px">
        <div style="font-size:48px">📡</div><h2>Bağlantı yok</h2><p style="color:#8696a0">${getString(R.string.offline)}</p>
        <button onclick="location.href='$appUrl'" style="margin-top:16px;padding:12px 28px;border:0;border-radius:24px;background:#00a884;color:#fff;font-size:16px">Tekrar dene</button>
        </body></html>""".trimIndent()

    private inner class Chrome : WebChromeClient() {
        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = cb
            val accept = params.acceptTypes.joinToString(",").ifBlank { "*/*" }
            val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if (accept.contains("image") && !accept.contains("video")) "image/*" else "*/*"
                if (accept.contains("image") && accept.contains("video")) putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
            }
            val extras = mutableListOf<Intent>()
            if (accept == "*/*" || accept.contains("image")) {
                cameraIntent()?.let { extras.add(it) }
            }
            val chooser = Intent.createChooser(pick, "Dosya seçin").apply {
                if (extras.isNotEmpty()) putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toTypedArray())
            }
            return try { pickFiles.launch(chooser); true } catch (e: Exception) { fileCallback = null; false }
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            if (Uri.parse(request.origin.toString()).host != host) { request.deny(); return }
            runOnUiThread {
                pendingPermission = request
                val need = mutableListOf<String>()
                if (request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) need.add(Manifest.permission.RECORD_AUDIO)
                if (request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) need.add(Manifest.permission.CAMERA)
                micPermission.launch(need.toTypedArray())
            }
        }
    }

    private fun cameraIntent(): Intent? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            // Kamera izni manifest'te tanımlı olduğu için önce izin istenir; ilk seferde sadece galeri açılır
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 7)
            return null
        }
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "foto_${System.currentTimeMillis()}.jpg")
        cameraUri = FileProvider.getUriForFile(this, "$packageName.files", file)
        return Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, cameraUri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    private fun download(url: String, ua: String, disposition: String?, mime: String?) {
        try {
            val name = URLUtil.guessFileName(url, disposition, mime)
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                addRequestHeader("User-Agent", ua)
                setMimeType(mime)
                setTitle(name)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "VOXIVA/$name")
            }
            val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            val id = dm.enqueue(req)
            Toast.makeText(this, "İndiriliyor: $name", Toast.LENGTH_SHORT).show()
            // Uygulama güncellemesi (APK) inince yükleyiciyi aç
            if (BuildConfig.STORE == "site" && (name.endsWith(".apk", true) || mime == "application/vnd.android.package-archive")) {
                val rc = object : android.content.BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) {
                        if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return
                        try { unregisterReceiver(this) } catch (_: Exception) {}
                        val uri = dm.getUriForDownloadedFile(id) ?: return
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "application/vnd.android.package-archive")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                        } catch (_: Exception) {
                            Toast.makeText(c, "İndirildi. Bildirimden açarak yükleyin.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                ContextCompat.registerReceiver(this, rc, android.content.IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "İndirme başlatılamadı", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------- bildirimler
    /** Web sayfasının çağırdığı köprü: window.NovaAndroid */
    private inner class Bridge {
        @JavascriptInterface
        fun showNotification(title: String, body: String, conv: Int) {
            // Uygulama arka plandaysa bildirimi arka plan servisi gösterir (çift bildirim olmasın)
            if (!NotifyService.appVisible && getSharedPreferences("nm", Context.MODE_PRIVATE).getBoolean("bg_on", false)) return
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val open = Intent(this@MainActivity, MainActivity::class.java).apply {
                putExtra(EXTRA_CONV, conv)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(this@MainActivity, conv, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(this@MainActivity, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(0xFF22E27A.toInt())
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            try { NotificationManagerCompat.from(this@MainActivity).notify(conv, n) } catch (_: SecurityException) {}
        }

        @JavascriptInterface
        fun requestNotificationPermission() {
            if (Build.VERSION.SDK_INT >= 33) runOnUiThread { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            else runOnUiThread { Toast.makeText(this@MainActivity, "Bildirimler açık", Toast.LENGTH_SHORT).show() }
        }

        @JavascriptInterface
        fun setBadge(count: Int) {
            if (count == 0) NotificationManagerCompat.from(this@MainActivity).cancelAll()
        }

        @JavascriptInterface
        fun version(): String = BuildConfig.VERSION_NAME

        /** "play" ise uygulama Google Play'den güncellenir; web APK güncelleme penceresi göstermez. */
        @JavascriptInterface
        fun store(): String = BuildConfig.STORE

        /** Giriş yapılınca çağrılır: uygulama kapalıyken de bildirim gelsin */
        @JavascriptInterface
        fun startBackground() { runOnUiThread { NotifyService.start(this@MainActivity) } }

        /** Çıkış yapılınca çağrılır */
        @JavascriptInterface
        fun stopBackground() { runOnUiThread { NotifyService.stop(this@MainActivity) } }
    }

    override fun onResume() {
        super.onResume()
        NotifyService.appVisible = true
        NotificationManagerCompat.from(this).cancel(2_000_000_000)
        // İlk açılışta Android 13+ için bildirim izni iste
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            val prefs = getSharedPreferences("nm", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("asked_notif", false)) {
                prefs.edit().putBoolean("asked_notif", true).apply()
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        web.visibility = View.VISIBLE
    }
}
