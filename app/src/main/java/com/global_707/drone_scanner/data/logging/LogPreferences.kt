package com.global_707.drone_scanner.data.logging

import android.content.Context
import android.content.SharedPreferences

/**
 * 新日志开关使用独立偏好文件，避免随普通应用设置的自动备份迁移到另一台设备。
 * 旧 `log_mode` 只迁移一次：AUTO 保留为开启，MANUAL/OFF 迁为关闭；之后删除旧键。
 */
object LogPreferences {
    private const val NEW_NAME = "drone_scanner_logging"
    private const val OLD_NAME = "drone_scanner_prefs"
    private const val KEY_ENABLED = "diagnostic_raw_enabled"
    private const val KEY_ENABLED_AT = "diagnostic_enabled_at_ms"
    private const val KEY_MIGRATED = "diagnostic_mode_migrated"
    private const val OLD_LOG_MODE = "log_mode"

    data class Stored(val enabled: Boolean, val enabledAtMs: Long?)

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(NEW_NAME, Context.MODE_PRIVATE)

    fun read(context: Context, nowMs: Long = System.currentTimeMillis()): Stored {
        val current = prefs(context)
        var enabled = current.getBoolean(KEY_ENABLED, false)
        var enabledAt = current.getLong(KEY_ENABLED_AT, 0L).takeIf { it > 0 && enabled }
        if (!current.getBoolean(KEY_MIGRATED, false)) {
            val old = context.applicationContext.getSharedPreferences(OLD_NAME, Context.MODE_PRIVATE)
            val oldMode = if (old.contains(OLD_LOG_MODE)) old.getInt(OLD_LOG_MODE, 0) else 0
            enabled = LogModeMigration.fromLegacy(oldMode)
            enabledAt = if (enabled) nowMs else null
            val ok = current.edit()
                .putBoolean(KEY_ENABLED, enabled)
                .putLong(KEY_ENABLED_AT, enabledAt ?: 0L)
                .putBoolean(KEY_MIGRATED, true)
                .commit()
            if (ok) {
                old.edit().remove(OLD_LOG_MODE).apply()
            } else {
                // 偏好写入失败时保留旧键，下次启动仍按用户原来的 AUTO 意图恢复。
                enabledAt = if (enabled) nowMs else null
            }
        }
        return Stored(enabled, enabledAt)
    }

    fun setEnabled(context: Context, enabled: Boolean, nowMs: Long): Boolean {
        val current = prefs(context)
        val oldAt = current.getLong(KEY_ENABLED_AT, 0L)
        val at = if (enabled) oldAt.takeIf { it > 0 && current.getBoolean(KEY_ENABLED, false) } ?: nowMs else 0L
        return current.edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putLong(KEY_ENABLED_AT, at)
            .putBoolean(KEY_MIGRATED, true)
            .commit()
    }
}

/** 旧三态到单开关的纯迁移规则：只有 AUTO 保留，OFF/MANUAL 都关闭。 */
object LogModeMigration {
    fun fromLegacy(oldMode: Int?): Boolean = oldMode == 1
}
