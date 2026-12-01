package com.subtitlevoice.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.content.Context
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

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }
    private lateinit var ocrSp: Spinner
    private lateinit var ttsSp: Spinner
    private lateinit var trCb: CheckBox
    private lateinit var topSb: SeekBar
    private lateinit var hSb: SeekBar
    private lateinit var regionTv: TextView
    private var mode = "sub"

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

    private fun label(t: String, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = if (bold) 18f else 15f
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun langSpinner(selected: String): Spinner {
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, LANGS.map { it.name })
        sp.setSelection(LANGS.indexOfFirst { it.code == selected }.coerceAtLeast(0))
        return sp
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(32), dp(16), dp(24)) }
        box.addView(label(getString(R.string.app_title), true).apply { textSize = 24f })
        box.addView(label(getString(R.string.ui_lang)))
        val uiSp = Spinner(this)
        uiSp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, LANGS.map { it.name })
        uiSp.setSelection(LANGS.indexOfFirst { it.code == uiCode(this) }.coerceAtLeast(0))
        uiSp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (LANGS[pos].code != uiCode(this@MainActivity)) {
                    prefs.edit().putString("ui", LANGS[pos].code).apply(); recreate()
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        box.addView(uiSp)

        val readBtn = Button(this).apply { text = getString(R.string.read_docs) }
        readBtn.setOnClickListener { startActivity(Intent(this, ReaderActivity::class.java)) }
        box.addView(readBtn)

        box.addView(label(getString(R.string.section_sub), true))
        box.addView(label(getString(R.string.lang_src)))
        ocrSp = langSpinner(prefs.getString("ocr", "en")!!); box.addView(ocrSp)
        box.addView(label(getString(R.string.lang_tts)))
        ttsSp = langSpinner(prefs.getString("tts", "ru")!!); box.addView(ttsSp)
        trCb = CheckBox(this).apply { text = getString(R.string.translate_cb); isChecked = prefs.getBoolean("translate", true) }
        box.addView(trCb)

        box.addView(label(getString(R.string.region_title)))
        regionTv = TextView(this); box.addView(regionTv)
        box.addView(label(getString(R.string.top_lbl)))
        topSb = SeekBar(this).apply { max = 95; progress = prefs.getInt("top", 70) }; box.addView(topSb)
        box.addView(label(getString(R.string.h_lbl)))
        hSb = SeekBar(this).apply { max = 100; progress = prefs.getInt("h", 25) }; box.addView(hSb)
        val upd = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                val top = topSb.progress; val h = hSb.progress.coerceAtLeast(5).coerceAtMost(100 - top)
                regionTv.text = getString(R.string.region_info, top, top + h)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        topSb.setOnSeekBarChangeListener(upd); hSb.setOnSeekBarChangeListener(upd); upd.onProgressChanged(null, 0, false)

        val start = Button(this).apply { text = getString(R.string.start) }
        start.setOnClickListener {
            prefs.edit().putString("ocr", LANGS[ocrSp.selectedItemPosition].code)
                .putString("tts", LANGS[ttsSp.selectedItemPosition].code)
                .putBoolean("translate", trCb.isChecked)
                .putInt("top", topSb.progress).putInt("h", hSb.progress.coerceAtLeast(5)).apply()
            mode = "sub"
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else startCapture()
        }
        val ocrBtn = Button(this).apply { text = getString(R.string.btn_ocr) }
        ocrBtn.setOnClickListener {
            prefs.edit().putString("ocr", LANGS[ocrSp.selectedItemPosition].code)
                .putString("tts", LANGS[ttsSp.selectedItemPosition].code)
                .putBoolean("translate", trCb.isChecked).apply()
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, getString(R.string.overlay_perm), Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                mode = "ocr"
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                else startCapture()
            }
        }
        val stop = Button(this).apply { text = getString(R.string.stop) }
        stop.setOnClickListener {
            startService(Intent(this, SubtitleService::class.java).setAction("STOP"))
            startService(Intent(this, OverlayOcrService::class.java).setAction("STOP"))
        }
        box.addView(start); box.addView(ocrBtn); box.addView(stop)
        box.addView(label(getString(R.string.note)))
        setContentView(ScrollView(this).apply { addView(box) })
    }

    private fun startCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projLauncher.launch(mpm.createScreenCaptureIntent())
    }
}
