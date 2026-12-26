package com.global_707.drone_scanner.data.airspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.ZipInputStream

/**
 * 工具侧导出的固定样例（uom_map_capture 的 demo 工作文件，zoom 6..9）。
 * 它与工具仓库的严格校验共用同一份 zip，验证 App 的 manifest 解析、路径安全与 PNG 尺寸契约。
 * 注意：这不是真机 PackStore.importZip 验收；真机导入仍需人工留档。
 */
class UomToolPackContractTest {

    @Test
    fun `工具导出的固定离线包可被 App 解析且瓦片契约一致`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("fixtures/uom-tool-demo.zip")
        assertNotNull("缺少 fixtures/uom-tool-demo.zip 测试资源", stream)
        var manifestJson: String? = null
        var tileCount = 0
        var totalBytes = 0L
        val tileZooms = mutableSetOf<Int>()
        val tilePattern = Regex("""suitable/(\d+)/(\d+)/(\d+)\.png""")

        ZipInputStream(stream).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertTrue("不安全的 zip 路径：${entry.name}", AirspaceManifest.isSafeRelativePath(entry.name))
                val bytes = zip.readBytes()
                totalBytes += bytes.size
                assertTrue("单条目超过 8 MB：${entry.name}", bytes.size <= 8 * 1024 * 1024)
                if (entry.name == "manifest.json") {
                    manifestJson = String(bytes, Charsets.UTF_8)
                    continue
                }
                val match = tilePattern.matchEntire(entry.name)
                assertNotNull("意外的包内条目：${entry.name}", match)
                val z = match!!.groupValues[1].toInt()
                val x = match.groupValues[2].toInt()
                val y = match.groupValues[3].toInt()
                val n = 1 shl z
                assertTrue("瓦片编号越界：${entry.name}", x in 0 until n && y in 0 until n)
                assertEquals("PNG 签名错误：${entry.name}", 0x89504E47.toInt(), readIntBe(bytes, 0))
                val width = readIntBe(bytes, 16)
                val height = readIntBe(bytes, 20)
                assertEquals("瓦片宽度应为 256：${entry.name}", 256, width)
                assertEquals("瓦片高度应为 256：${entry.name}", 256, height)
                tileZooms += z
                tileCount += 1
            }
        }
        assertNotNull("固定样例缺少 manifest.json", manifestJson)
        assertTrue("离线包条目数超过 App 上限", tileCount + 1 <= 80_000)
        assertTrue("离线包解压总量超过 App 上限", totalBytes <= 300L * 1024 * 1024)

        val manifest = AirspaceManifest.parse(manifestJson!!)
        assertEquals(AirspaceManifest.SCHEMA_VERSION, manifest.schema)
        assertEquals("UOM tool contract demo", manifest.name)
        assertEquals("fixture-v1", manifest.version)
        assertEquals(256, manifest.tileSize)
        assertEquals(TileCrs.GCJ02, manifest.crs)
        val layer = manifest.layer("suitable")!!
        assertEquals("suitable", layer.dir)
        assertEquals(6..9, layer.zooms)
        assertEquals("声明级别应与样例实际瓦片级别一致", setOf(6, 7, 8, 9), tileZooms)
        assertNotNull(manifest.bbox)
        assertTrue(manifest.bbox!!.isValid)
        assertNotNull(manifest.style)
        assertEquals(4, tileCount)
    }

    private fun readIntBe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)
}
