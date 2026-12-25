package xin.ctkqiang.internyet.crypto

import java.security.SecureRandom

/**
 * Generates ephemeral anonymous radio callsigns (e.g., "NODE-4F2A") using CSPRNG.
 * Never derives identity from device serials, MAC addresses, or account metadata.
 */
object CallsignGenerator {
    private val secureRandom = SecureRandom()
    private val hexChars = "0123456789ABCDEF".toCharArray()

    fun generate(): String {
        val bytes = ByteArray(2)
        secureRandom.nextBytes(bytes)
        val suffix = CharArray(4)
        suffix[0] = hexChars[(bytes[0].toInt() ushr 4) and 0x0F]
        suffix[1] = hexChars[bytes[0].toInt() and 0x0F]
        suffix[2] = hexChars[(bytes[1].toInt() ushr 4) and 0x0F]
        suffix[3] = hexChars[bytes[1].toInt() and 0x0F]
        bytes.fill(0)
        return "NODE-${String(suffix)}"
    }
}
