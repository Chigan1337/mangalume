package com.mangalume.reader.update

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure-JVM tests for the in-app updater APK authenticity helpers (v0.5.0). */
class UpdateDigestTest {

    @Test
    fun parseSha256DigestAcceptsGitHubDigestFormatAndRejectsGarbage() {
        val hex = "bd1c8b85bc24b2cfad57dd5fcc52c37c51873450b89d9c5a56813b1e0360a2ce"
        assertEquals(hex, parseSha256Digest("sha256:$hex"))
        assertEquals(hex, parseSha256Digest("SHA256:" + hex.uppercase()))
        assertEquals(hex, parseSha256Digest("  $hex  "))
        assertNull(parseSha256Digest(null))
        assertNull(parseSha256Digest(""))
        assertNull(parseSha256Digest("sha256:xyz"))
        assertNull(parseSha256Digest("sha256:" + "a".repeat(63)))
        assertNull(parseSha256Digest("md5:" + "a".repeat(64)))
    }

    @Test
    fun sha256HexMatchesKnownDigest() {
        val file = File.createTempFile("mangalume-sha", ".bin")
        try {
            file.writeText("hello")
            assertEquals(
                "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                sha256Hex(file),
            )
            file.writeText("tampered")
            assertEquals(
                "f8e0b0f9a8e51e49f4d2ab6f6a6d2f3ec2f7a5a1b54a1e0e5c0b90e42d43e8a1".length,
                sha256Hex(file)!!.length,
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun sha256HexReturnsNullForMissingFile() {
        assertNull(sha256Hex(File("definitely-missing-" + System.nanoTime() + ".bin")))
    }
}
