package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackagesTest {
    private fun files() = linkedMapOf(
        "graph.json" to "{\"id\":\"x\"}".toByteArray(),
        "templates/s1.png" to byteArrayOf(1, 2, 3)
    )

    private fun manifest(f: Map<String, ByteArray>) =
        PackageManifest(PackageManifest.KIND_SHARE, "Demo", "1.0.0", "example-author", "MIT").sealed(f)

    @Test
    fun zipRoundTripAndChecksumVerifies() {
        val f = files()
        val m = manifest(f)
        val all = f + (PackageArchive.MANIFEST to Json.stringify(m.toJson()).toByteArray())
        val zip = PackageArchive.write(all)
        assertArrayEquals(zip, PackageArchive.write(all)) // deterministic
        val back = PackageArchive.read(zip)
        assertEquals(all.keys, back.keys)
        val m2 = PackageManifest.fromJson(Json.parseObject(String(back.getValue(PackageArchive.MANIFEST))))
        assertEquals(m, m2)
        val v = PackageVerifier.verify(m2, back)
        assertEquals(ChecksumStatus.VERIFIED, v.status)
        assertTrue(v.ok)
    }

    @Test
    fun tamperingIsDetected() {
        val f = files()
        val m = manifest(f)
        val tampered = f + ("templates/s1.png" to byteArrayOf(9))
        val v = PackageVerifier.verify(m, tampered)
        assertEquals(ChecksumStatus.MISMATCH, v.status)
        assertFalse(v.ok)
        val missing = PackageVerifier.verify(m, mapOf("graph.json" to f.getValue("graph.json")))
        assertTrue(missing.problems.any { it.contains("missing") })
        val badAggregate = PackageVerifier.verify(m.copy(checksum = "00"), f)
        assertEquals(ChecksumStatus.MISMATCH, badAggregate.status)
    }

    @Test
    fun unverifiedAndCodeFilesAreFlagged() {
        val f = files() + ("run.sh" to "echo".toByteArray())
        val v = PackageVerifier.verify(null, f)
        assertEquals(ChecksumStatus.UNVERIFIED, v.status)
        assertEquals(listOf("run.sh"), v.codeFiles)
        val v2 = PackageVerifier.verify(manifest(files()), f)
        assertEquals(listOf("run.sh"), v2.undeclared)
    }

    private fun rawZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return bos.toByteArray()
    }

    @Test
    fun rejectsTraversalAndOversize() {
        for (bad in listOf("../evil.txt", "a/../../evil.txt")) {
            try {
                PackageArchive.read(rawZip(bad to byteArrayOf(1)))
                fail("accepted $bad")
            } catch (e: IllegalArgumentException) { /* expected */ }
        }
        try {
            PackageArchive.read(rawZip("big.bin" to ByteArray(2000)), PackageArchive.Limits(maxEntryBytes = 1000))
            fail("accepted oversize")
        } catch (e: IllegalArgumentException) { /* expected */ }
        try {
            PackageArchive.read(rawZip("a" to ByteArray(10), "b" to ByteArray(10)), PackageArchive.Limits(maxEntries = 1))
            fail("accepted too many")
        } catch (e: IllegalArgumentException) { /* expected */ }
    }

    @Test
    fun stripsGithubArchiveRoot() {
        val files = PackageArchive.read(rawZip("repo-main/pipeline/a.json" to "{}".toByteArray(), "repo-main/image/a.png" to byteArrayOf(1)))
        assertEquals(setOf("pipeline/a.json", "image/a.png"), files.keys)
    }

    @Test
    fun manifestValidation() {
        for (bad in listOf("""{"format":"other"}""", """{"format":"musebridge-package","format_version":99,"kind":"share"}""",
            """{"format":"musebridge-package","format_version":1,"kind":"weird"}""")) {
            try {
                PackageManifest.fromJson(Json.parseObject(bad))
                fail("accepted $bad")
            } catch (e: IllegalArgumentException) { /* expected */ }
        }
        val m = PackageManifest.fromJson(Json.parseObject(
            """{"format":"musebridge-package","format_version":1,"kind":"maa","name":"X","apps":["com.example.game","not a pkg"],
               "resolution":[1920,1080],"entries":[{"name":"Daily","entry":"Start"},{"name":"bad"}]}"""))
        assertEquals(listOf("com.example.game"), m.apps)
        assertEquals(1920 to 1080, m.resolution)
        assertEquals(listOf(PackageEntry("Daily", "Start")), m.entries)
    }

    @Test
    fun sensitiveKeyScan() {
        val o = Json.parse("""{"name":"x","steps":[{"token":"abc"}],"auth":{"password":"p"},"empty":{"secret":""}}""")
        val keys = PackageSafety.sensitiveKeys(o)
        assertTrue(keys.contains("steps[0].token"))
        assertTrue(keys.contains("auth"))
        assertTrue(keys.contains("auth.password"))
        assertFalse(keys.any { it.contains("secret") })
        assertTrue(PackageSafety.sensitiveKeys(Json.parse("""{"text":"OK","name":"Daily"}""")).isEmpty())
    }

    @Test
    fun urlResolution() {
        assertEquals("https://github.com/example-org/demo-pkg/archive/HEAD.zip", PackageUrls.resolve("https://github.com/example-org/demo-pkg"))
        assertEquals("https://github.com/example-org/demo-pkg/archive/v1.2.zip", PackageUrls.resolve("https://github.com/example-org/demo-pkg/tree/v1.2"))
        assertEquals("https://github.com/example-org/demo-pkg/archive/HEAD.zip", PackageUrls.resolve("https://github.com/example-org/demo-pkg.git"))
        val rel = "https://github.com/example-org/demo-pkg/releases/download/v1/demo.zip"
        assertEquals(rel, PackageUrls.resolve(rel))
        assertTrue(PackageUrls.isInsecure("http://192.0.2.10:8000/p.zip"))
        assertEquals("192.0.2.10:8000", PackageUrls.host("http://192.0.2.10:8000/p.zip"))
        try {
            PackageUrls.resolve("file:///etc/passwd")
            fail("accepted file url")
        } catch (e: IllegalArgumentException) { /* expected */ }
    }

    @Test
    fun secretBoxRoundTripAndWrongPassphrase() {
        val box = SecretBox.encrypt("correct horse", "change-me", iterations = 1000)
        val parsed = Json.parseObject(Json.stringify(box))
        assertEquals("change-me", SecretBox.decrypt("correct horse", parsed))
        assertFalse(Json.stringify(box).contains("change-me"))
        try {
            SecretBox.decrypt("wrong passphrase", parsed)
            fail("wrong passphrase accepted")
        } catch (e: IllegalArgumentException) { /* expected */ }
        try {
            SecretBox.encrypt("short", "x")
            fail("short passphrase accepted")
        } catch (e: IllegalArgumentException) { /* expected */ }
    }
}
