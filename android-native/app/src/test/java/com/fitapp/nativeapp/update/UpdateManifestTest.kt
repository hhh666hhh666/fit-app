package com.fitapp.nativeapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

internal object SignedVectors {
    val directory = File("../../scripts/native-release/vectors")
    private val meta = WireObject.parse(File(directory, "meta.json").readBytes())
    val now = meta.number("now")
    val signer = meta.string("signerSha256")
    val origin = meta.string("apiOrigin")
    val keys = File(directory, "keys.txt").readText().trim()
    val valid = File(directory, "valid.json").readText().trim()
    fun policy(
        epoch: Int = meta.number("trustEpoch").toInt(),
        url: String = origin,
        material: String = keys,
        applicationId: String = meta.string("applicationId"),
    ) = UpdatePolicy(applicationId, url, epoch, signer, material)
    val first = policy().verify(WireObject.parse(valid.toByteArray()), now)
}

class UpdateManifestTest {
    private val policy = SignedVectors.policy()
    private val now = SignedVectors.now

    @Test fun clientAndServerUseTheSameSignedEnvelopes() {
        val valid = SignedVectors.first
        assertEquals(5L, valid.sequence)
        assertEquals("1.0.1", valid.versionName)
        assertEquals("改进训练记录的显示。", valid.notes)
        val bad = SignedVectors.directory.listFiles()!!.filter { it.name.startsWith("invalid-") }
        assertTrue(bad.size >= 15)
        bad.forEach { file ->
            assertThrows(file.name, UpdateException::class.java) {
                policy.verify(WireObject.parse(file.readBytes()), now)
            }
        }
    }

    @Test fun onlyIntegerCodeZeroAndMissingOrNullDataMeanEmpty() {
        val prefix = """{"code":0,"message":"成功","timestamp":1798682221336"""
        assertEquals(null, WireObject.parse("$prefix}".toByteArray()).result())
        assertEquals(null, WireObject.parse("""$prefix,"data":null}""".toByteArray()).result())
        for (bad in listOf(
            """{}""", """{"code":"0"}""", """{"code":00}""", """{"code":+0}""",
            """{"code":0.0}""", """{"code":0e0}""", """{"code":0,}""", """{"code":0} {}""",
            """{"code":0,"data":null,"\u0064ata":null}""", """{"code":0,"data":[]}""",
            """{"code":0,"data":""}""", """{"code":0,"data":{}}""", """{"code":500}""",
            """{"code":0,"message":"\ud800"}""", """{"code":0,"message":"\x23"}""",
            """{"code":0,"data":{"keyId":"id","payload":"AA"}}"""
        )) {
            assertThrows(bad, UpdateException::class.java) {
                WireObject.parse(bad.toByteArray()).result()?.let { policy.verify(it, now) }
            }
        }
        assertThrows(UpdateException::class.java) { WireObject.parse(byteArrayOf(-64, -81)) }
    }

    @Test fun noAmbiguousOriginsOrKeyMappings() {
        val keys = SignedVectors.keys
        val primary = keys.substringBefore(',')
        for (bad in listOf(
            primary, keys + "," + primary, primary + ",alias:" + primary.substringAfter(':'),
            "bad:id", primary.dropLast(1)
        )) {
            assertThrows(IllegalArgumentException::class.java) { SignedVectors.policy(material = bad) }
        }
        for (url in listOf("http://test.invalid","https://test.invalid/", "https://test.invalid:443",
            "https://user@test.invalid", "https://test.invalid?host=foo", "https://test.invalid/api")) {
            assertThrows(IllegalArgumentException::class.java) { SignedVectors.policy(url = url) }
        }
    }

    @Test fun r9RequiresExactIdentityAndCanonicalLoopback() {
        fun r9(url: String) = SignedVectors.policy(url = url, applicationId = REPAIR9_ID)
        for (port in listOf(1024, 65535)) {
            assertEquals(REPAIR9_ID, r9("https://127.0.0.1:$port").applicationId)
        }
        for (origin in listOf(SignedVectors.origin, "https://10.0.2.2:8443", "https://localhost:8443",
            "https://127.0.0.1:01024", "https://127.0.0.1:1023", "https://127.0.0.1:65536",
            "https://127.0.0.1:1024/", "http://127.0.0.1:1024")) {
            assertThrows(IllegalArgumentException::class.java) { r9(origin) }
        }
        for (name in listOf("com.fitapp.nativeapp.d48.updateTest", "x.$REPAIR9_ID", "$REPAIR9_ID.updateTest")) {
            assertThrows(IllegalArgumentException::class.java) {
                SignedVectors.policy(url = "https://127.0.0.1:8443", applicationId = name)
            }
        }
    }

    @Test fun checkBothEncodedLimitsAndExactEnvelopeBytes() {
        val raw = SignedVectors.valid
        val tooLarge = "{" + " ".repeat(MAX_ENVELOPE) + raw.drop(1)
        for (bad in listOf(
            tooLarge, raw.replace("\"payload\":\"", "\"payload\":\"="),
            raw.replace("{", """{"extra":null,"""), raw.replace("{", """{"keyId":"sample",""")
        )) {
            assertThrows(UpdateException::class.java) { policy.verify(WireObject.parse(bad.toByteArray()), now) }
        }
        val spaced = "{ " + raw.drop(1)
        val result = WireObject.parse("""{"code":0,"data": $spaced }""".toByteArray()).result()!!
        val manifest = policy.verify(result, now)
        assertEquals(SignedVectors.first.payloadSha256, manifest.payloadSha256)
        assertEquals(apkDigest(spaced.toByteArray()), manifest.envelopeSha256)
        assertFalse(manifest == SignedVectors.first)
    }

    @Test fun signedIdentityAndIntegersAreExactAndNotesAreTextOnly() {
        val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val primary = "sample:" + Base64.getEncoder().encodeToString(pair.public.encoded)
        val policy = SignedVectors.policy(material = primary + "," + SignedVectors.keys.substringAfter(','))
        val raw = WireObject.parse(SignedVectors.valid.toByteArray())
        val payload = Base64.getUrlDecoder().decode(raw.string("payload")).decodeToString()
        val encoder = Base64.getUrlEncoder().withoutPadding()
        fun signed(text: String, target: UpdatePolicy = policy): UpdateManifest {
            val bytes = text.toByteArray()
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(pair.private)
                update("fit-native-update-v1\u0000".toByteArray())
                update(bytes)
                sign()
            }
            val body = encoder.encodeToString(bytes)
            val sig = encoder.encodeToString(signature)
            val envelope = """{"keyId":"sample","payload":"$body","signature":"$sig"}"""
            return target.verify(WireObject.parse(envelope.toByteArray()), now)
        }

        val loopback = "https://127.0.0.1:8443"
        val old = SignedVectors.policy(url = loopback, material = policy.configuredKeys)
        val r9 = SignedVectors.policy(url = loopback, material = policy.configuredKeys, applicationId = REPAIR9_ID)
        val legacyPayload = payload.replace(policy.apiOrigin, loopback)
        val r9Payload = legacyPayload.replace(UPDATE_TEST_ID, REPAIR9_ID)
        assertEquals(REPAIR9_ID, signed(r9Payload, r9).applicationId)
        assertEquals(UPDATE_TEST_ID, signed(legacyPayload, old).applicationId)
        assertThrows(UpdateException::class.java) { signed(legacyPayload, r9) }
        assertThrows(UpdateException::class.java) { signed(r9Payload, old) }

        val sequence = """"sequence":5"""
        val notes = SignedVectors.first.notes
        assertEquals(Long.MAX_VALUE, signed(payload.replace(sequence, """"sequence":9223372036854775807""")).sequence)
        assertEquals("😀".repeat(2000), signed(payload.replace(notes, "😀".repeat(2000))).notes)
        for (bad in listOf(
            payload.replace(sequence, """"sequence":9223372036854775808"""),
            payload.replace(sequence, """"sequence":5,"\u0073equence":5"""),
            payload.replace("1.0.1", "1.0.01"),
            payload.replace(notes, "😀".repeat(2001)),
            payload.replace(notes, "  "), payload.replace(notes, "<b>update</b>"),
            payload.replace(notes, "https://updates.test.invalid"), payload.replace(notes, "[点击](更新)"),
            payload.replace(notes, "\\u0000"), payload.replace(notes, "\\ud800")
        )) {
            assertThrows(UpdateException::class.java) { signed(bad) }
        }
    }

    @Test fun expiryAndVersionOrder() {
        val target = SignedVectors.first
        target.checkTime(now - 300)
        assertThrows(UpdateException::class.java) { target.checkTime(now - 301) }
        assertThrows(UpdateException::class.java) { target.checkTime(target.expiresAt) }
        assertThrows(UpdateException::class.java) { target.copy(expiresAt = now + 181L * 86400).checkTime(now) }
        assertTrue(newerVersion("1.10.0", "1.9.99"))
        assertFalse(newerVersion("1.9.1", "1.10.0"))
        assertFalse(newerVersion("2.0.0", "2.0.0"))
    }
}
