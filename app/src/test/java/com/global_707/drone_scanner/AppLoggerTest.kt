package com.global_707.drone_scanner

import com.global_707.drone_scanner.data.AppLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AppLogger 保留的纯工具测试；核心日志行为见 data/logging 下的测试。 */
class AppLoggerTest {
    @Test
    fun `体积格式应按量级切换单位`() {
        assertEquals("0 B", AppLogger.formatSize(0))
        assertEquals("512 B", AppLogger.formatSize(512))
        assertEquals("1.0 KB", AppLogger.formatSize(1024))
        assertEquals("1.5 KB", AppLogger.formatSize(1536))
        assertEquals("1.0 MB", AppLogger.formatSize(1024L * 1024))
        assertEquals("12.4 MB", AppLogger.formatSize((12.4 * 1024 * 1024).toLong()))
        assertEquals("1.00 GB", AppLogger.formatSize(1024L * 1024 * 1024))
        assertEquals("—", AppLogger.formatSize(-1))
    }

    @Test
    fun `时长格式为 HH mm ss 并截断毫秒`() {
        assertEquals("00:00:00", AppLogger.formatDuration(999))
        assertEquals("01:02:03", AppLogger.formatDuration(3_723_000))
        assertEquals("00:00:00", AppLogger.formatDuration(-5))
    }

    @Test
    fun `未解析载荷最多保留 256 字节并标明截断`() {
        val small = AppLogger.boundedHex(byteArrayOf(0x0F, 0x00, 0xAB.toByte(), 0xFF.toByte()))
        assertEquals("0F 00 AB FF", small.first)
        assertFalse(small.second)
        val large = AppLogger.boundedHex(ByteArray(300) { 0x5A })
        assertEquals(256, large.first.split(' ').size)
        assertTrue(large.second)
    }
}
