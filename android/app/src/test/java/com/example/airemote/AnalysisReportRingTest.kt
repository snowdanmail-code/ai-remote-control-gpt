package com.example.airemote

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class AnalysisReportRingTest {
    @Test fun boundedRotationAndRestart() {
        val dir=Files.createTempDirectory("analysis-ring").toFile()
        try {
            val ring=AnalysisReportRing(dir,256)
            repeat(20) { assertTrue(ring.append("event-$it "+ "x".repeat(80))) }
            val rows=AnalysisReportRing(dir,256).read()
            assertTrue(rows.last().startsWith("event-19 "))
            assertFalse(rows.any { it.startsWith("event-0 ") })
            assertTrue(dir.listFiles()!!.sumOf { it.length() }<=512)
            assertFalse(ring.append("x".repeat(257)))
        } finally { dir.deleteRecursively() }
    }
    @Test fun secretsAndMultilineRejected() {
        val dir=Files.createTempDirectory("analysis-redaction").toFile()
        try {
            val ring=AnalysisReportRing(dir,256)
            assertFalse(ring.append("Bearer example-secret"))
            assertFalse(ring.append("access_token=secret"))
            assertFalse(ring.append("password=secret"))
            assertFalse(ring.append("line\nline"))
            assertTrue(ring.append("STOP; authorization revoked"))
            assertEquals(listOf("STOP; authorization revoked"),AnalysisReportRing(dir,256).read())
        } finally { dir.deleteRecursively() }
    }
}
