package dev.strata.files.net.s3

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** AWS Signature Version 4 for S3 requests (header form). */
object SigV4 {
    const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    const val ALGORITHM = "AWS4-HMAC-SHA256"

    /**
     * The `Authorization` header value. [canonicalUri] and [canonicalQuery] are already encoded with [encode] and
     * [query]; [headers] are the headers to sign, any case (the host header included).
     */
    fun authorization(
        method: String,
        canonicalUri: String,
        canonicalQuery: String,
        headers: Map<String, String>,
        payloadHash: String,
        amzDate: String,
        region: String,
        accessKey: String,
        secretKey: ByteArray,
        service: String = "s3",
    ): String {
        val signed = headers.entries.map { (k, v) -> k.lowercase() to v.trim().replace(Regex(" +"), " ") }.sortedBy { it.first }
        val signedNames = signed.joinToString(";") { it.first }
        val canonical = listOf(
            method,
            canonicalUri,
            canonicalQuery,
            signed.joinToString("") { (k, v) -> "$k:$v\n" },
            signedNames,
            payloadHash,
        ).joinToString("\n")
        val day = amzDate.substring(0, 8)
        val scope = "$day/$region/$service/aws4_request"
        val toSign = listOf(ALGORITHM, amzDate, scope, hex(sha256(canonical.toByteArray()))).joinToString("\n")
        var key = hmac("AWS4".toByteArray() + secretKey, day)
        try {
            for (part in listOf(region, service, "aws4_request")) key = hmac(key, part).also { key.fill(0) }
            val signature = hex(hmac(key, toSign))
            return "$ALGORITHM Credential=$accessKey/$scope, SignedHeaders=$signedNames, Signature=$signature"
        } finally {
            key.fill(0)
        }
    }

    /** URI-encodes as AWS wants: everything but `A-Z a-z 0-9 - _ . ~` (and `/` when [keepSlash]). */
    fun encode(s: String, keepSlash: Boolean): String {
        val out = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~' || (keepSlash && ch == '/')) {
                out.append(ch)
            } else {
                out.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
            }
        }
        return out.toString()
    }

    /** Canonical query string: encoded names and values, sorted by name. A null value is written as `name=`. */
    fun query(params: Map<String, String?>): String =
        params.entries.map { (k, v) -> encode(k, false) to encode(v.orEmpty(), false) }
            .sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { (k, v) -> "$k=$v" }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun hmac(key: ByteArray, data: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray())
}
