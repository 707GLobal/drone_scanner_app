package com.global_707.drone_scanner.data.airspace

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat

/**
 * 从「分享 / 打开方式」进入本应用的离线包 Intent 中取出 URI，并消费掉 extra，
 * 避免 Activity 因配置变化重建时重复导入同一个文件。
 *
 * 兼容各来源的差异：
 *  - QQ / 微信 / 浏览器：通常是 ACTION_SEND + EXTRA_STREAM；多选是 ACTION_SEND_MULTIPLE；
 *  - 文件管理器「用其他应用打开」：通常是 ACTION_VIEW + data；
 *  - 个别来源只填 ClipData 或 data，EXTRA_STREAM 为空。
 */
object AirspaceImportIntents {

    /** 只检查 Intent 中的待导入 URI，不修改 Intent（用于与重建前的已处理记录比对）。 */
    fun peekFrom(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val uris = ArrayList<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { uris.add(it) }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.forEach { if (it != null) uris.add(it) }
            }

            Intent.ACTION_VIEW -> {
                intent.data?.let { uris.add(it) }
            }

            else -> return emptyList()
        }
        // 兜底：有的发送方只带 ClipData；ACTION_SEND 的 URI 也可能只放在 data。
        intent.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index).uri?.let { uris.add(it) }
            }
        }
        intent.data?.let { uris.add(it) }
        return uris.distinct()
    }

    /** 取出待导入 URI 并消费掉 Intent 里的 extra，避免同一 Intent 被再次处理。 */
    fun takeFrom(intent: Intent?): List<Uri> {
        val distinct = peekFrom(intent)
        if (distinct.isNotEmpty() && intent != null) {
            intent.removeExtra(Intent.EXTRA_STREAM)
            intent.clipData = null
            intent.data = null
        }
        return distinct
    }
}
