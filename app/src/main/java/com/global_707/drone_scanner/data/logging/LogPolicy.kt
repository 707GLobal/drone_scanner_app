package com.global_707.drone_scanner.data.logging

/**
 * 所有埋点必须先在这里登记。未知事件或未登记字段不会进入磁盘，避免随手新增的字段绕过分享策略。
 *
 * 原始本机日志保留来自真实业务的结构化值；`LOCAL_ONLY / RAW_PAYLOAD` 只在诊断导出时被删除。
 */
object LogPolicy {
    private val D = FieldRule(LogSharePolicy.DIAGNOSTIC)
    private val L = FieldRule(LogSharePolicy.LOCAL_ONLY)
    private val STEP_DETAIL = FieldRule(LogSharePolicy.LOCAL_ONLY, maxChars = 1000)
    private val STACK = FieldRule(LogSharePolicy.LOCAL_ONLY, maxChars = 16000)
    private val HEX = FieldRule(LogSharePolicy.RAW_PAYLOAD, maxChars = 800)

    private fun id(kind: String) = FieldRule(LogSharePolicy.PSEUDONYMIZE, identityKind = kind)

    private fun spec(scope: String, event: String, vararg fields: Pair<String, FieldRule>) =
        LogEventSpec(scope, event, linkedMapOf(*fields))

    private val specs: Map<String, LogEventSpec> = listOf(
        spec(
            "runtime", "runtime.context",
            "appVersion" to D, "versionCode" to D, "buildType" to D, "apiLevel" to D,
            "manufacturer" to D, "model" to D, "locale" to D, "timeZone" to D,
            "bluetooth" to D, "bluetoothLe" to D, "wifi" to D, "wifiBeaconRid" to D,
            "locationGranted" to D, "nearbyDevicesGranted" to D, "notificationsGranted" to D,
        ),
        spec("logging", "logging.enabled", "reason" to D),
        spec("logging", "logging.disabled", "reason" to D),
        spec("logging", "logging.cleared", "removed" to D),
        spec("logging", "logging.dropped", "events" to D, "bytes" to D),
        spec(
            "scan", "scan.session.started",
            "mode" to D, "bluetooth" to D, "wifi" to D, "priority" to D,
        ),
        spec("scan", "scan.session.stopped", "reason" to D, "detected" to D),
        spec("ble", "ble.channel.unavailable", "reason" to D),
        spec("ble", "ble.scan.started", "fullScan" to D, "phy" to D, "scanMode" to D),
        spec("ble", "ble.scan.start_failed", "detail" to STEP_DETAIL),
        spec("ble", "ble.scan.failed", "androidErrorCode" to D),
        spec("ble", "ble.window.summarized", "packets" to D, "ridHits" to D),
        spec("wifi", "wifi.channel.unavailable", "reason" to D),
        spec("wifi", "wifi.scan.started", "intervalMs" to D, "readMs" to D),
        spec(
            "wifi", "wifi.window.summarized",
            "scanRequests" to D, "rejected" to D, "errors" to D, "readErrors" to D,
            "beacons" to D, "ridHits" to D,
        ),
        spec(
            "rid", "rid.device.first_seen",
            "source" to D, "deviceKey" to id("locator"), "serial" to id("rid"),
            "idType" to D, "rssi" to D, "latitude" to L, "longitude" to L,
            "hasPosition" to D, "operatorId" to id("operator"),
            "operatorLatitude" to L, "operatorLongitude" to L,
        ),
        spec(
            "rid", "rid.payload.unparsed",
            "source" to D, "locator" to id("locator"), "counter" to D,
            "byteLength" to D, "savedLength" to D, "truncated" to D, "rawHex" to HEX,
        ),
        spec("rid", "rid.payload.summarized", "samples" to D, "samplesDropped" to D),
        spec(
            "airspace", "airspace.pack.imported",
            "packId" to D, "name" to D, "version" to D, "layerCount" to D, "bytes" to D,
        ),
        spec(
            "airspace", "airspace.pack.deleted",
            "packId" to D, "deleted" to D,
        ),
        spec("airspace", "airspace.pack.legacy_migrated", "entries" to D),
        spec(
            "airspace", "airspace.pack.skipped",
            "packId" to D, "reason" to D, "detail" to STEP_DETAIL,
        ),
        spec("airspace", "airspace.manifest.invalid", "detail" to STEP_DETAIL),
        spec(
            "airspace", "airspace.source.refreshed",
            "packCount" to D, "layerCount" to D, "demo" to D,
        ),
        spec(
            "airspace", "airspace.source.refresh_failed",
            "errorType" to D, "detail" to STEP_DETAIL,
        ),
        spec(
            "airspace", "airspace.pack.crs_not_gcj",
            "packId" to D, "crs" to D,
        ),
        spec(
            "airspace", "airspace.overlay.add_failed",
            "layer" to D, "detail" to STEP_DETAIL,
        ),
        spec(
            "airspace", "airspace.overlay.added",
            "layer" to D, "packId" to D, "packName" to D, "zooms" to D,
        ),
        spec("airspace", "airspace.vector.drawn", "layer" to D, "features" to D),
        spec(
            "airspace", "airspace.overzoom.oom", "z" to D,
        ),
        spec(
            "airspace", "airspace.overzoom.failed", "z" to D, "detail" to STEP_DETAIL,
        ),
        spec(
            "airspace", "airspace.tiles.summarized",
            "layer" to D, "tooLarge" to D, "readFailed" to D,
            "firstZ" to D, "firstDetail" to STEP_DETAIL,
        ),
        spec(
            "crash", "crash.uncaught",
            "thread" to D, "errorType" to D, "stack" to STACK, "detail" to L,
        ),
    ).associateBy { it.scope + "." + it.event }

    fun specOf(scope: String, event: String): LogEventSpec? = specs["$scope.$event"]

    fun knownEvents(): Collection<LogEventSpec> = specs.values

    /**
     * 根据事件规格重建事件。返回值 null 表示事件未登记，不落盘。
     * 所有值在构造时即按存储策略筛选、截断；关闭时的快速门控由 AppLogger 在前面完成。
     */
    fun prepare(
        level: LogLevel,
        scope: String,
        event: String,
        runId: String,
        scanId: String?,
        nowMs: Long,
        result: String? = null,
        errorCode: String? = null,
        elapsedMs: Long? = null,
        data: Map<String, Any?> = emptyMap(),
    ): LogEvent? {
        val spec = specOf(scope, event) ?: return null
        val safeData = LinkedHashMap<String, Any?>()
        for ((key, rule) in spec.fields) {
            if (rule.policy == LogSharePolicy.FORBIDDEN) continue
            val value = data[key] ?: continue
            val safe = safeStorageValue(value, rule) ?: continue
            safeData[key] = safe
        }
        return LogEvent(
            ts = LogTime.isoUtc(nowMs),
            level = level,
            runId = runId,
            scanId = scanId,
            scope = spec.scope,
            event = spec.event,
            result = result?.let { cleanMeta(it, 80) },
            errorCode = errorCode?.let { cleanMeta(it, 100) } ?: null,
            elapsedMs = elapsedMs?.takeIf { it >= 0 },
            data = safeData,
        )
    }

    /** 第二层分享时按登记字段重建 data；未知事件默认不带任何扩展字段。 */
    fun dataForDiagnostic(event: LogEvent, pseudonymizer: Pseudonymizer): Map<String, Any?> {
        val spec = specOf(event.scope, event.event) ?: return emptyMap()
        val out = LinkedHashMap<String, Any?>()
        for ((key, rule) in spec.fields) {
            val value = event.data[key] ?: continue
            when (rule.policy) {
                LogSharePolicy.DIAGNOSTIC -> out[key] = diagnosticValue(value)
                LogSharePolicy.PSEUDONYMIZE -> {
                    out[key] = diagnosticValue(
                        pseudonymizer.alias(rule.identityKind ?: "id", value.toString()),
                    )
                }
                LogSharePolicy.LOCAL_ONLY,
                LogSharePolicy.RAW_PAYLOAD,
                LogSharePolicy.FORBIDDEN -> Unit
            }
        }
        return out
    }

    private fun safeStorageValue(value: Any?, rule: FieldRule): Any? = when (value) {
        null -> null
        is String -> SecretRedactor.redact(value).take(rule.maxChars)
        is Boolean -> value
        is Byte, is Short, is Int, is Long -> value
        is Float -> value.takeIf { it.isFinite() }
        is Double -> value.takeIf { it.isFinite() }
        is Number -> value
        is Iterable<*> -> value.take(100).mapNotNull { item ->
            when (item) {
                is String -> SecretRedactor.redact(item).take(rule.maxChars)
                is Number -> item.takeIf { it !is Double || it.isFinite() }
                is Boolean -> item
                else -> null
            }
        }
        else -> null
    }

    private fun cleanMeta(value: String, max: Int): String = SecretRedactor.redact(value).take(max)

    private fun diagnosticValue(value: Any?): Any? = when (value) {
        is String -> SecretRedactor.redact(value).take(2000)
        is Iterable<*> -> value.take(100).mapNotNull { diagnosticValue(it) }
        is Number, is Boolean -> value
        else -> null
    }
}

/** 通用凭据正则只是第二道防线；已知敏感字段靠字段策略直接不输出。 */
object SecretRedactor {
    private val keyValue = Regex(
        "(?i)((?:token|ticket|cookie|authorization|password|passwd|secret|captcha|smscode|dcode|icode)[\"']?\\s*[=:]\\s*[\"']?)(?!\\[已隐藏\\])([^\\s&,;，；\"'<>]+)",
    )
    private val bearer = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
    private val phone = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val dataImage = Regex("data:image/[^;\\s]+;base64,[A-Za-z0-9+/=]+")

    fun redact(text: String): String {
        var out = keyValue.replace(text) { match ->
            match.groupValues[1] + "[已隐藏]"
        }
        out = bearer.replace(out, "Bearer [已隐藏]")
        out = phone.replace(out) { match ->
            val digits = match.value
            digits.take(3) + "****" + digits.takeLast(4)
        }
        out = dataImage.replace(out, "[图片已隐藏]")
        return out
    }
}

/** 一次导出共用一个实例；标签按首次出现顺序生成，不同导出之间不可关联。 */
class Pseudonymizer {
    private val locks = Any()
    private val aliases = HashMap<String, String>()
    private val counters = HashMap<String, Int>()

    fun alias(kind: String, original: String): String = synchronized(locks) {
        aliases.getOrPut("$kind\u0000$original") {
            val next = (counters[kind] ?: 0) + 1
            counters[kind] = next
            "$kind-$next"
        }
    }
}
