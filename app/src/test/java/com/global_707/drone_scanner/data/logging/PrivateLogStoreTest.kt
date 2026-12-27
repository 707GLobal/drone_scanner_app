package com.global_707.drone_scanner.data.logging

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateLogStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private var now = 1_800_000_000_000L
    private fun dir(): File = temp.root.resolve("logs")
    private fun event(n: Int, pad: Int = 0): LogEvent = LogEvent(
        ts = LogTime.isoUtc(now),
        level = LogLevel.INFO,
        runId = "r-test",
        scanId = null,
        scope = "test",
        event = "test.event",
        result = "ok",
        data = if (pad > 0) mapOf("pad" to "x".repeat(pad)) else emptyMap(),
    )

    @Test
    fun `轮转不拆行并在总量上限内删除最旧文件`() {
        val store = PrivateLogStore(
            dir(), "testabcd", { now },
            maxFileBytes = 400, maxTotalBytes = 850, retentionMs = 100_000, maxLineBytes = 1000,
        )
        repeat(6) { i -> store.append(event(i, pad = 170)) }
        store.close()
        val files = store.listFiles()
        assertTrue(files.size <= 2)
        assertTrue(files.sumOf { it.sizeBytes } <= 850)
        val (events, skipped) = PrivateLogStore.readDirectory(dir())
        assertEquals(0, skipped)
        assertTrue(events.isNotEmpty())
        val last = events.last()
        assertTrue((last.data["pad"] as String).length == 170)
        // 任意文件都不能有超过 1000 字节的未断行，轮转由 appendEncoded 自己保证行边界。
        files.forEach { file ->
            val lines = File(dir(), file.name).readLines().filter { it.isNotBlank() }
            assertTrue(lines.all { it.length < 1000 })
        }
    }

    @Test
    fun `打开新文件时清理超过保留期的已封存文件`() {
        val first = PrivateLogStore(dir(), "testabcd", { now }, retentionMs = 1000)
        first.append(event(1))
        first.close()
        val old = dir().listFiles()!!.single()
        assertTrue(old.setLastModified(now - 2000))
        now += 10
        val second = PrivateLogStore(dir(), "testabcd", { now }, retentionMs = 1000)
        second.append(event(2))
        second.close()
        assertFalse(old.exists())
        assertEquals(1, second.listFiles().size)
        assertTrue(PrivateLogStore.isManagedName(second.listFiles().single().name))
    }

    @Test
    fun `坏行只跳过自身且崩溃文件进入同一读取模型`() {
        val store = PrivateLogStore(dir(), "testabcd", { now })
        store.append(event(1))
        store.close()
        val file = dir().listFiles()!!.single()
        val canonical = file.readText().trimEnd()
        file.writeText(canonical + "\nnot-json\n" + LogJson.encodeEvent(event(2)) + "\n")
        assertTrue(store.appendCrashLine(LogJson.encodeEvent(event(3))))
        val (events, skipped) = PrivateLogStore.readDirectory(dir())
        assertEquals(3, events.size)
        assertEquals(1, skipped)
        assertTrue(store.listFiles().any { it.isCrash })
    }

    @Test
    fun `清理先关句柄随后再写会创建新文件旧内容不回来`() {
        val store = PrivateLogStore(dir(), "testabcd", { now })
        store.append(event(1))
        val oldName = store.listFiles().single().name
        assertEquals(1, store.clear())
        assertTrue(store.listFiles().isEmpty())
        store.append(event(2))
        store.close()
        val names = store.listFiles().map { it.name }
        assertEquals(1, names.size)
        assertFalse(oldName == names.single())
        val (events, skipped) = PrivateLogStore.readDirectory(dir())
        assertEquals(0, skipped)
        assertEquals(1, events.size)
    }
}
