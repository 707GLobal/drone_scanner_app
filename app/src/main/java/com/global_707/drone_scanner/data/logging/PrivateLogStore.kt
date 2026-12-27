package com.global_707.drone_scanner.data.logging

import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 只写应用私有目录的 JSONL 存储。普通写句柄只有一个所有者（AppLogger 的 writer），
 * 崩溃紧急入口只创建独立的一次性文件，不参与普通句柄和队列。
 *
 * 本类不依赖 Android，JVM 单测可以用临时目录覆盖轮转、保留、坏行和清理。
 */
class PrivateLogStore(
    val rootDir: File,
    private val runToken: String,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxFileBytes: Long = MAX_FILE_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val retentionMs: Long = RETENTION_MS,
    private val maxLineBytes: Int = MAX_LINE_BYTES,
) {
    private var output: FileOutputStream? = null
    private var currentFile: File? = null
    private var currentBytes: Long = 0
    private var rotation = 0

    fun append(event: LogEvent): Int {
        return appendEncoded(LogJson.encodeEvent(event))
    }

    /** AppLogger 在入队前已构造好行；writer 直接写入，关闭时因此无需再次格式化。 */
    fun appendEncoded(line: String): Int {
        val bytes = line.toByteArray(Charsets.UTF_8)
        require(bytes.size <= maxLineBytes) { "日志事件超过单行上限" }
        if (output == null) openNew(bytes.size.toLong())
        if (currentBytes > 0 && currentBytes + bytes.size + 1 > maxFileBytes) {
            rotate(bytes.size.toLong())
        }
        val sink = output ?: error("日志句柄不可用")
        sink.write(bytes)
        sink.write('\n'.code)
        currentBytes += bytes.size + 1L
        return bytes.size + 1
    }

    fun flush() {
        output?.flush()
    }

    fun close(sync: Boolean = true) {
        val sink = output ?: return
        try {
            sink.flush()
            if (sync) runCatching { sink.fd.sync() }
        } finally {
            runCatching { sink.close() }
            output = null
            currentFile = null
            currentBytes = 0
        }
    }

    private fun rotate(reserveBytes: Long) {
        close(sync = true)
        rotation += 1
        openNew(reserveBytes)
    }

    private fun openNew(reserveBytes: Long) {
        if (!rootDir.exists() && !rootDir.mkdirs()) error("日志目录不可写")
        require(rootDir.isDirectory) { "日志路径不是目录" }
        prune(reserveBytes)
        val stamp = fileNameTime(now())
        var candidate: File
        do {
            candidate = File(rootDir, "rid-$stamp-$runToken-$rotation.jsonl")
            if (candidate.exists()) rotation += 1
        } while (candidate.exists())
        val sink = FileOutputStream(candidate, true)
        output = sink
        currentFile = candidate
        currentBytes = candidate.length()
    }

    private fun prune(reserveBytes: Long) {
        val files = managedFiles()
        val cutoff = now() - retentionMs
        for (file in files) {
            if (file.name == currentFile?.name) continue
            if (file.lastModified() < cutoff) runCatching { file.delete() }
        }
        var remaining = managedFiles().filter { it.name != currentFile?.name }.toMutableList()
        var total = managedFiles().sumOf { it.length() }
        while (remaining.isNotEmpty() && total + reserveBytes > maxTotalBytes) {
            val oldest = remaining.minByOrNull { it.lastModified() } ?: break
            val removedBytes = oldest.length()
            if (oldest.delete()) {
                remaining.remove(oldest)
                total -= removedBytes
            } else {
                remaining.remove(oldest)
            }
        }
    }

    fun listFiles(): List<LogFileInfo> = managedFiles()
        .map { file ->
            LogFileInfo(
                name = file.name,
                sizeBytes = file.length(),
                lastModifiedMs = file.lastModified(),
                isCurrent = file.name == currentFile?.name,
                isCrash = file.name.startsWith(CRASH_PREFIX),
            )
        }
        .sortedWith(compareByDescending<LogFileInfo> { it.lastModifiedMs }.thenBy { it.name })

    fun summary(): StorageSummary {
        val files = listFiles()
        return StorageSummary(
            fileCount = files.size,
            totalBytes = files.sumOf { it.sizeBytes },
            currentFile = files.firstOrNull { it.isCurrent }?.name,
            files = files,
        )
    }

    /**
     * 先关闭当前句柄再删除；仍处于记录状态的调用方随后写 `logging.cleared`，
     * 自然创建新文件，不向已删除但仍打开的 inode 继续写。
     */
    fun clear(): Int {
        close(sync = false)
        rotation += 1
        var removed = 0
        for (file in managedFiles()) {
            if (runCatching { file.delete() }.getOrDefault(false)) removed++
        }
        return removed
    }

    /** 崩溃线程直接调用：独立文件、同步写入，绝不获取普通 writer 的锁。 */
    fun appendCrashLine(line: String): Boolean {
        return try {
            if (!rootDir.exists() && !rootDir.mkdirs()) return false
            val file = File(rootDir, "rid-crash-$runToken-${now()}.jsonl")
            val bytes = line.toByteArray(Charsets.UTF_8)
            FileOutputStream(file, false).use { sink ->
                sink.write(bytes)
                sink.write('\n'.code)
                sink.flush()
                sink.fd.sync()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun managedFiles(): List<File> =
        rootDir.listFiles { file -> file.isFile && isManagedName(file.name) }?.toList().orEmpty()

    companion object {
        const val MAX_FILE_BYTES = 5L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
        const val RETENTION_MS = 14L * 24 * 60 * 60 * 1000
        const val MAX_LINE_BYTES = 64 * 1024
        private const val CRASH_PREFIX = "rid-crash-"
        private val NAME_REGEX = Regex("^rid-(?:crash-[A-Za-z0-9]+-\\d+|[0-9]{8}T[0-9]{9}Z-[A-Za-z0-9]+-\\d+)\\.jsonl$")
        private val STAMP = DateTimeFormatter
            .ofPattern("yyyyMMdd'T'HHmmssSSS'Z'", Locale.US)
            .withZone(ZoneOffset.UTC)

        fun fileNameTime(ms: Long): String = STAMP.format(Instant.ofEpochMilli(ms))

        fun isManagedName(name: String): Boolean = NAME_REGEX.matches(name)

        /**
         * 按文件时间顺序读取全部受管理文件；单行坏掉计 skippedLines 而不掩盖其他行。
         * 事件再按 UTC 时间排序，因此轮转文件和独立崩溃文件可以合并成同一时间线。
         */
        fun readDirectory(rootDir: File): Pair<List<LogEvent>, Int> {
            if (!rootDir.isDirectory) return emptyList<LogEvent>() to 0
            val events = ArrayList<LogEvent>()
            var skipped = 0
            val files = rootDir.listFiles { file -> file.isFile && isManagedName(file.name) }
                ?.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
                .orEmpty()
            for (file in files) {
                val lines = try {
                    file.readLines(Charsets.UTF_8)
                } catch (_: Exception) {
                    skipped++
                    continue
                }
                for (line in lines) {
                    if (line.isBlank()) continue
                    val event = LogJson.decodeEvent(line)
                    if (event == null) skipped++ else events.add(event)
                }
            }
            return events.sortedWith(compareBy<LogEvent> { it.ts }.thenBy { it.runId }) to skipped
        }
    }
}

object LogReader {
    fun query(
        events: List<LogEvent>,
        filter: LogFilter = LogFilter(),
        limit: Int = 500,
        skippedLines: Int = 0,
    ): LogQueryResult {
        val boundedLimit = limit.coerceIn(1, 2000)
        val matched = events.filter { event ->
            (filter.runId == null || event.runId == filter.runId) &&
                (filter.scanId == null || event.scanId == filter.scanId) &&
                (filter.level == null || event.level == filter.level) &&
                (filter.scope == null || event.scope == filter.scope) &&
                (filter.fromMs == null || (LogTime.parseMs(event.ts) ?: Long.MIN_VALUE) >= filter.fromMs) &&
                (filter.toMs == null || (LogTime.parseMs(event.ts) ?: Long.MAX_VALUE) <= filter.toMs)
        }
        return LogQueryResult(
            events = matched.takeLast(boundedLimit),
            totalMatching = matched.size,
            truncated = matched.size > boundedLimit,
            skippedLines = skippedLines,
        )
    }
}
