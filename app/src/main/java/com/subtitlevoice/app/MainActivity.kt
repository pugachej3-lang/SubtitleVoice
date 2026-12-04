package com.subtitlevoice.app

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }
    private lateinit var ocrSp: Spinner
    private lateinit var ttsSp: Spinner
    private lateinit var voiceSp: Spinner
    private lateinit var trCb: CheckBox
    private lateinit var topSb: SeekBar
    private lateinit var hSb: SeekBar
    private lateinit var regionTv: TextView
    private var mode = "sub"
    private var tts: TextToSpeech? = null
    private var voiceNames: List<String> = emptyList()
    private var refreshing = false

    private val projLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) {
            val cls = if (mode == "ocr") OverlayOcrService::class.java else SubtitleService::class.java
            val i = Intent(this, cls).putExtra("code", r.resultCode).putExtra("data", data)
            ContextCompat.startForegroundService(this, i)
            Toast.makeText(this, getString(if (mode == "ocr") R.string.ov_ready else R.string.started_hint), Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, getString(R.string.perm_denied), Toast.LENGTH_LONG).show()
        }
    }
    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { startCapture() }

    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(wrapUi(newBase)) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val cPrimary = Color.rgb(43, 108, 255)
    private val cGreen = Color.rgb(31, 164, 99)
    private val cRed = Color.rgb(229, 72, 77)
    private val cPurple = Color.rgb(122, 79, 224)
    private val cGrey = Color.rgb(91, 100, 117)
    private val cText = Color.rgb(27, 31, 42)
    private val cHint = Color.rgb(107, 115, 133)

    private fun rounded(color: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun lp(top: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun card(root: LinearLayout, title: String): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 16, Color.rgb(225, 229, 238))
            setPadding(dp(16), dp(14), dp(16), dp(16))
            elevation = dp(2).toFloat()
        }
        c.addView(TextView(this).apply { text = title; textSize = 18f; setTypeface(null, Typeface.BOLD); setTextColor(cPrimary); setPadding(0, 0, 0, dp(4)) })
        root.addView(c, lp(12))
        return c
    }

    private fun hint(box: LinearLayout, t: String) {
        box.addView(TextView(this).apply { text = t; textSize = 13f; setTextColor(cHint); setPadding(0, dp(2), 0, dp(6)) })
    }

    private fun label(t: String) = TextView(this).apply {
        text = t; textSize = 15f; setTypeface(null, Typeface.BOLD); setTextColor(cText)
        setPadding(0, dp(10), 0, dp(4))
    }

    private fun bigButton(box: LinearLayout, text: String, color: Int, hintText: String?, onClick: () -> Unit) {
        val b = Button(this).apply {
            this.text = text; isAllCaps = false; setTextColor(Color.WHITE); textSize = 16f
            setTypeface(null, Typeface.BOLD); minHeight = dp(56); minimumHeight = dp(56)
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(70, 255, 255, 255)), rounded(color, 14), null)
            stateListAnimator = null
            setOnClickListener { onClick() }
        }
        box.addView(b, lp(8))
        if (hintText != null) hint(box, hintText)
    }

    private fun langSpinner(selected: String): Spinner {
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, LANGS.map { it.name })
        sp.setSelection(LANGS.indexOfFirst { it.code == selected }.coerceAtLeast(0))
        return sp
    }

    private fun onSelected(sp: Spinner, f: (Int) -> Unit) {
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { f(pos) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    /** Ползунок с подписью и пояснением; значение сразу сохраняется в настройках. */
    private fun seek(box: LinearLayout, labelRes: Int, key: String, min: Int, max: Int, def: Int, step: Int, hintRes: Int?) {
        val tv = TextView(this).apply { textSize = 15f; setTextColor(cText); setTypeface(null, Typeface.BOLD); setPadding(0, dp(10), 0, dp(2)) }
        val sb = SeekBar(this)
        val cur = prefs.getInt(key, def).coerceIn(min, max)
        sb.max = (max - min) / step
        sb.progress = (cur - min) / step
        tv.text = getString(labelRes, cur)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                val v = min + p * step
                tv.text = getString(labelRes, v)
                prefs.edit().putInt(key, v).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        box.addView(tv); box.addView(sb)
        if (hintRes != null) hint(box, getString(hintRes))
    }

    private fun check(box: LinearLayout, textRes: Int, key: String, def: Boolean, hintRes: Int): CheckBox {
        val cb = CheckBox(this).apply { text = getString(textRes); textSize = 15f; setTextColor(cText); isChecked = prefs.getBoolean(key, def) }
        cb.setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(key, v).apply() }
        box.addView(cb)
        hint(box, getString(hintRes))
        return cb
    }

    private fun refreshVoices() {
        val t = tts ?: return
        val lang = LANGS[ttsSp.selectedItemPosition]
        val l = Locale.forLanguageTag(LANGS.first { it.code == lang.code }.tag).language
        val list: List<Voice> = try { (t.voices ?: emptySet()).filter { it.locale.language == l }.sortedBy { it.name } } catch (e: Exception) { emptyList() }
        voiceNames = list.map { it.name }
        refreshing = true
        voiceSp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            listOf(getString(R.string.voice_default)) + list.map { it.name + " (" + it.locale.displayName + ")" })
        val saved = prefs.getString("voice", "") ?: ""
        voiceSp.setSelection(voiceNames.indexOf(saved) + 1)
        refreshing = false
    }

    private fun updateRegionInfo() {
        val rl = prefs.getInt("rl", -1); val rt = prefs.getInt("rt", -1)
        val rr = prefs.getInt("rr", -1); val rb = prefs.getInt("rb", -1)
        if (rr > rl && rb > rt && rl >= 0) {
            regionTv.text = getString(R.string.region_saved, rr - rl, rb - rt, rl, rt)
        } else {
            val top = prefs.getInt("top", 70); val h = prefs.getInt("h", 25)
            regionTv.text = getString(R.string.region_info, top, (top + h).coerceAtMost(100))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(0), dp(14), dp(24)) }

        // шапка с названием и короткой инструкцией
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.rgb(43, 108, 255), Color.rgb(122, 79, 224))).apply {
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat())
            }
            setPadding(dp(20), dp(40), dp(20), dp(22))
        }
        // торговая марка в левом верхнем углу
        banner.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(Color.WHITE, 12)
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52)).apply { bottomMargin = dp(12); gravity = Gravity.START })
        banner.addView(TextView(this).apply { text = "🎧 " + getString(R.string.app_title); textSize = 26f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE) })
        banner.addView(TextView(this).apply { text = getString(R.string.howto); textSize = 14f; setTextColor(Color.argb(235, 255, 255, 255)); setPadding(0, dp(8), 0, 0) })
        root.addView(banner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(-dp(14), 0, -dp(14), 0) })

        // главные действия
        val act = card(root, getString(R.string.sec_actions))
        bigButton(act, "▶  " + getString(R.string.start).removePrefix("▶").trim(), cPrimary, getString(R.string.h_start)) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, getString(R.string.overlay_perm), Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else beginCapture("sub")
        }
        bigButton(act, getString(R.string.btn_ocr), cGreen, getString(R.string.h_ocr)) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, getString(R.string.overlay_perm), Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else beginCapture("ocr")
        }
        bigButton(act, getString(R.string.read_docs), cPurple, getString(R.string.h_docs)) {
            startActivity(Intent(this, ReaderActivity::class.java))
        }
        bigButton(act, getString(R.string.stop), cRed, getString(R.string.h_stop)) {
            startService(Intent(this, SubtitleService::class.java).setAction("STOP"))
            startService(Intent(this, OverlayOcrService::class.java).setAction("STOP"))
        }

        // языки
        val lang = card(root, getString(R.string.sec_lang))
        lang.addView(label(getString(R.string.ui_lang)))
        val uiSp = Spinner(this)
        uiSp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, LANGS.map { it.name })
        uiSp.setSelection(LANGS.indexOfFirst { it.code == uiCode(this) }.coerceAtLeast(0))
        onSelected(uiSp) { pos ->
            if (LANGS[pos].code != uiCode(this)) { prefs.edit().putString("ui", LANGS[pos].code).apply(); recreate() }
        }
        lang.addView(uiSp); hint(lang, getString(R.string.h_ui))
        lang.addView(label(getString(R.string.lang_src)))
        ocrSp = langSpinner(prefs.getString("ocr", "en")!!); lang.addView(ocrSp)
        onSelected(ocrSp) { pos -> prefs.edit().putString("ocr", LANGS[pos].code).apply() }
        hint(lang, getString(R.string.h_src))
        lang.addView(label(getString(R.string.lang_tts)))
        ttsSp = langSpinner(prefs.getString("tts", "ru")!!); lang.addView(ttsSp)
        hint(lang, getString(R.string.h_tts))
        trCb = check(lang, R.string.translate_cb, "translate", true, R.string.h_translate)

        // голос и параметры
        val opt = card(root, getString(R.string.sec_options))
        check(opt, R.string.ocr2_cb, "ocr2", false, R.string.h_ocr2)
        check(opt, R.string.ov_tr_cb, "ovtr", false, R.string.h_ovtr)
        check(opt, R.string.interrupt_cb, "interrupt", true, R.string.h_interrupt)
        opt.addView(label(getString(R.string.sec_voice) + ": " + getString(R.string.voice_lbl).removeSuffix(":")))
        voiceSp = Spinner(this); opt.addView(voiceSp); hint(opt, getString(R.string.h_voice))
        onSelected(voiceSp) { pos ->
            if (!refreshing) prefs.edit().putString("voice", if (pos > 0 && pos - 1 < voiceNames.size) voiceNames[pos - 1] else "").apply()
        }
        onSelected(ttsSp) { pos ->
            prefs.edit().putString("tts", LANGS[pos].code).apply()
            refreshVoices()
        }
        seek(opt, R.string.rate_lbl, "rate", 50, 250, 100, 5, null)
        seek(opt, R.string.pitch_lbl, "pitch", 50, 200, 100, 5, null)
        seek(opt, R.string.vol_lbl, "vol", 10, 100, 100, 5, null)
        tts = TextToSpeech(this) { st -> if (st == TextToSpeech.SUCCESS) runOnUiThread { refreshVoices() } }

        // область и распознавание
        val area = card(root, getString(R.string.sec_area))
        regionTv = TextView(this).apply { textSize = 15f; setTextColor(cText); setTypeface(null, Typeface.BOLD) }
        area.addView(regionTv)
        hint(area, getString(R.string.h_area))
        area.addView(label(getString(R.string.top_lbl)))
        topSb = SeekBar(this).apply { max = 95; progress = prefs.getInt("top", 70) }; area.addView(topSb)
        area.addView(label(getString(R.string.h_lbl)))
        hSb = SeekBar(this).apply { max = 100; progress = prefs.getInt("h", 25) }; area.addView(hSb)
        val upd = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                if (u) prefs.edit().putInt("top", topSb.progress).putInt("h", hSb.progress.coerceAtLeast(5).coerceAtMost(100 - topSb.progress)).apply()
                updateRegionInfo()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        topSb.setOnSeekBarChangeListener(upd); hSb.setOnSeekBarChangeListener(upd); updateRegionInfo()
        bigButton(area, getString(R.string.region_reset), cGrey, null) {
            prefs.edit().putInt("rl", -1).putInt("rt", -1).putInt("rr", -1).putInt("rb", -1).apply(); updateRegionInfo()
        }
        seek(area, R.string.interval_lbl, "interval", 200, 2000, 700, 100, R.string.h_interval)
        seek(area, R.string.stable_lbl, "stable", 1, 4, 2, 1, R.string.h_stable)
        seek(area, R.string.sim_lbl, "sim", 50, 95, 80, 5, R.string.h_sim)

        // журнал, обновление, примечание
        val more = card(root, "📜 ")
        bigButton(more, getString(R.string.journal_btn), cGrey, getString(R.string.h_journal)) {
            val txt = if (LogStore.items.isEmpty()) getString(R.string.journal_empty) else LogStore.items.reversed().joinToString("\n\n")
            AlertDialog.Builder(this).setTitle(getString(R.string.journal_btn)).setMessage(txt)
                .setPositiveButton(getString(R.string.close_btn), null).show()
        }
        val updStatus = TextView(this).apply { textSize = 14f; setTextColor(cPrimary); setTypeface(null, Typeface.BOLD); setPadding(0, dp(4), 0, dp(4)) }
        bigButton(more, getString(R.string.upd_btn), cPrimary, getString(R.string.h_upd)) {
            Thread { Updater.run(applicationContext) { t -> runOnUiThread { updStatus.text = t } } }.start()
        }
        more.addView(updStatus)
        hint(more, getString(R.string.note))

        setContentView(ScrollView(this).apply { setBackgroundColor(Color.rgb(238, 241, 246)); addView(root) })
    }

    private fun beginCapture(m: String) {
        mode = m
        prefs.edit().putString("ocr", LANGS[ocrSp.selectedItemPosition].code)
            .putString("tts", LANGS[ttsSp.selectedItemPosition].code).apply()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else startCapture()
    }

    private fun startCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projLauncher.launch(mpm.createScreenCaptureIntent())
    }

    override fun onResume() { super.onResume(); if (::regionTv.isInitialized) updateRegionInfo() }

    override fun onDestroy() {
        try { tts?.shutdown() } catch (_: Exception) {}
        super.onDestroy()
    }
}
