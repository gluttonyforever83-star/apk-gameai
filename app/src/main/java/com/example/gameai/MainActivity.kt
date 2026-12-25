package com.example.gameai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.*

class MainActivity : Activity() {
    private lateinit var cfg: ApiConfigManager
    private lateinit var url: EditText
    private lateinit var key: EditText
    private lateinit var model: EditText
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = ApiConfigManager(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 48) }
        fun add(v: View) = box.addView(v)
        fun label(s: String) = add(TextView(this).apply { text = s })
        fun field(s: String, type: Int = InputType.TYPE_TEXT_VARIATION_URI): EditText {
            label(s)
            return EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or type; add(this) }
        }
        fun button(s: String, action: () -> Unit) =
            add(Button(this).apply { text = s; setOnClickListener { action() } })

        label("Пресет")
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, cfg.presets.map { it.name })
        add(spinner)
        url = field("Base URL")
        key = field("API Key", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        model = field("Model Name")
        fun load() { url.setText(cfg.baseUrl); key.setText(cfg.apiKey); model.setText(cfg.model) }
        load()
        spinner.setSelection(cfg.preset)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos == cfg.preset) return
                save(); cfg.preset = pos; load()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        add(Switch(this).apply {
            fun title(v: Boolean) = if (v) "Vision Скриншот (мультимодальные)" else "OCR Текст (текстовые модели)"
            isChecked = cfg.vision; text = title(isChecked)
            setOnCheckedChangeListener { _, v -> cfg.vision = v; text = title(v) }
        })
        status = TextView(this).apply { setPadding(0, 24, 0, 24) }
        add(status)
        button("Поверх других окон") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        button("Специальные возможности") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        button("Микрофон и уведомления") {
            val p = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(p.toTypedArray(), 2)
        }
        button("Захват экрана") {
            val m = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(m.createScreenCaptureIntent(), 1)
        }
        button("Запустить оверлей") { start() }
        setContentView(ScrollView(this).apply { addView(box) })
    }

    private fun save() = cfg.save(url.text.toString(), key.text.toString(), model.text.toString())

    private fun start() {
        save()
        val data = projectionData
        if (!Settings.canDrawOverlays(this) || (data == null && !FloatingOverlayService.running)) {
            Toast.makeText(this, "Нужны оверлей и захват экрана", Toast.LENGTH_LONG).show()
            return
        }
        val i = Intent(this, FloatingOverlayService::class.java)
        if (data != null) i.putExtra("data", data)
        startForegroundService(i)
        projectionData = null // согласие одноразовое
        moveTaskToBack(true)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) projectionData = data
        refresh()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) = refresh()
    override fun onResume() { super.onResume(); refresh() }
    override fun onPause() { save(); super.onPause() }

    private fun refresh() {
        fun mark(b: Boolean) = if (b) "✅ выдано" else "❌ не выдано"
        val services = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        status.text = "Оверлей: ${mark(Settings.canDrawOverlays(this))}\n" +
            "Спец. возможности: ${mark(services.contains("$packageName/"))}\n" +
            "Захват экрана: ${mark(projectionData != null || FloatingOverlayService.running)}\n" +
            "Микрофон: ${mark(mic)}"
    }

    companion object { private var projectionData: Intent? = null }
}
