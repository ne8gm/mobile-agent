package com.ne8gm.mobileagent

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("agent", Context.MODE_PRIVATE)

    var provider: String
        get() = sp.getString("provider", PROVIDER_GEMINI) ?: PROVIDER_GEMINI
        set(v) = sp.edit().putString("provider", v).apply()

    var apiKey: String
        get() = sp.getString("apiKey", "") ?: ""
        set(v) = sp.edit().putString("apiKey", v.trim()).apply()

    var model: String
        get() = sp.getString("model", "")?.takeIf { it.isNotBlank() }
            ?: if (provider == PROVIDER_OPENAI) DEFAULT_OPENAI_MODEL else DEFAULT_GEMINI_MODEL
        set(v) = sp.edit().putString("model", v.trim()).apply()

    var baseUrl: String
        get() = sp.getString("baseUrl", "")?.takeIf { it.isNotBlank() } ?: DEFAULT_OPENAI_BASE
        set(v) = sp.edit().putString("baseUrl", v.trim()).apply()

    var vision: Boolean
        get() = sp.getBoolean("vision", true)
        set(v) = sp.edit().putBoolean("vision", v).apply()

    var speak: Boolean
        get() = sp.getBoolean("speak", true)
        set(v) = sp.edit().putBoolean("speak", v).apply()

    var maxSteps: Int
        get() = sp.getInt("maxSteps", 30)
        set(v) = sp.edit().putInt("maxSteps", v).apply()

    companion object {
        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_OPENAI = "openai"
        const val DEFAULT_GEMINI_MODEL = "gemini-flash-latest"
        const val DEFAULT_OPENAI_MODEL = "gpt-4o"
        const val DEFAULT_OPENAI_BASE = "https://api.openai.com/v1"
    }
}
