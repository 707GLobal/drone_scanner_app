package com.global_707.drone_scanner.data

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.TimeZone

/**
 * 每次进程首次成功打开日志时记录一次的结构化环境快照。
 *
 * 只读取系统公开信息；取不到的值不推测、不杜撰。这里不再生成旧版纯文本 Header。
 */
object LogDeviceInfo {
    fun snapshot(context: Context): Map<String, Any?> {
        val pm = context.packageManager
        val app = context.applicationInfo
        var versionName = "unknown"
        var versionCode = 0L
        @Suppress("DEPRECATION")
        runCatching {
            val info = pm.getPackageInfo(context.packageName, 0)
            versionName = info.versionName ?: "unknown"
            @Suppress("DEPRECATION")
            versionCode = info.versionCode.toLong()
        }
        return linkedMapOf(
            "appVersion" to versionName,
            "versionCode" to versionCode,
            "buildType" to if ((app.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) "debug" else "release",
            "apiLevel" to Build.VERSION.SDK_INT,
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "locale" to Locale.getDefault().toLanguageTag(),
            "timeZone" to TimeZone.getDefault().id,
            "bluetooth" to hasFeature(pm, PackageManager.FEATURE_BLUETOOTH),
            "bluetoothLe" to hasFeature(pm, PackageManager.FEATURE_BLUETOOTH_LE),
            "wifi" to hasFeature(pm, PackageManager.FEATURE_WIFI),
            "wifiBeaconRid" to (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasFeature(pm, PackageManager.FEATURE_WIFI)),
            "locationGranted" to granted(context, Manifest.permission.ACCESS_FINE_LOCATION),
            "nearbyDevicesGranted" to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                granted(context, Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                true
            },
            "notificationsGranted" to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                granted(context, Manifest.permission.POST_NOTIFICATIONS)
            } else {
                true
            },
        )
    }

    private fun hasFeature(pm: PackageManager, feature: String): Boolean =
        runCatching { pm.hasSystemFeature(feature) }.getOrDefault(false)

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
