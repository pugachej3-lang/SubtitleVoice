package com.subtitlevoice.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Читает экран через MediaProjection, распознаёт текст (Tesseract), при необходимости переводит (ML Kit) и озвучивает (TextToSpeech). */
class SubtitleService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var tess: TessBaseAPI? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var translator: Translator? = null
    private var translatorReady = false
    @Volatile private var running = false
    private var cand = ""
    private var last = ""
    private var top = 70
    private var hPct = 25
    private var ttsLang = "ru"

    private fun toast(t: String) = main.post { Toast.makeText(applicationContext, t, Toast.LENGTH_LONG).show() }

    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(wrapUi(newBase)) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        startFg()
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra("data", Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val p = getSharedPreferences("cfg", MODE_PRIVATE)
        val ocr = LANGS.firstOrNull { it.code == p.getString("ocr", "en") } ?: LANGS[1]
        ttsLang = p.getString("tts", "ru") ?: "ru"
        top = p.getInt("top", 70); hPct = p.getInt("h", 25)
        val wantTr = p.getBoolean("translate", true) && ocr.code != ttsLang
        running = true
        thread = HandlerThread("ocr").also { it.start() }
        worker = Handler(thread!!.looper)

        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale.forLanguageTag(LANGS.firstOrNull { it.code == ttsLang }?.tag ?: ttsLang))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
                    toast(getString(R.string.tts_missing, ttsLang))
                ttsReady = true
            } else toast(getString(R.string.tts_fail))
        }
        if (wantTr) setupTranslator(ocr.code, ttsLang)

        worker!!.post {
            try {
                if (!ensureData(ocr.tess)) { toast(getString(R.string.data_fail)); main.post { stopSelf() }; return@post }
                val api = TessBaseAPI()
                if (!api.init(filesDir.absolutePath, ocr.tess)) { toast(getString(R.string.ocr_fail)); main.post { stopSelf() }; return@post }
                api.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
                tess = api
                startProjection(code, data)
                toast(getString(R.string.running))
                loop()
            } catch (e: Exception) {
                toast(getString(R.string.err, e.message ?: "")); main.post { stopSelf() }
            }
        }
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("sv", getString(R.string.app_title), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, SubtitleService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, "sv")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .addAction(0, getString(R.string.notif_stop), stop).setOngoing(true).build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        ServiceCompat.startForeground(this, 1, n, type)
    }

    private fun setupTranslator(src: String, dst: String) {
        val s = TranslateLanguage.fromLanguageTag(src); val d = TranslateLanguage.fromLanguageTag(dst)
        if (s == null || d == null) { toast(getString(R.string.tr_unsupported)); return }
        val t = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(s).setTargetLanguage(d).build())
        translator = t
        toast(getString(R.string.tr_loading))
        t.downloadModelIfNeeded().addOnSuccessListener { translatorReady = true; toast(getString(R.string.tr_ready)) }
            .addOnFailureListener { toast(getString(R.string.tr_fail)) }
    }

    private fun ensureData(tessCode: String): Boolean {
        val dir = File(filesDir, "tessdata"); dir.mkdirs()
        val f = File(dir, "$tessCode.traineddata")
        if (f.exists() && f.length() > 100_000) return true
        toast(getString(R.string.loading_data))
        return try {
            val c = URL("https://github.com/tesseract-ocr/tessdata_fast/raw/main/$tessCode.traineddata").openConnection() as HttpURLConnection
            c.connectTimeout = 20000; c.readTimeout = 60000; c.instanceFollowRedirects = true
            val tmp = File(dir, "$tessCode.tmp")
            c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            tmp.renameTo(f) && f.length() > 100_000
        } catch (e: Exception) { false }
    }

    private fun startProjection(code: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopSelf() } }
        }, main)
        projection = mp
        val dm = resources.displayMetrics
        val (w, h) = realSize(this)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        display = mp.createVirtualDisplay("sv", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
    }

    private fun loop() {
        if (!running) return
        try { tick() } catch (e: Exception) { /* пропускаем кадр */ }
        worker?.postDelayed({ loop() }, 700)
    }

    private fun tick() {
        val img = reader?.acquireLatestImage() ?: return
        val bmp: Bitmap
        try {
            val pl = img.planes[0]
            val pad = pl.rowStride - pl.pixelStride * img.width
            val full = Bitmap.createBitmap(img.width + pad / pl.pixelStride, img.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(pl.buffer)
            val y0 = (img.height * top / 100).coerceIn(0, img.height - 2)
            val hh = (img.height * hPct / 100).coerceIn(2, img.height - y0)
            bmp = Bitmap.createBitmap(full, 0, y0, img.width, hh)
        } finally { img.close() }
        val api = tess ?: return
        api.setImage(bmp)
        val text = (api.getUTF8Text() ?: "").replace(Regex("\\s+"), " ").trim()
        if (text.length < 3 || text.count { it.isLetter() } * 2 < text.length) { cand = ""; return }
        if (dice(text, last) > 0.8) return
        if (dice(text, cand) > 0.8) { last = text; cand = ""; say(text) } else cand = text
    }

    private fun dice(a: String, b: String): Double {
        if (a.length < 2 || b.length < 2) return if (a == b) 1.0 else 0.0
        val x = a.lowercase().windowed(2).groupingBy { it }.eachCount()
        val y = b.lowercase().windowed(2).groupingBy { it }.eachCount()
        var common = 0
        for ((k, v) in x) common += minOf(v, y[k] ?: 0)
        return 2.0 * common / (a.length - 1 + b.length - 1)
    }

    private fun say(text: String) {
        val t = translator
        if (t != null && translatorReady) {
            t.translate(text).addOnSuccessListener { speak(it) }.addOnFailureListener { speak(text) }
        } else speak(text)
    }

    private fun speak(text: String) {
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sv")
    }

    override fun onDestroy() {
        running = false
        try { display?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { tess?.recycle() } catch (_: Exception) {}
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        try { translator?.close() } catch (_: Exception) {}
        thread?.quitSafely()
        super.onDestroy()
    }
}
