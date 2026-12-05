package com.subtitlevoice.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.googlecode.tesseract.android.TessBaseAPI
import java.util.Locale

/** Читает область экрана (MediaProjection), распознаёт текст (Tesseract), при необходимости переводит (ML Kit) и озвучивает (TextToSpeech). */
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
    @Volatile private var paused = false
    @Volatile private var picking = false
    private var cand = ""
    private var candCount = 0
    private var last = ""
    private var ttsLang = "ru"
    private var sw = 0
    private var sh = 0
    private lateinit var wm: WindowManager
    private lateinit var prefs: SharedPreferences
    private var panel: LinearLayout? = null
    private var picker: PickerView? = null
    private var trView: TextView? = null
    private var dot: StatusDot? = null
    @Volatile private var curBox: Rect? = null
    @Volatile private var curLineH = 0
    private var trText = ""
    private var emptyCount = 0
    private var uttN = 0

    private fun toast(t: String) = main.post { Toast.makeText(applicationContext, t, Toast.LENGTH_LONG).show() }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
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
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        val ocr = LANGS.firstOrNull { it.code == prefs.getString("ocr", "en") } ?: LANGS[11]
        ttsLang = prefs.getString("tts", "ru") ?: "ru"
        val wantTr = prefs.getBoolean("translate", true) && ocr.code != ttsLang
        val speakCode = if (wantTr || prefs.getBoolean("translate", true)) ttsLang else ocr.code
        val also = prefs.getBoolean("ocr2", false) && ocr.tess != "eng"
        val tessLang = if (also) ocr.tess + "+eng" else ocr.tess
        val (w, h) = realSize(this); sw = w; sh = h
        running = true
        thread = HandlerThread("ocr").also { it.start() }
        worker = Handler(thread!!.looper)

        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val t = tts
                val tag = LANGS.firstOrNull { it.code == speakCode }?.tag ?: speakCode
                val r = t?.setLanguage(Locale.forLanguageTag(tag))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
                    toast(getString(R.string.tts_missing, speakCode))
                val vn = prefs.getString("voice", "") ?: ""
                if (vn.isNotEmpty() && t != null) {
                    val vo = t.voices?.firstOrNull { it.name == vn }
                    if (vo != null) t.setVoice(vo)
                }
                t?.setSpeechRate(prefs.getInt("rate", 100) / 100f)
                t?.setPitch(prefs.getInt("pitch", 100) / 100f)
                t?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { if (id == "sv$uttN") main.post { highlight(-1, -1) } }
                    @Deprecated("Deprecated in Java") override fun onError(id: String?) {}
                    override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                        if (id == "sv$uttN") main.post { highlight(start, end) }
                    }
                })
                ttsReady = true
            } else toast(getString(R.string.tts_fail))
        }
        if (wantTr) setupTranslator(ocr.code, ttsLang)
        main.post { addPanel() }

        worker!!.post {
            try {
                if (!downloadTess(this, ocr.tess) || (also && !downloadTess(this, "eng"))) {
                    toast(getString(R.string.data_fail)); main.post { stopSelf() }; return@post
                }
                val api = TessBaseAPI()
                if (!api.init(filesDir.absolutePath, tessLang)) { toast(getString(R.string.ocr_fail)); main.post { stopSelf() }; return@post }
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
        nm.createNotificationChannel(NotificationChannel("sv", getString(R.string.app_title), NotificationManager.IMPORTANCE_LOW))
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

    private fun startProjection(code: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopSelf() } }
        }, main)
        projection = mp
        val r = ImageReader.newInstance(sw, sh, PixelFormat.RGBA_8888, 2)
        reader = r
        display = mp.createVirtualDisplay("sv", sw, sh, resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
    }

    private fun loop() {
        if (!running) return
        try { tick() } catch (e: Exception) { /* пропускаем кадр */ }
        worker?.postDelayed({ loop() }, prefs.getInt("interval", 700).toLong().coerceIn(200, 3000))
    }

    /** Область субтитров в пикселях экрана: нарисованный прямоугольник или полоса по ползункам. */
    private fun region(): Rect {
        val rl = prefs.getInt("rl", -1); val rt = prefs.getInt("rt", -1)
        val rr = prefs.getInt("rr", -1); val rb = prefs.getInt("rb", -1)
        val r = if (rr > rl && rb > rt && rl >= 0 && rt >= 0) Rect(rl, rt, rr, rb) else {
            val top = prefs.getInt("top", 70); val hp = prefs.getInt("h", 25)
            Rect(0, sh * top / 100, sw, sh * (top + hp).coerceAtMost(100) / 100)
        }
        r.left = r.left.coerceIn(0, sw - 4); r.top = r.top.coerceIn(0, sh - 4)
        r.right = r.right.coerceIn(r.left + 4, sw); r.bottom = r.bottom.coerceIn(r.top + 4, sh)
        return r
    }

    private fun tick() {
        if (paused || picking) return
        // перевод закрывает оригинал: на долю секунды делаем его прозрачным, чтобы увидеть, что под ним
        val ov = trView
        val covering = ov != null && ov.visibility == View.VISIBLE && ov.alpha > 0.5f
        if (covering) { main.post { ov?.alpha = 0f }; try { Thread.sleep(140) } catch (_: Exception) {} }
        val img = reader?.acquireLatestImage()
        if (img == null) { if (covering) main.post { ov?.alpha = 1f }; return }
        var rx = 0; var ry = 0
        val bmp: Bitmap
        try {
            val pl = img.planes[0]
            val pad = pl.rowStride - pl.pixelStride * img.width
            val full = Bitmap.createBitmap(img.width + pad / pl.pixelStride, img.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(pl.buffer)
            val r = region()
            val x = r.left.coerceIn(0, img.width - 4); val y = r.top.coerceIn(0, img.height - 4)
            rx = x; ry = y
            bmp = Bitmap.createBitmap(full, x, y, r.width().coerceAtMost(img.width - x), r.height().coerceAtMost(img.height - y))
        } finally { img.close(); if (covering) main.post { ov?.alpha = 1f } }
        val api = tess ?: return
        api.setImage(bmp)
        val text = (api.getUTF8Text() ?: "").replace(Regex("\\s+"), " ").trim()
        if (text.length < 3 || text.count { it.isLetter() } * 2 < text.length) {
            cand = ""; candCount = 0
            if (++emptyCount >= 2) { emptyCount = 0; last = ""; main.post { hideOverlay() } }
            return
        }
        emptyCount = 0
        val sim = prefs.getInt("sim", 80) / 100.0
        if (dice(text, last) > sim) return
        if (dice(text, cand) > 0.8) candCount++ else { cand = text; candCount = 1 }
        if (candCount >= prefs.getInt("stable", 2)) {
            last = text; cand = ""; candCount = 0
            if (prefs.getBoolean("ovtr", true)) textBox(api, rx, ry)
            say(text)
        }
    }

    /** Рамка распознанных строк (в координатах экрана) и средняя высота строки: сюда ляжет перевод. */
    private fun textBox(api: TessBaseAPI, ox: Int, oy: Int) {
        try {
            val it = api.resultIterator ?: return
            var u: Rect? = null; var n = 0; var hs = 0
            it.begin()
            do {
                val r = it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                val conf = it.confidence(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                if (r != null && conf >= 40 && r.width() > 8 && r.height() > 8) {
                    val rr = Rect(r.left + ox, r.top + oy, r.right + ox, r.bottom + oy)
                    if (u == null) u = rr else u.union(rr)
                    n++; hs += r.height()
                }
            } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE))
            it.delete()
            curBox = u; curLineH = if (n > 0) hs / n else 0
        } catch (_: Exception) { curBox = null }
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
            t.translate(text).addOnSuccessListener { done(text, it) }.addOnFailureListener { done(text, text) }
        } else done(text, text)
    }

    private fun done(orig: String, out: String) {
        LogStore.add(if (orig == out) orig else "$orig\n→ $out")
        dot?.flash()
        if (prefs.getBoolean("ovtr", true) && orig != out) showTranslation(out)
        speak(out)
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        val b = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, prefs.getInt("vol", 100) / 100f) }
        val mode = if (prefs.getBoolean("interrupt", true)) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        uttN++
        tts?.speak(text, mode, b, "sv$uttN")
    }

    // ---- перевод на экране: чёрная плашка поверх оригинала, белый текст, жёлтое озвучиваемое слово ----
    private fun overlayType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun showTranslation(text: String) {
        val box = curBox
        val lineH = curLineH
        main.post {
            try {
                val r = region()
                trText = text
                var v = trView
                if (v == null) {
                    v = TextView(this).apply {
                        setTextColor(Color.WHITE); setBackgroundColor(Color.BLACK)
                        typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                    }
                    val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
                    lp.gravity = Gravity.TOP or Gravity.START
                    wm.addView(v, lp); trView = v
                }
                val pad = dp(6)
                val b = box ?: Rect(r.left, r.top, r.right, r.bottom)
                // размер шрифта: как у оригинала (высота строки) x настройка
                val pct = prefs.getInt("ovfont", 100).coerceIn(30, 400) / 100f
                val base = if (lineH > 0) lineH * 0.8f else dp(18).toFloat()
                v.setTextSize(TypedValue.COMPLEX_UNIT_PX, (base * pct).coerceAtLeast(dp(8).toFloat()))
                v.setPadding(pad, pad, pad, pad)
                val w = (b.width() * 1.25f + 2 * pad).toInt().coerceIn(dp(120), r.width().coerceAtLeast(dp(120)))
                val lp = v.layoutParams as WindowManager.LayoutParams
                lp.width = w
                lp.x = (b.centerX() - w / 2).coerceIn(0, (sw - w).coerceAtLeast(0))
                lp.y = (b.top - pad).coerceIn(0, (sh - dp(24)).coerceAtLeast(0))
                v.minHeight = b.height() + 2 * pad
                v.maxWidth = w
                v.text = text
                v.alpha = 1f
                v.visibility = View.VISIBLE
                wm.updateViewLayout(v, lp)
            } catch (e: Exception) { /* нет разрешения «поверх других приложений» */ }
        }
    }

    /** Жёлтым подсвечивается слово, которое сейчас произносит синтезатор. */
    private fun highlight(start: Int, end: Int) {
        val v = trView ?: return
        if (trText.isEmpty()) return
        if (start < 0 || end <= start || end > trText.length || !prefs.getBoolean("ovhl", true)) {
            v.text = trText; return
        }
        val sp = SpannableString(trText)
        sp.setSpan(ForegroundColorSpan(Color.rgb(255, 214, 0)), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        v.text = sp
    }

    private fun hideOverlay() { trView?.visibility = View.GONE; trText = "" }

    // ---- плавающая панель: пауза, выбор области, стоп ----
    private fun addPanel() {
        try { dot = StatusDot(this, wm, main).also { it.show() } } catch (_: Exception) {}
        try {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.argb(190, 20, 20, 20)) }
            fun btn(t: String, f: (TextView) -> Unit) = TextView(this).apply {
                text = t; textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setPadding(dp(10), dp(8), dp(10), dp(8)); setOnClickListener { f(this) }
            }
            val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
            lp.gravity = Gravity.TOP or Gravity.START; lp.x = sw - dp(56); lp.y = sh / 4
            val handle = TextView(this).apply { text = "⠿"; textSize = 20f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER; setPadding(dp(10), dp(4), dp(10), dp(4)) }
            var dx = 0f; var dy = 0f; var sx = 0; var sy = 0
            handle.setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = lp.x; sy = lp.y }
                    MotionEvent.ACTION_MOVE -> { lp.x = sx + (e.rawX - dx).toInt(); lp.y = sy + (e.rawY - dy).toInt(); try { wm.updateViewLayout(col, lp) } catch (_: Exception) {} }
                }
                true
            }
            col.addView(handle)
            col.addView(btn("⏸") { b ->
                paused = !paused
                dot?.setBase(if (paused) DOT_ORANGE else DOT_GREEN)
                b.text = if (paused) "▶" else "⏸"
                if (paused) tts?.stop()
                toast(getString(if (paused) R.string.paused_msg else R.string.resumed_msg))
            })
            col.addView(btn("⛶") { startPicker() })
            col.addView(btn("✕") { stopSelf() })
            wm.addView(col, lp); panel = col
        } catch (e: Exception) { toast(getString(R.string.overlay_perm)) }
    }

    private fun startPicker() {
        if (picker != null) return
        picking = true
        panel?.visibility = View.GONE
        trView?.visibility = View.GONE
        val pv = PickerView(this, getString(R.string.region_pick_hint)) { rect ->
            if (rect != null) {
                prefs.edit().putInt("rl", rect.left).putInt("rt", rect.top).putInt("rr", rect.right).putInt("rb", rect.bottom).apply()
                last = ""; cand = ""
                toast(getString(R.string.region_done))
            }
            try { picker?.let { wm.removeView(it) } } catch (_: Exception) {}
            picker = null; picking = false
            panel?.visibility = View.VISIBLE
        }
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        try { wm.addView(pv, lp); picker = pv } catch (e: Exception) { picking = false; panel?.visibility = View.VISIBLE }
    }

    override fun onDestroy() {
        running = false
        if (::wm.isInitialized) {
            try { panel?.let { wm.removeView(it) } } catch (_: Exception) {}
            try { picker?.let { wm.removeView(it) } } catch (_: Exception) {}
            try { trView?.let { wm.removeView(it) } } catch (_: Exception) {}
            dot?.remove()
        }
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

/** Затемнённый экран: пользователь проводит прямоугольник по области субтитров. */
class PickerView(ctx: Context, private val hint: String, private val onDone: (Rect?) -> Unit) : View(ctx) {
    private var x0 = 0f; private var y0 = 0f; private var x1 = 0f; private var y1 = 0f
    private var drawing = false
    private val dim = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private val clear = Paint().apply { color = Color.argb(60, 255, 255, 255) }
    private val stroke = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.rgb(255, 225, 77) }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 48f; textAlign = Paint.Align.CENTER }

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
        if (drawing) {
            val l = minOf(x0, x1); val t = minOf(y0, y1); val r = maxOf(x0, x1); val b = maxOf(y0, y1)
            c.drawRect(l, t, r, b, clear); c.drawRect(l, t, r, b, stroke)
        } else c.drawText(hint, width / 2f, height / 2f, tp)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; x1 = e.x; y1 = e.y; drawing = true; invalidate() }
            MotionEvent.ACTION_MOVE -> { x1 = e.x; y1 = e.y; invalidate() }
            MotionEvent.ACTION_UP -> {
                x1 = e.x; y1 = e.y; drawing = false
                val r = Rect(minOf(x0, x1).toInt(), minOf(y0, y1).toInt(), maxOf(x0, x1).toInt(), maxOf(y0, y1).toInt())
                onDone(if (r.width() > 40 && r.height() > 20) r else null)
            }
        }
        return true
    }
}
