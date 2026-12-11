package com.d5rg.musicplayer.calibration

import android.content.Context
import com.d5rg.musicplayer.model.KeyMode
import com.d5rg.musicplayer.model.TouchEngineMode

class CalibrationStore(context: Context) {

    private val prefs = context.getSharedPreferences("d5rg_music_prefs", Context.MODE_PRIVATE)

    fun loadCalibration(): CalibrationProfile {
        val d = CalibrationProfile.S25_PLUS_DEFAULT
        return CalibrationProfile(
            low1X = prefs.getFloat("cal_low1_x", d.low1X),
            low1Y = prefs.getFloat("cal_low1_y", d.low1Y),
            high7X = prefs.getFloat("cal_high7_x", d.high7X),
            high7Y = prefs.getFloat("cal_high7_y", d.high7Y),
            blackOffsetRatio = prefs.getFloat("cal_black_ratio", d.blackOffsetRatio),
            keyMode = KeyMode.entries.getOrElse(prefs.getInt("cal_key_mode", 0)) { KeyMode.KEYS_36 }
        )
    }

    fun saveCalibration(profile: CalibrationProfile) {
        prefs.edit()
            .putFloat("cal_low1_x", profile.low1X)
            .putFloat("cal_low1_y", profile.low1Y)
            .putFloat("cal_high7_x", profile.high7X)
            .putFloat("cal_high7_y", profile.high7Y)
            .putFloat("cal_black_ratio", profile.blackOffsetRatio)
            .putInt("cal_key_mode", profile.keyMode.ordinal)
            .apply()
    }

    fun resetCalibration(): CalibrationProfile {
        val d = CalibrationProfile.S25_PLUS_DEFAULT
        saveCalibration(d)
        return d
    }

    fun getTouchEngineMode(): TouchEngineMode {
        val ord = prefs.getInt("touch_engine_mode", TouchEngineMode.SHIZUKU.ordinal)
        return TouchEngineMode.entries.getOrElse(ord) { TouchEngineMode.SHIZUKU }
    }

    fun setTouchEngineMode(mode: TouchEngineMode) {
        prefs.edit().putInt("touch_engine_mode", mode.ordinal).apply()
    }

    fun getOmrServerUrl(): String =
        prefs.getString("omr_server_url", "") ?: ""

    fun setOmrServerUrl(url: String) {
        prefs.edit().putString("omr_server_url", url.trim().trimEnd('/')).apply()
    }

    fun isDisclaimerAccepted(): Boolean = prefs.getBoolean("disclaimer_accepted_v1", false)

    fun setDisclaimerAccepted() {
        prefs.edit().putBoolean("disclaimer_accepted_v1", true).apply()
    }

    fun getFavorites(): Set<String> = prefs.getStringSet("favorite_scores", emptySet()) ?: emptySet()

    fun toggleFavorite(fileName: String): Boolean {
        val next = getFavorites().toMutableSet()
        val added = if (next.contains(fileName)) {
            next.remove(fileName); false
        } else {
            next.add(fileName); true
        }
        prefs.edit().putStringSet("favorite_scores", next).apply()
        return added
    }
}
