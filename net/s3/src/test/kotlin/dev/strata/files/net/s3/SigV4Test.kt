package dev.strata.files.net.s3

import org.junit.Assert.assertEquals
import org.junit.Test

/** Vectors from the AWS S3 documentation, "Signature Calculations for the Authorization Header". */
class SigV4Test {
    private val access = "AKIAIOSFODNN7EXAMPLE"
    private val secret = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY".toByteArray()
    private val date = "20130524T000000Z"

    @Test fun getObjectWithRange() {
        val auth = SigV4.authorization(
            "GET", "/test.txt", "",
            mapOf("Host" to "examplebucket.s3.amazonaws.com", "Range" to "bytes=0-9", "x-amz-content-sha256" to SigV4.EMPTY_SHA256, "x-amz-date" to date),
            SigV4.EMPTY_SHA256, date, "us-east-1", access, secret,
        )
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, " +
                "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            auth,
        )
    }

    @Test fun listObjectsWithQuery() {
        val auth = SigV4.authorization(
            "GET", "/", SigV4.query(mapOf("max-keys" to "2", "prefix" to "J")),
            mapOf("host" to "examplebucket.s3.amazonaws.com", "x-amz-content-sha256" to SigV4.EMPTY_SHA256, "x-amz-date" to date),
            SigV4.EMPTY_SHA256, date, "us-east-1", access, secret,
        )
        assertEquals("34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7", auth.substringAfter("Signature="))
    }

    @Test fun encoding() {
        assertEquals("a%20b/c%2Bd~_.-%C3%A9%21%2A%27%28%29", SigV4.encode("a b/c+d~_.-é!*'()", keepSlash = true))
        assertEquals("a%2Fb", SigV4.encode("a/b", keepSlash = false))
        assertEquals("a=&b=2&list-type=2", SigV4.query(mapOf("list-type" to "2", "b" to "2", "a" to null)))
    }
}
