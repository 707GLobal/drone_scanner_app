package com.global_707.drone_scanner.data.airspace

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.global_707.drone_scanner.R
import com.global_707.drone_scanner.data.AppPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 从系统分享 / 打开方式进入的离线包导入队列。
 *
 * 不依赖系统文件选择器的可见性：用户在文件管理器或聊天应用里长按 zip，选择
 * 「分享 / 打开方式 → 无人机检测」即可把 content URI 直接交给 [PackStore.importZip]。
 * 导入使用应用级协程，不随某个页面的生命周期取消；同一时间只串行导入一个。
 */
object AirspaceExternalImport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val queue = ArrayDeque<Uri>()

    /** 是否有外部导入正在进行（根界面据此显示进度提示） */
    var importing: Boolean by mutableStateOf(false)
        private set

    fun submit(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val app = context.applicationContext
        for (uri in uris) {
            if (uri !in queue) queue.addLast(uri)
        }
        scope.launch { drain(app) }
    }

    private suspend fun drain(app: Context) = mutex.withLock {
        if (importing) return@withLock
        importing = true
        try {
            while (queue.isNotEmpty()) {
                val uri = queue.removeFirst()
                val result = AirspaceRepository.importAndRefresh(app, uri)
                result.fold(
                    onSuccess = { pack ->
                        // 从外部分享/打开没有「当前图层」上下文：把新包设为它包含的所有已注册图层的当前包，
                        // 即使用户之前选过旧包也会切换到这份新导入的数据。
                        var bound = 0
                        var alreadyVisible = false
                        AirspaceLayers.all.forEach { spec ->
                            if (pack.hasLayer(spec.id)) {
                                AppPrefs.savePackForLayer(spec.id, pack.id)
                                bound += 1
                                if (spec.id in AppPrefs.airspaceVisible) alreadyVisible = true
                            }
                        }
                        if (bound > 0) {
                            AirspaceRepository.refresh(app)
                            val messageRes = if (alreadyVisible) {
                                R.string.airspace_import_success
                            } else {
                                R.string.airspace_import_success_open_layer
                            }
                            Toast.makeText(app, app.getString(messageRes, pack.name), Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(app, app.getString(R.string.airspace_import_success, pack.name), Toast.LENGTH_LONG).show()
                        }
                    },
                    onFailure = { error ->
                        Toast.makeText(
                            app,
                            app.getString(
                                R.string.airspace_import_failed,
                                error.message ?: app.getString(R.string.airspace_import_failed_unknown),
                            ),
                            Toast.LENGTH_LONG,
                        ).show()
                    },
                )
            }
        } finally {
            importing = false
        }
    }
}
