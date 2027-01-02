package com.fitapp.nativeapp.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.util.Base64
import javax.security.auth.x500.X500Principal

internal const val HTTPS_LIMIT = 16 * 1024
internal const val LOOPBACK_IP = "127.0.0.1"
private const val SKI = "2.5.29.14"
private const val AKI = "2.5.29.35"
private const val SAN = "2.5.29.17"
private const val EKU = "2.5.29.37"

internal fun loopbackPort(origin: String): Int {
    val port = origin.substringAfterLast(':').toInt()
    require(port in 1024..65535 && origin == "https://$LOOPBACK_IP:$port")
    return port
}

@Serializable
private data class HttpsDescription(
    val schema: Int,
    val roundId: String,
    val applicationId: String,
    val apiOrigin: String,
    val channel: String,
    val caDer: String,
    val leafDer: String,
    val caSha256: String,
    val leafSha256: String,
    val notBefore: Long,
    val notAfter: Long,
)

internal class IsolatedCertificates private constructor(
    val port: Int,
    val ca: X509Certificate,
    val leaf: X509Certificate,
    val leafSha256: String,
    val notBefore: Long,
    val notAfter: Long,
) {
    companion object {
        fun parse(bytes: ByteArray, sha256: String, expectedRound: String, expectedOrigin: String): IsolatedCertificates {
            require(bytes.size in 1..HTTPS_LIMIT && apkDigest(bytes) == sha256)
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            val description = Json.decodeFromString<HttpsDescription>(text)
            // One byte representation also excludes duplicate fields, aliases and non-decimal times.
            require(Json.encodeToString(description) == text)
            with(description) {
                require(schema == 1 && roundId == expectedRound && roundId.matches(Regex("[0-9a-f]{32}")))
                require(applicationId == REPAIR9_ID && channel == "stable" && apiOrigin == expectedOrigin)
                val port = loopbackPort(apiOrigin)
                val ca = certificate(caDer, caSha256, root = true)
                val leaf = certificate(leafDer, leafSha256, root = false)
                require(!leaf.publicKey.encoded.contentEquals(ca.publicKey.encoded) &&
                    leaf.issuerX500Principal == ca.subjectX500Principal)
                leaf.verify(ca.publicKey)
                require(leaf.notBefore >= ca.notBefore && leaf.notAfter <= ca.notAfter)
                require(notBefore > 0 && notBefore < notAfter &&
                    notBefore >= leaf.notBefore.time / 1000L && notAfter <= leaf.notAfter.time / 1000L)
                return IsolatedCertificates(port, ca, leaf, leafSha256, notBefore, notAfter)
            }
        }
    }
}

private fun certificate(base64: String, sha256: String, root: Boolean): X509Certificate {
    val der = Base64.getDecoder().decode(base64)
    require(der.size in 1..4096 && Base64.getEncoder().encodeToString(der) == base64 && apkDigest(der) == sha256)
    val input = der.inputStream()
    val cert = CertificateFactory.getInstance("X.509").generateCertificate(input) as X509Certificate
    require(input.available() == 0 && cert.encoded.contentEquals(der))
    require(cert.version == 3 && cert.serialNumber.signum() > 0)
    require(cert.notAfter.time - cert.notBefore.time in 1L..7L * 86_400_000L)
    // The same named P-256, uncompressed SPKI encoding as the manifest key parser.
    val key = cert.publicKey
    require(cert.sigAlgOID == "1.2.840.10045.4.3.2" && key is ECPublicKey && key.encoded.size == 91 &&
        Base64.getEncoder().encodeToString(key.encoded).startsWith("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE"))
    require(cert.criticalExtensionOIDs == setOf("2.5.29.19", "2.5.29.15"))
    require(cert.basicConstraints == if (root) 0 else -1)
    val usage = requireNotNull(cert.keyUsage)
    require(usage.indices.filter { usage[it] } == listOf(if (root) 5 else 0))
    val optional = cert.nonCriticalExtensionOIDs.orEmpty()
    if (root) {
        require(cert.subjectX500Principal == X500Principal("CN=fit-h1-root") &&
            cert.issuerX500Principal == cert.subjectX500Principal && optional.all { it == SKI })
        cert.verify(key)
    } else {
        require(cert.subjectX500Principal == X500Principal("CN=$LOOPBACK_IP"))
        require(optional.containsAll(setOf(SAN, EKU)) && optional.all { it in setOf(SKI, AKI, SAN, EKU) })
        require(cert.extendedKeyUsage == listOf("1.3.6.1.5.5.7.3.1"))
        require(cert.subjectAlternativeNames?.singleOrNull() == listOf(7, LOOPBACK_IP))
        // Some providers print an IPv4-mapped IPv6 SAN like IPv4. Require the four-byte address.
        require(cert.getExtensionValue(SAN).contentEquals(byteArrayOf(4, 8, 48, 6, 0x87.toByte(), 4, 127, 0, 0, 1)))
    }
    return cert
}
