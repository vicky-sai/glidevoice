package com.glidevoice.keyboard

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("glidevoice_prefs", Context.MODE_PRIVATE)

    var hapticsEnabled: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit().putBoolean("haptics", v).apply()

    var glideEnabled: Boolean
        get() = sp.getBoolean("glide", true)
        set(v) = sp.edit().putBoolean("glide", v).apply()

    var numberRowEnabled: Boolean
        get() = sp.getBoolean("number_row", false)
        set(v) = sp.edit().putBoolean("number_row", v).apply()

    var autoCapEnabled: Boolean
        get() = sp.getBoolean("auto_cap", true)
        set(v) = sp.edit().putBoolean("auto_cap", v).apply()

    var spellCheckEnabled: Boolean
        get() = sp.getBoolean("spell_check", true)
        set(v) = sp.edit().putBoolean("spell_check", v).apply()

    var doubleSpacePeriod: Boolean
        get() = sp.getBoolean("double_space_period", true)
        set(v) = sp.edit().putBoolean("double_space_period", v).apply()

    /** 4 = full-context beam search (best accuracy), 1 = greedy (fastest). */
    var asrBeam: Int
        get() = sp.getInt("asr_beam", 4)
        set(v) = sp.edit().putInt("asr_beam", v).apply()

    /** Height multiplier: 0.90f (Compact), 1.0f (Normal), 1.14f (Tall — default). */
    var heightScale: Float
        get() = sp.getFloat("height_scale", 1.14f)
        set(v) = sp.edit().putFloat("height_scale", v).apply()

    /** Active voice ASR language code: "en" (English) or "ta" (Tamil). */
    var voiceLang: String
        get() = if (sp.getString("voice_lang", "en") == "ta") "ta" else "en"
        set(v) = sp.edit().putString("voice_lang", if (v == "ta") "ta" else "en").apply()

    /** Incremented whenever the custom dictionary changes so the IME reloads immediately. */
    var customDictVersion: Int
        get() = sp.getInt("custom_dict_version", 0)
        set(v) = sp.edit().putInt("custom_dict_version", v).apply()
}
