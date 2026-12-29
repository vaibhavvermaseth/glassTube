package com.glasstube.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Centralized local preferences for GlassTube Android settings. */
final class SettingsPrefs {
    private static final String PREFS = "glasstube_prefs";
    private static final String KEY_BG_CONFIGURED = "bg_configured";
    private static final String KEY_BG_ENABLED = "bg_play_enabled";
    private static final String KEY_PIP_ENABLED = "pip_enabled";
    private static final String KEY_SB_ENABLED = "sb_enabled";
    private static final String KEY_AUTOROTATE = "autorotate_enabled";
    private static final String KEY_SPEED_IDX = "speed_idx";

    private final SharedPreferences prefs;

    SettingsPrefs(Context ctx) {
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    boolean isBgConfigured() { return prefs.getBoolean(KEY_BG_CONFIGURED, false); }
    boolean isBgEnabled() { return prefs.getBoolean(KEY_BG_ENABLED, true); }
    boolean isPipEnabled() { return prefs.getBoolean(KEY_PIP_ENABLED, true); }
    boolean isSbEnabled() { return prefs.getBoolean(KEY_SB_ENABLED, true); }
    boolean isAutoRotateEnabled() { return prefs.getBoolean(KEY_AUTOROTATE, true); }
    int getSpeedIdx() { return prefs.getInt(KEY_SPEED_IDX, 1); }

    void setBgEnabled(boolean v) {
        prefs.edit().putBoolean(KEY_BG_CONFIGURED, true).putBoolean(KEY_BG_ENABLED, v).apply();
    }

    void setPipEnabled(boolean v) { prefs.edit().putBoolean(KEY_PIP_ENABLED, v).apply(); }
    void setSbEnabled(boolean v) { prefs.edit().putBoolean(KEY_SB_ENABLED, v).apply(); }
    void setAutoRotateEnabled(boolean v) { prefs.edit().putBoolean(KEY_AUTOROTATE, v).apply(); }
    void setSpeedIdx(int idx) { prefs.edit().putInt(KEY_SPEED_IDX, idx).apply(); }
}
