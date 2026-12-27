package com.global_707.drone_scanner.data.airspace

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AirspaceZipDocumentsTest {

    @Test
    fun `zip 扩展名不区分大小写，未知 MIME 也能识别`() {
        assertTrue(AirspaceZipDocuments.isZipCandidate("UOM适飞空域.ZIP", null))
        assertTrue(AirspaceZipDocuments.isZipCandidate("pack.zip", "application/octet-stream"))
        assertFalse(AirspaceZipDocuments.isZipCandidate("pack.uomcap", "application/octet-stream"))
    }

    @Test
    fun `标准与厂商 zip MIME 都视为候选`() {
        assertTrue(AirspaceZipDocuments.isZipCandidate("download.bin", "application/zip"))
        assertTrue(AirspaceZipDocuments.isZipCandidate("download.bin", "application/x-zip-compressed"))
        assertTrue(AirspaceZipDocuments.isZipCandidate("download.bin", "APPLICATION/X-ZIP"))
        assertFalse(AirspaceZipDocuments.isZipCandidate("photo.jpg", "image/jpeg"))
    }
}
