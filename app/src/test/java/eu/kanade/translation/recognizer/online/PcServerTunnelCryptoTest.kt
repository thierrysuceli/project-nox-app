package eu.kanade.translation.recognizer.online

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Base64

class PcServerTunnelCryptoTest {

    // Generated with Python stdlib (hashlib/hmac/base64) using the servidor.py scheme and nonce = bytes(range(16)).
    private val key = "chave-de-teste-0123456789abcdef"
    private val message = "AAECAwQFBgcICQoLDA0ODxsG0a+u2mlPh+AmNRAiR4PuScLe2g3t1DuPWGNhmnSiIaWT3yXOGBBRgv5vpJQdByNdxpPxG0K6jCCskZh+mtXSWb5+x1eoOmmNnveBug=="
    private val plaintext = """{"url":"https://abc-def-ghi.trycloudflare.com","t":1765000000}"""

    @Test
    fun `decrypts the known vector (two keystream blocks)`() {
        assertEquals(plaintext, PcServerTunnelCrypto.decrypt(key, message))
    }

    @Test
    fun `wrong key fails`() {
        assertNull(PcServerTunnelCrypto.decrypt("outra-chave", message))
    }

    @Test
    fun `tampered ciphertext, tag or nonce fails`() {
        val raw = Base64.getDecoder().decode(message)
        for (index in listOf(0, 15, 16, 30, raw.size - 17, raw.size - 1)) {
            val bad = raw.copyOf()
            bad[index] = (bad[index].toInt() xor 0x01).toByte()
            assertNull(PcServerTunnelCrypto.decrypt(key, Base64.getEncoder().encodeToString(bad)), "byte $index")
        }
    }

    @Test
    fun `malformed input fails`() {
        assertNull(PcServerTunnelCrypto.decrypt(key, "not base64 !!"))
        assertNull(PcServerTunnelCrypto.decrypt(key, Base64.getEncoder().encodeToString(ByteArray(31))))
        assertNull(PcServerTunnelCrypto.decrypt(key, ""))
    }
}
