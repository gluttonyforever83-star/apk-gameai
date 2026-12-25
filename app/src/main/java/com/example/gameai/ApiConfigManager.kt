package com.example.gameai

import android.content.Context

data class Preset(val name: String, val url: String, val model: String)

/** Настройки хранятся отдельно для каждого пресета, чтобы ключ не ушёл чужому провайдеру. */
class ApiConfigManager(context: Context) {
    private val sp = context.getSharedPreferences("api", Context.MODE_PRIVATE)
    val presets = listOf(
        Preset("DeepSeek", "https://api.deepseek.com", "deepseek-flash"),
        Preset("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
        Preset("Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-20b"),
        Preset("Свой API", "http://192.168.1.10:1234/v1", "local-model")
    )
    var preset: Int
        get() = sp.getInt("preset", 0)
        set(v) { sp.edit().putInt("preset", v).apply() }
    var vision: Boolean
        get() = sp.getBoolean("vision", false)
        set(v) { sp.edit().putBoolean("vision", v).apply() }
    val baseUrl get() = sp.getString("url$preset", null) ?: presets[preset].url
    val apiKey get() = sp.getString("key$preset", "") ?: ""
    val model get() = sp.getString("model$preset", null) ?: presets[preset].model

    fun save(url: String, key: String, model: String) {
        sp.edit().putString("url$preset", url.trim()).putString("key$preset", key.trim())
            .putString("model$preset", model.trim()).apply()
    }
}
