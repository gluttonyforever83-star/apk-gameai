package com.example.gameai

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.*
import android.widget.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

class FloatingOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Mutex()
    private val history = mutableListOf<Pair<String, String>>()
    private lateinit var wm: WindowManager
    private lateinit var cfg: ApiConfigManager
    private lateinit var llm: UniversalLlmClient
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var root: FrameLayout
    private lateinit var bubble: TextView
    private lateinit var panel: LinearLayout
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var auto: Switch
    private var projection: MediaProjection? = null
    private var capture: ScreenCaptureManager? = null
    private var recognizer: SpeechRecognizer? = null
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra("data")
        if (data == null) { if (!running) stopSelf(); return START_NOT_STICKY }
        foreground()
        capture?.release(); projection?.stop()
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)
        if (p == null) { stopSelf(); return START_NOT_STICKY }
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { if (projection === p) stopSelf() }
        }, Handler(Looper.getMainLooper()))
        projection = p
        capture = ScreenCaptureManager(this, p).also { it.resize() }
        if (!running) { buildOverlay(); running = true }
        return START_NOT_STICKY
    }

    private fun foreground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("ai", "Game AI", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0,
            Intent(this, javaClass).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "ai").setContentTitle("Game AI работает")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(Notification.Action.Builder(null, "Остановить", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 29) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (Build.VERSION.SDK_INT >= 30 &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(1, n, type)
        } else startForeground(1, n)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildOverlay() {
        wm = getSystemService(WindowManager::class.java)
        cfg = ApiConfigManager(this)
        llm = UniversalLlmClient(cfg)
        val ui = ContextThemeWrapper(this, android.R.style.Theme_Material)
        root = FrameLayout(ui)
        lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.y = 200

        bubble = TextView(ui).apply {
            text = "🤖"; textSize = 30f; setPadding(20, 12, 20, 12); setBackgroundColor(0xAA222222.toInt())
        }
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        bubble.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.rawX - sx) + abs(e.rawY - sy) > 16) moved = true
                    if (moved) {
                        lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                        wm.updateViewLayout(root, lp)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) expand(true)
            }
            true
        }

        panel = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xDD111111.toInt())
            setPadding(16, 8, 16, 8); visibility = View.GONE
        }
        fun row() = LinearLayout(ui).also { panel.addView(it) }
        fun button(to: LinearLayout, s: String, action: (Button) -> Unit) = Button(ui).also { b ->
            b.text = s; b.setOnClickListener { action(b) }
            to.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val top = row()
        button(top, cfg.presets[cfg.preset].name) { b ->
            cfg.preset = (cfg.preset + 1) % cfg.presets.size
            b.text = cfg.presets[cfg.preset].name
        }
        button(top, "Свернуть") { expand(false) }
        button(top, "Выход") { stopSelf() }
        log = TextView(ui).apply { setTextColor(Color.WHITE) }
        scroll = ScrollView(ui).apply { addView(log) }
        val dp = resources.displayMetrics.density
        panel.addView(scroll, LinearLayout.LayoutParams(-1, (110 * dp).toInt()))
        input = EditText(ui).apply { hint = "Сообщение"; maxLines = 2 }
        panel.addView(input)
        val actions = row()
        button(actions, "Отправить") {
            val t = input.text.toString().trim()
            if (t.isNotEmpty()) { input.setText(""); run(t, true, act = Regex("(?i)нажм|тапн|кликн|свайп|click|tap|swipe").containsMatchIn(t)) }
        }
        button(actions, "🎤") { listen() }
        button(actions, "Считать экран") {
            run(input.text.toString().ifBlank { "Опиши, что на экране. Действий не выполняй." }, true, act = false)
        }
        auto = Switch(ui).apply {
            text = "Авто-фарм (каждые 8 сек)"; setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, on -> toggleAuto(on) }
        }
        panel.addView(auto)
        root.addView(bubble)
        root.addView(panel, FrameLayout.LayoutParams((320 * dp).toInt(), -2))
        wm.addView(root, lp)
    }

    private fun expand(open: Boolean) {
        panel.visibility = if (open) View.VISIBLE else View.GONE
        bubble.visibility = if (open) View.GONE else View.VISIBLE
        lp.flags = if (open) WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        wm.updateViewLayout(root, lp)
    }

    /** Прячет оверлей, чтобы он не попал в кадр и не перехватил жест. */
    private suspend fun <T> hidden(block: suspend () -> T): T {
        val flags = lp.flags
        lp.alpha = 0f
        lp.flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        wm.updateViewLayout(root, lp)
        try {
            delay(300)
            return block()
        } finally {
            if (root.isAttachedToWindow) {
                lp.alpha = 1f; lp.flags = flags; wm.updateViewLayout(root, lp)
            }
        }
    }

    private fun say(s: String) {
        log.append("$s\n\n")
        if (log.length() > 6000) log.text = log.text.takeLast(4000)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun run(prompt: String, screen: Boolean, act: Boolean = true) {
        say("Вы: $prompt")
        scope.launch { step(prompt, screen, act) }
    }

    private suspend fun step(prompt: String, screen: Boolean, act: Boolean): Boolean = lock.withLock {
        try {
            val cap = capture ?: error("Нет захвата экрана")
            cap.resize()
            // Обычный чат тоже видит экран, но действует только по явной просьбе в сообщении
            val frame = hidden { cap.capture(cfg.vision) }
            val r = llm.ask(prompt, frame, history)
            history += "user" to prompt
            history += "assistant" to r.reply
            while (history.size > 6) history.removeAt(0)
            say("ИИ: ${r.reply} [${r.action}]")
            // Если авто-фарм выключили, пока ждали ответ, ничего не нажимаем
            if (act && r.action != "wait") {
                val clicker = GameClickerService.instance ?: error("Включите Специальные возможности")
                val k = frame.scale
                fun sx(v: Int) = v.coerceIn(0, frame.w - 1) * k
                fun sy(v: Int) = v.coerceIn(0, frame.h - 1) * k
                currentCoroutineContext().ensureActive()
                hidden {
                    when (r.action) {
                        "click" -> clicker.click(sx(r.x), sy(r.y))
                        "swipe" -> clicker.swipe(sx(r.x), sy(r.y), sx(r.endX), sy(r.endY))
                        else -> false
                    }
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say("Ошибка: ${e.message}")
            false
        }
    }

    private fun toggleAuto(on: Boolean) {
        loop?.cancel(); loop = null
        bubble.text = if (on) "⚡" else "🤖"
        if (!on) return
        val goal = input.text.toString().ifBlank { "Фарми ресурсы в этой игре: выбери одно полезное действие." }
        input.setText("")
        expand(false)
        loop = scope.launch {
            var errors = 0
            while (isActive) {
                errors = if (step(goal, true, true)) 0 else errors + 1
                if (errors >= 3) { auto.isChecked = false; break }
                delay(8000)
            }
        }
    }

    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !SpeechRecognizer.isRecognitionAvailable(this)) {
            say("Голосовой ввод недоступен: проверьте разрешение микрофона"); return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(b: Bundle?) {
                    input.setText(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "")
                }
                override fun onError(error: Int) = say("Ошибка распознавания: $error")
                override fun onReadyForSpeech(p: Bundle?) = say("Говорите…")
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {}
                override fun onEvent(t: Int, b: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        capture?.resize()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        recognizer?.destroy()
        if (::root.isInitialized && root.isAttachedToWindow) wm.removeView(root)
        capture?.release()
        projection?.also { projection = null; it.stop() }
        super.onDestroy()
    }

    companion object { var running = false }
}
