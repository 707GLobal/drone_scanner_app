package com.global_707.drone_scanner.data.logging

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoggingCoreTest {
    private val ts = 1_800_000_000_123L

    private fun event(
        scope: String,
        name: String,
        data: Map<String, Any?> = emptyMap(),
        level: LogLevel = LogLevel.INFO,
    ): LogEvent = LogPolicy.prepare(
        level = level,
        scope = scope,
        event = name,
        runId = "r-testrun",
        scanId = "s-testscan",
        nowMs = ts,
        result = "ok",
        data = data,
    ) ?: error("未登记事件：$scope.$name")

    @Test
    fun `JSONL 往返保留中文转义和数字类型`() {
        val original = event(
            "logging", "logging.dropped",
            data = mapOf("events" to 3L, "bytes" to 2_000_000L),
        )
        val encoded = LogJson.encodeEvent(original)
        assertFalse(encoded.contains('\n'))
        val decoded = LogJson.decodeEvent(encoded)
        assertEquals(original, decoded)
        assertEquals(
            mapOf("quote" to "\"", "text" to "中文\n第二行", "slash" to "\\", "list" to listOf(1L, true, null)),
            LogJson.parse(LogJson.stringify(mapOf("quote" to "\"", "text" to "中文\n第二行", "slash" to "\\", "list" to listOf(1L, true, null)))),
        )
    }

    @Test
    fun `未知事件和未登记字段不落盘`() {
        assertNull(LogPolicy.prepare(LogLevel.INFO, "x", "x.unknown", "r", null, ts))
        val prepared = event(
            "rid", "rid.device.first_seen",
            data = mapOf("source" to "ble", "deviceKey" to "AA:BB:CC:DD:EE:FF", "token" to "TOPSECRET", "debug" to "drop"),
        )
        assertEquals(setOf("source", "deviceKey"), prepared.data.keys)
        assertFalse(LogJson.encodeEvent(prepared).contains("TOPSECRET"))
    }

    @Test
    fun `写入前清洗明显秘密但本机仍保留 RID 字段`() {
        val prepared = event(
            "ble", "ble.scan.start_failed",
            data = mapOf("detail" to "token=TOPSECRET {\"token\":\"JSONSECRET\"} Bearer abc.def 13800138000"),
        )
        val detail = prepared.data["detail"] as String
        assertFalse(detail.contains("TOPSECRET"))
        assertFalse(detail.contains("JSONSECRET"))
        assertFalse(detail.contains("abc.def"))
        assertFalse(detail.contains("13800138000"))
        assertTrue(detail.contains("138****8000"))
        val rid = event(
            "rid", "rid.device.first_seen",
            data = mapOf("source" to "ble", "deviceKey" to "AA:BB", "serial" to "SN-1", "latitude" to 30.123456, "longitude" to 114.654321),
        )
        assertEquals("SN-1", rid.data["serial"])
        assertEquals(30.123456, rid.data["latitude"])
    }

    @Test
    fun `旧三态只有 AUTO 迁移为开启`() {
        assertFalse(LogModeMigration.fromLegacy(null))
        assertFalse(LogModeMigration.fromLegacy(0))
        assertTrue(LogModeMigration.fromLegacy(1))
        assertFalse(LogModeMigration.fromLegacy(2))
    }

    @Test
    fun `诊断默认删除原始标识坐标载荷并保持包内假名一致`() {
        val seen = event(
            "rid", "rid.device.first_seen",
            data = mapOf(
                "source" to "ble", "deviceKey" to "AA:BB:CC:DD:EE:FF",
                "serial" to "SN-SECRET-123", "operatorId" to "OP-SECRET",
                "latitude" to 30.123456, "longitude" to 114.654321,
                "operatorLatitude" to 30.2, "operatorLongitude" to 114.2,
                "idType" to 1, "hasPosition" to true, "rssi" to -60,
            ),
        )
        val raw = event(
            "rid", "rid.payload.unparsed",
            data = mapOf(
                "source" to "wifi_beacon", "locator" to "AA:BB:CC:DD:EE:FF",
                "counter" to 7, "byteLength" to 4, "savedLength" to 4,
                "truncated" to false, "rawHex" to "DE AD BE EF",
            ),
        )
        val named = event(
            "airspace", "airspace.pack.imported",
            data = mapOf("name" to "/data/user/0/com.test/private/pack", "packId" to "p1", "layerCount" to 1),
        )
        val query = LogQueryResult(listOf(seen, raw, named), 3, false, 0)
        val pkg = DiagnosticSanitizer.buildPackage(
            query, LogFilter(), ts, "1.1.7", 7, desensitize = true,
            listOf("/data/user/0/com.test" to "[APP_DATA]"),
        )
        val output = pkg.eventsJsonl
        listOf("SN-SECRET-123", "OP-SECRET", "AA:BB:CC", "30.123456", "114.654321", "DE AD BE EF", "/data/user/0/com.test").forEach {
            assertFalse("默认副本不应包含 $it", output.contains(it))
        }
        assertFalse(output.contains("rawHex"))
        assertFalse(output.contains("latitude"))
        assertTrue(output.contains("rid-1"))
        assertTrue(output.contains("locator-1"))
        assertTrue(output.contains("operator-1"))
        assertTrue(output.contains("[APP_DATA]"))
        assertEquals(true, pkg.desensitized)
        assertEquals(true, pkg.meta["desensitized"])
        assertEquals(false, pkg.meta["containsRawData"])
        assertEquals(3, pkg.events.size)
        assertEquals(setOf("README.txt", "events.jsonl", "meta.json"), zipEntries(pkg).keys)
        assertEquals(pkg.eventsJsonl, zipEntries(pkg)["events.jsonl"])
    }

    @Test
    fun `不脱敏处理导出完整原始日志且不进入复制文本`() {
        val seen = event(
            "rid", "rid.device.first_seen",
            data = mapOf(
                "source" to "wifi_beacon", "deviceKey" to "BSSID-REAL",
                "serial" to "SN-RAW-123", "operatorId" to "OPERATOR-RAW",
                "latitude" to 30.123456, "longitude" to 114.654321,
            ),
        )
        val raw = event(
            "rid", "rid.payload.unparsed",
            data = mapOf(
                "source" to "wifi_beacon", "locator" to "BSSID-REAL",
                "counter" to 7, "byteLength" to 4, "savedLength" to 4,
                "truncated" to false, "rawHex" to "DE AD BE EF",
            ),
        )
        val ordinary = event("logging", "logging.enabled", data = mapOf("reason" to "user"))
        val query = LogQueryResult(listOf(seen, raw, ordinary), 3, false, 0)
        val safe = DiagnosticSanitizer.buildPackage(query, LogFilter(), ts, "1.1.7", 7, desensitize = true)
        assertFalse(safe.eventsJsonl.contains("DE AD BE EF"))
        assertFalse(safe.eventsJsonl.contains("SN-RAW-123"))
        val withRaw = DiagnosticSanitizer.buildPackage(query, LogFilter(), ts, "1.1.7", 7, desensitize = false)
        assertEquals(false, withRaw.desensitized)
        assertEquals(false, withRaw.meta["desensitized"])
        assertEquals(true, withRaw.meta["containsRawData"])
        assertEquals(3, withRaw.events.size)
        assertTrue(withRaw.eventsJsonl.contains("DE AD BE EF"))
        assertTrue(withRaw.eventsJsonl.contains("BSSID-REAL"))
        assertTrue(withRaw.eventsJsonl.contains("SN-RAW-123"))
        assertTrue(withRaw.eventsJsonl.contains("OPERATOR-RAW"))
        assertTrue(withRaw.eventsJsonl.contains("30.123456"))
        assertTrue(withRaw.eventsJsonl.contains("114.654321"))
        assertTrue(withRaw.eventsJsonl.contains("logging.enabled"))
        assertTrue(withRaw.readme.startsWith("!!!"))
        assertEquals(setOf("README.txt", "events.jsonl", "meta.json"), zipEntries(withRaw).keys)
        assertEquals(withRaw.eventsJsonl, zipEntries(withRaw)["events.jsonl"])
        assertEquals("", DiagnosticSanitizer.copyText(withRaw))
        assertTrue(DiagnosticSanitizer.suggestedFileName(ts, desensitized = false).startsWith("drone-raw-log-"))
        assertTrue(DiagnosticSanitizer.suggestedFileName(ts, desensitized = true).startsWith("drone-diagnostics-"))
    }

    @Test
    fun `假名分配不依赖跨导出的稳定哈希`() {
        fun aliases(order: List<String>): List<String> {
            val events = order.map { id ->
                event("rid", "rid.device.first_seen", data = mapOf("source" to "ble", "serial" to id))
            }
            return DiagnosticSanitizer.sanitizeEvents(events).map { it.data["serial"] as String }
        }
        assertEquals(listOf("rid-1", "rid-2"), aliases(listOf("SECRET-A", "SECRET-B")))
        assertEquals(listOf("rid-1", "rid-2"), aliases(listOf("SECRET-B", "SECRET-A")))
    }

    @Test
    fun `文本上限与坏行计数不丢其他事件`() {
        val events = (1..10).map { i ->
            event("logging", "logging.dropped", data = mapOf("events" to i, "bytes" to i * 100))
        }
        val query = LogReader.query(events, LogFilter(level = LogLevel.WARN), 3, skippedLines = 2)
        assertEquals(0, query.totalMatching)
        assertEquals(2, query.skippedLines)
        val limited = LogReader.query(events, LogFilter(), 3)
        assertEquals(10, limited.totalMatching)
        assertEquals(listOf(8, 9, 10), limited.events.map { it.data["events"] as Int })
        assertTrue(limited.truncated)
        val byRun = LogReader.query(events, LogFilter(runId = "r-testrun"), 10)
        assertEquals(10, byRun.totalMatching)
        assertEquals(0, LogReader.query(events, LogFilter(runId = "r-other"), 10).totalMatching)
        assertTrue(LogTime.isoUtc(ts).matches(Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z")))
        assertEquals(ts, LogTime.parseMs(LogTime.isoUtc(ts)))
    }

    private fun zipEntries(pkg: DiagnosticPackage): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(DiagnosticSanitizer.zipBytes(pkg))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                out[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return out
    }
}
