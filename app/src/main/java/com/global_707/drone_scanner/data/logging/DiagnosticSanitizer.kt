package com.global_707.drone_scanner.data.logging

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 预览、剪贴板和 zip 共用的诊断副本生成器。
 *
 * 默认按字段策略重建，不输出 `LOCAL_ONLY / RAW_PAYLOAD`；假名映射在单次构建内一致，
 * 使用随机分组标签而非原始值的哈希，因此两次导出不能互相关联。
 * 用户明确选择“不脱敏处理”时，按同一筛选快照导出完整原始事件，不经过脱敏重建。
 */
object DiagnosticSanitizer {
    const val MAX_EXPORT_EVENTS = 2000
    const val MAX_COPY_EVENTS = 500
    const val MAX_COPY_BYTES = 256 * 1024

    fun sanitizeEvents(
        rawEvents: List<LogEvent>,
        pathReplacements: List<Pair<String, String>> = emptyList(),
    ): List<LogEvent> {
        val pseudonymizer = Pseudonymizer()
        return rawEvents.map { event ->
            val data = LogPolicy.dataForDiagnostic(event, pseudonymizer)
                .mapValues { (_, value) -> scrubPaths(value, pathReplacements) }
            LogEvent(
                ts = event.ts,
                schemaVersion = event.schemaVersion,
                level = event.level,
                runId = event.runId,
                scanId = event.scanId,
                scope = event.scope,
                event = event.event,
                result = event.result,
                errorCode = event.errorCode,
                elapsedMs = event.elapsedMs,
                data = data,
            )
        }
    }

    fun buildPackage(
        query: LogQueryResult,
        filter: LogFilter,
        generatedAtMs: Long,
        appVersion: String,
        versionCode: Long,
        desensitize: Boolean,
        pathReplacements: List<Pair<String, String>> = emptyList(),
    ): DiagnosticPackage {
        val exported = if (desensitize) sanitizeEvents(query.events, pathReplacements) else query.events
        val eventsJsonl = lines(exported)
        val generatedAt = LogTime.isoUtc(generatedAtMs)
        val filterMap = linkedMapOf<String, Any?>(
            "runId" to filter.runId,
            "scanId" to filter.scanId,
            "level" to filter.level?.name,
            "scope" to filter.scope,
            "fromMs" to filter.fromMs,
            "toMs" to filter.toMs,
        )
        val meta = linkedMapOf<String, Any?>(
            "diagnosticSchemaVersion" to 1,
            "logSchemaVersion" to LOG_SCHEMA_VERSION,
            "generatedAt" to generatedAt,
            "appVersion" to appVersion,
            "versionCode" to versionCode,
            "filter" to filterMap,
            "matchingEvents" to query.totalMatching,
            "includedEvents" to exported.size,
            "truncatedByEventLimit" to query.truncated,
            "skippedLines" to query.skippedLines,
            "desensitized" to desensitize,
            "containsRawData" to !desensitize,
        )
        val readme = buildReadme(generatedAt, appVersion, exported.size, desensitize)
        return DiagnosticPackage(
            events = exported,
            eventsJsonl = eventsJsonl,
            readme = readme,
            metaJson = LogJson.stringify(meta),
            meta = meta,
            desensitized = desensitize,
        )
    }

    fun copyText(
        pkg: DiagnosticPackage,
        maxBytes: Int = MAX_COPY_BYTES,
        maxEvents: Int = MAX_COPY_EVENTS,
    ): String {
        // 剪贴板只允许脱敏副本；未脱敏包只能走用户主动确认后的文件导出。
        if (!pkg.desensitized) return ""
        val lines = pkg.eventsJsonl.lineSequence().filter { it.isNotBlank() }.toList().takeLast(maxEvents)
        var selected = lines
        while (selected.isNotEmpty() && selected.joinToString("\n").toByteArray(Charsets.UTF_8).size > maxBytes) {
            selected = selected.drop(1)
        }
        return if (selected.isEmpty()) "" else selected.joinToString("\n") + "\n"
    }

    fun zipBytes(pkg: DiagnosticPackage): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name).apply { time = 0L })
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("README.txt", pkg.readme)
            put("events.jsonl", pkg.eventsJsonl)
            put("meta.json", pkg.metaJson)
        }
        return out.toByteArray()
    }

    fun suggestedFileName(generatedAtMs: Long, desensitized: Boolean = true): String {
        val prefix = if (desensitized) "drone-diagnostics-" else "drone-raw-log-"
        return "$prefix${PrivateLogStore.fileNameTime(generatedAtMs)}.zip"
    }

    private fun buildReadme(
        generatedAt: String,
        appVersion: String,
        included: Int,
        desensitized: Boolean,
    ): String = buildString {
        if (!desensitized) {
            appendLine("!!! 未脱敏原始日志，请勿公开分享 !!!")
            appendLine("本包按用户明确选择“不脱敏处理”生成：events.jsonl 是所选范围内的完整原始日志，")
            appendLine("包含精确位置、设备/操作员标识、原始载荷、异常详情及本机路径。")
            appendLine()
        }
        appendLine(if (desensitized) "Drone Scanner 诊断副本" else "Drone Scanner 未脱敏原始日志包")
        appendLine("生成时间（UTC）：$generatedAt")
        appendLine("App 版本：$appVersion")
        appendLine("事件条数：$included")
        appendLine()
        appendLine("内容：")
        appendLine("- events.jsonl：" + if (desensitized) "已去标识化的诊断事件" else "未脱敏的完整原始事件")
        appendLine("- meta.json：生成时间、筛选条件和导出范围")
        if (desensitized) {
            appendLine()
            appendLine("已脱敏：不含精确位置、原始载荷、设备/操作员标识原值、异常详情及本机路径。")
            appendLine("设备在本次导出内使用一致的临时假名，不同导出之间不可关联。")
            appendLine("副本仍可能包含时间、机型、系统版本与配置，不等同于匿名化；请勿公开发布。")
        } else {
            appendLine()
            appendLine("本包未做脱敏，仅供本机或受信任的开发者排障，请勿公开发布或上传到公共位置。")
        }
    }

    private fun lines(events: List<LogEvent>): String =
        if (events.isEmpty()) "" else events.joinToString("\n") { LogJson.encodeEvent(it) } + "\n"

    private fun scrubPaths(value: Any?, replacements: List<Pair<String, String>>): Any? = when (value) {
        is String -> scrubString(value, replacements)
        is List<*> -> value.mapNotNull { scrubPaths(it, replacements) }
        is Number, is Boolean -> value
        else -> null
    }

    private fun scrubString(value: String, replacements: List<Pair<String, String>>): String {
        var out = SecretRedactor.redact(value)
        for ((raw, placeholder) in replacements.sortedByDescending { it.first.length }) {
            if (raw.isBlank()) continue
            val variants = linkedSetOf(raw, raw.replace('\\', '/'), raw.replace('/', '\\'))
            for (variant in variants) {
                out = out.replace(variant, placeholder, ignoreCase = true)
            }
        }
        // 防御性兜底：正常字段策略不允许这些路径值进入，但自由文本仍可能出现。
        out = out.replace(Regex("(?i)/storage/emulated/\\d+/[^\\s,;\"']+"), "[EXTERNAL_STORAGE]")
        out = out.replace(Regex("(?i)/data/(?:user/\\d+|data)/[^\\s,;\"']+"), "[APP_DATA]")
        out = out.replace(Regex("(?i)content://\\S+"), "[DOCUMENT_URI]")
        return out
    }

}
