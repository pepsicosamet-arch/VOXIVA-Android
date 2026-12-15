package tr.com.novaindirici.mesaj

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Uygulama kapalıyken yeni mesaj ve aramaları bildiren arka plan servisi.
 * Android WebView, Web Push desteklemediği için sunucu kısa aralıklarla sorgulanır
 * (api.php?action=notify_poll). Oturum, WebView'in çerezleriyle açılır.
 */
class NotifyService : Service() {

    companion object {
        const val CHANNEL_BG = "background"
        const val CHANNEL_CALLS = "calls"
        private const val FG_ID = 1
        private const val CALL_ID = 2_000_000_000
        @Volatile var appVisible = false
        @Volatile private var running = false

        fun start(ctx: Context) {
            ctx.getSharedPreferences("nm", Context.MODE_PRIVATE).edit().putBoolean("bg_on", true).apply()
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, NotifyService::class.java)) } catch (_: Exception) {}
        }

        fun stop(ctx: Context) {
            ctx.getSharedPreferences("nm", Context.MODE_PRIVATE).edit().putBoolean("bg_on", false).putLong("since", 0).apply()
            ctx.stopService(Intent(ctx, NotifyService::class.java))
        }
    }

    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL_BG)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF22E27A.toInt())
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Yeni mesajlar için bağlı")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .build()
        try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
            ServiceCompat.startForeground(this, FG_ID, n, type)
        } catch (e: Exception) {
            stopSelf(); return START_NOT_STICKY
        }
        if (!running) {
            running = true
            worker = Thread { loop() }.apply { isDaemon = true; start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        super.onDestroy()
    }

    private fun loop() {
        val prefs = getSharedPreferences("nm", Context.MODE_PRIVATE)
        var fails = 0
        while (running) {
            var wait = 12_000L
            try {
                val since = prefs.getLong("since", 0)
                val res = poll(since)
                if (res == null) { // oturum kapalı: servisi durdur
                    stop(this); return
                }
                fails = 0
                prefs.edit().putLong("since", res.optLong("since", since)).apply()
                if (!appVisible) {
                    val items = res.optJSONArray("items")
                    if (items != null) for (i in 0 until items.length()) {
                        val it = items.getJSONObject(i)
                        showMessage(it.optString("title"), it.optString("body"), it.optInt("conv"))
                    }
                }
                val call = res.optJSONObject("call")
                if (call != null && !appVisible && prefs.getLong("last_call", 0) != call.optLong("id")) {
                    prefs.edit().putLong("last_call", call.optLong("id")).apply()
                    showCall(call.optString("title"), call.optString("body"), call.optInt("conv"))
                }
                if (appVisible) wait = 20_000L
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                fails++
                wait = minOf(120_000L, 12_000L * (fails + 1)) // ağ yoksa giderek seyrek dene
            }
            try { Thread.sleep(wait) } catch (e: InterruptedException) { return }
        }
    }

    /** Sunucuyu sorgular; oturum yoksa null döner */
    private fun poll(since: Long): JSONObject? {
        val base = BuildConfig.APP_URL
        val url = URL(base + "api.php?action=notify_poll&since=" + since)
        val c = url.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", "NovaMesajAndroid/${BuildConfig.VERSION_NAME} (service)")
            CookieManager.getInstance().getCookie(base)?.let { c.setRequestProperty("Cookie", it) }
            val code = c.responseCode
            // Sunucunun yenilediği oturum çerezlerini WebView ile paylaş
            c.headerFields["Set-Cookie"]?.forEach { CookieManager.getInstance().setCookie(base, it) }
            CookieManager.getInstance().flush()
            if (code == 401) return null
            if (code != 200) throw IllegalStateException("HTTP $code")
            val body = c.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(body)
        } finally {
            c.disconnect()
        }
    }

    private fun canNotify(): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openIntent(conv: Int, req: Int): PendingIntent {
        val open = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_CONV, conv)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(this, req, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun showMessage(title: String, body: String, conv: Int) {
        if (!canNotify()) return
        val n = NotificationCompat.Builder(this, MainActivity.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF22E27A.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openIntent(conv, conv))
            .build()
        try { NotificationManagerCompat.from(this).notify(conv, n) } catch (_: SecurityException) {}
    }

    private fun showCall(title: String, body: String, conv: Int) {
        if (!canNotify()) return
        val n = NotificationCompat.Builder(this, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF22E27A.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setTimeoutAfter(40_000)
            .setContentIntent(openIntent(conv, 900_000 + conv))
            .setFullScreenIntent(openIntent(conv, 800_000 + conv), true)
            .build()
        try { NotificationManagerCompat.from(this).notify(CALL_ID, n) } catch (_: SecurityException) {}
    }
}

fun createChannels(ctx: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    nm.createNotificationChannel(NotificationChannel(MainActivity.CHANNEL_ID, ctx.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
    nm.createNotificationChannel(NotificationChannel(NotifyService.CHANNEL_CALLS, "Gelen aramalar", NotificationManager.IMPORTANCE_HIGH).apply {
        enableVibration(true); vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 600)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
    })
    nm.createNotificationChannel(NotificationChannel(NotifyService.CHANNEL_BG, "Arka plan bağlantısı", NotificationManager.IMPORTANCE_MIN).apply {
        description = "Uygulama kapalıyken mesajları almak için gerekli. Bu bildirimi kanal ayarlarından gizleyebilirsiniz."
        setShowBadge(false)
    })
}

/** Telefon yeniden başlayınca ve uygulama güncellenince servisi yeniden başlatır */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (ctx.getSharedPreferences("nm", Context.MODE_PRIVATE).getBoolean("bg_on", false)) NotifyService.start(ctx)
        }
    }
}
