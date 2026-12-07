package eu.kanade.translation.recognizer.online

import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Fork: how the app finds the PC server.
 * - The address field takes one or more addresses separated by commas (home Wi-Fi, Tailscale, tunnel); each
 *   one may be just "192.168.0.5" (http:// and port 8777 are added). The first that answers is used.
 * - When none answers (the PC got a new IP from the router), the app asks the Wi-Fi who is the server
 *   (UDP broadcast; servidor.py answers with all its addresses) and saves what it found.
 * - Pairing: on the home network the 6-digit password is traded once (POST /parear) for a long key and an
 *   ntfy channel. Away from home, the server's current tunnel URL is read (encrypted with the key) from
 *   that ntfy channel; the tunnel URL is kept only in memory, never in the address field.
 */
internal object PcServerConnection {
    /**
     * Fork: page reading direction of the open reader ("rtl" for right-to-left manga, also when translated
     * to English; "ltr" for left-to-right), sent so the server orders panels right; null = server decides by language.
     */
    @Volatile
    var readingDirection: String? = null


    const val PORT = 8777
    private const val CHECK_EVERY_MS = 60_000L
    private const val NTFY_BASE = "https://ntfy.sh"

    @Volatile private var working: String? = null

    @Volatile private var checkedAtMs = 0L

    /** Current tunnel URL learned from ntfy (memory only: it changes on every server restart). */
    @Volatile private var remoteUrl: String? = null

    /** "base|password hash" of the last automatic pairing attempt, so a 403/404 is not retried every minute. */
    @Volatile private var lastAutoPairAttempt: String? = null

    private val autoPairLock = Mutex()

    private val remoteLock = Mutex()

    enum class PairResult {
        PAIRED,
        WRONG_PASSWORD,
        FORBIDDEN,
        LOCKED,
        NOT_SUPPORTED,
        NOT_FOUND,
        FAILED,
        ;

        /** Message for the settings screen; [address] is the server just found on the Wi-Fi, if any. */
        fun message(address: String?): String {
            val found = if (address != null) "Servidor achado: $address. " else ""
            return when (this) {
                PAIRED -> "Pareado! Agora funciona fora de casa também."
                WRONG_PASSWORD -> found + "Senha errada. Confira os 6 números na janela do servidor no PC."
                FORBIDDEN -> found + "O servidor só pareia pelo Wi-Fi de casa. Conecte o celular no mesmo Wi-Fi do PC " +
                    "e tente de novo."
                LOCKED -> found + "Muitas tentativas com senha errada. Espere alguns minutos e tente de novo."
                NOT_SUPPORTED -> found + "Este servidor é antigo e não tem pareamento: funciona só no Wi-Fi de casa."
                NOT_FOUND -> "Senha salva. O pareamento acontece quando o celular estiver no Wi-Fi de casa " +
                    "com o servidor ligado."
                FAILED -> found + "Não consegui parear agora. O app tenta de novo sozinho no Wi-Fi de casa."
            }
        }
    }

    fun normalize(address: String): String {
        var s = address.trim().trimEnd('/')
        if (s.isEmpty()) return s
        if (!s.contains("://")) s = "http://$s"
        val scheme = s.substringBefore("://")
        val hostPart = s.substringAfter("://").substringBefore('/')
        val hasPort = hostPart.substringAfterLast(']').contains(':')
        return if (!hasPort && scheme == "http") s.replaceFirst(hostPart, "$hostPart:$PORT") else s
    }

    fun candidates(raw: String): List<String> =
        raw.split(',', ';', ' ', '\n').map(::normalize).filter { it.isNotEmpty() }.distinct()

    /** True for an address that goes through the internet tunnel (slower upload, key-only auth). */
    fun isRemote(base: String): Boolean = base.startsWith("https://", ignoreCase = true)

    /** Value for the Authorization header: the paired key when there is one, else the 6-digit password. */
    fun authorization(preferences: TranslationPreferences): String {
        val key = preferences.ocrPcServerKey().get().trim()
        return if (key.isNotEmpty()) "Bearer $key" else "Bearer ${preferences.ocrPcServerPassword().get().trim()}"
    }

    fun usingKey(preferences: TranslationPreferences): Boolean = preferences.ocrPcServerKey().get().isNotBlank()

    /** The server refused the stored key: drop it so the next contact on the home Wi-Fi pairs again. */
    fun keyRejected(preferences: TranslationPreferences) {
        preferences.ocrPcServerKey().set("")
        lastAutoPairAttempt = null
        remoteUrl = null
        working = null
        logcat(LogPriority.WARN) { "PC OCR server rejected the stored key; will pair again on the home network" }
    }

    /** Base URL of a server that answers, or null. */
    suspend fun resolve(client: OkHttpClient, preferences: TranslationPreferences): String? {
        val list = candidates(preferences.ocrPcServerUrl().get())
        val now = System.currentTimeMillis()
        // away from home the tunnel stays in use for 5 min before trying the home addresses again (each try
        // costs a few seconds of timeouts on one page)
        working?.let {
            val window = if (it == remoteUrl) 5 * CHECK_EVERY_MS else CHECK_EVERY_MS
            if (now - checkedAtMs < window) return it
        }
        val probe = client.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
        // the tunnel is the last resort: at home the LAN address is tried first
        val lastLan = working?.takeUnless { it == remoteUrl }
        for (base in (listOfNotNull(lastLan) + list).distinct()) {
            if (alive(probe, base)) return foundLan(client, preferences, base)
        }
        val found = discover()
        for (base in found) {
            if (alive(probe, base)) {
                // keep what the user typed (e.g. a Tailscale address) and add the new home address in front
                preferences.ocrPcServerUrl().set((found + list).distinct().joinToString(", "))
                return foundLan(client, preferences, base)
            }
        }
        // one ntfy lookup at a time: pages that arrive meanwhile reuse its result
        remoteLock.withLock { resolveRemote(client, preferences) }?.let { return remember(it) }
        working = null
        return null
    }

    fun forget() {
        working = null
    }

    private fun remember(base: String): String {
        working = base
        checkedAtMs = System.currentTimeMillis()
        return base
    }

    /** A home/typed address answered: pair once if there is a password but no key yet. */
    private suspend fun foundLan(client: OkHttpClient, preferences: TranslationPreferences, base: String): String {
        val password = preferences.ocrPcServerPassword().get().trim()
        // several pages resolve at once: only one of them pairs, the others just go on with the password
        if (preferences.ocrPcServerKey().get().isBlank() && password.isNotEmpty() && !isRemote(base) &&
            autoPairLock.tryLock()
        ) {
            try {
                val attempt = "$base|${password.hashCode()}"
                if (attempt != lastAutoPairAttempt && preferences.ocrPcServerKey().get().isBlank()) {
                    lastAutoPairAttempt = attempt
                    val result = runCatching { pair(client, preferences, base, password) }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                        .getOrDefault(PairResult.FAILED)
                    logcat(LogPriority.INFO) { "PC OCR server auto-pairing: $result" }
                }
            } finally {
                autoPairLock.unlock()
            }
        }
        return remember(base)
    }

    /**
     * POST /parear with the 6-digit password. On success stores key + channel and merges the server's
     * addresses into the address field (tunnel URLs are never stored there).
     */
    suspend fun pair(
        client: OkHttpClient,
        preferences: TranslationPreferences,
        base: String,
        password: String,
    ): PairResult {
        if (password.isBlank()) return PairResult.WRONG_PASSWORD
        val http = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url("$base/parear")
            .header("Authorization", "Bearer ${password.trim()}")
            .post(ByteArray(0).toRequestBody())
            .build()
        val (code, body) = runCatching {
            http.newCall(request).await().use { res -> res.code to res.body.string() }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull() ?: return PairResult.FAILED
        return when {
            code == 401 -> PairResult.WRONG_PASSWORD
            code == 403 -> PairResult.FORBIDDEN
            code == 429 -> PairResult.LOCKED
            code == 404 || code == 405 -> PairResult.NOT_SUPPORTED // old server without pairing
            code !in 200..299 -> PairResult.FAILED
            else -> {
                val json = runCatching { JSONObject(body) }.getOrNull() ?: return PairResult.FAILED
                val key = json.optString("chave").trim()
                val channel = json.optString("canal").trim()
                if (key.isEmpty() || channel.isEmpty()) return PairResult.FAILED
                val advertised = json.optJSONArray("enderecos")
                    ?.let { arr -> (0 until arr.length()).map { normalize(arr.optString(it)) } }
                    .orEmpty()
                val typed = candidates(preferences.ocrPcServerUrl().get())
                val merged = (listOf(base) + advertised + typed)
                    .filter { it.isNotEmpty() && !isRemote(it) && !it.contains("trycloudflare", ignoreCase = true) }
                    .distinct()
                preferences.ocrPcServerKey().set(key)
                preferences.ocrPcServerChannel().set(channel)
                if (merged.isNotEmpty()) preferences.ocrPcServerUrl().set(merged.joinToString(", "))
                lastAutoPairAttempt = null
                PairResult.PAIRED
            }
        }
    }

    /**
     * Pairs with the first address (typed or found on the Wi-Fi) that answers. Used by the settings screen.
     * A 403 (address not on the home network) moves on to the next address.
     */
    suspend fun pairNow(client: OkHttpClient, preferences: TranslationPreferences, password: String): PairResult {
        val probe = client.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
        var bases = candidates(preferences.ocrPcServerUrl().get()).filterNot(::isRemote)
        var result = PairResult.NOT_FOUND
        var anyAlive = false
        for (round in 0..1) {
            for (base in bases) {
                if (!alive(probe, base)) continue
                anyAlive = true
                when (val r = pair(client, preferences, base, password)) {
                    PairResult.PAIRED -> {
                        forget()
                        return r
                    }
                    PairResult.WRONG_PASSWORD, PairResult.LOCKED -> return r
                    else -> if (result == PairResult.NOT_FOUND || r == PairResult.FORBIDDEN) result = r
                }
            }
            if (anyAlive || round == 1) break
            // nothing typed answers: ask the Wi-Fi once
            bases = discover().filterNot { it in bases }
        }
        return result
    }

    private suspend fun alive(client: OkHttpClient, base: String): Boolean = runCatching {
        client.newCall(Request.Builder().url("$base/saude").build()).await().use { it.isSuccessful }
    }.getOrDefault(false)

    /** Away from home: tunnel URL published (encrypted) on the paired ntfy channel, if it answers. */
    private suspend fun resolveRemote(client: OkHttpClient, preferences: TranslationPreferences): String? {
        val key = preferences.ocrPcServerKey().get().trim()
        val channel = preferences.ocrPcServerChannel().get().trim()
        if (key.isEmpty() || channel.isEmpty()) return null
        val probe = client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
        remoteUrl?.let { if (alive(probe, it)) return it }
        val url = runCatching { fetchTunnelUrl(client, key, channel) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull()
        if (url == null) {
            logcat(LogPriority.INFO) { "PC OCR server: no tunnel address on the channel" }
            remoteUrl = null
            return null
        }
        if (url == remoteUrl) return null // just failed the probe above
        return if (alive(probe, url)) {
            remoteUrl = url
            url
        } else {
            logcat(LogPriority.INFO) { "PC OCR server: tunnel address did not answer" }
            null
        }
    }

    /** Newest decryptable tunnel URL on the ntfy channel (last 24 h), or null. */
    private suspend fun fetchTunnelUrl(client: OkHttpClient, key: String, channel: String): String? {
        val http = client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url("$NTFY_BASE/$channel/json?poll=1&since=24h").build()
        val body = http.newCall(request).await().use { res ->
            if (!res.isSuccessful) return null
            res.body.string()
        }
        var best: String? = null
        var bestT = Long.MIN_VALUE
        for (line in body.lineSequence()) {
            if (line.isBlank()) continue
            val event = runCatching { JSONObject(line) }.getOrNull() ?: continue
            if (event.optString("event") != "message") continue
            val plain = PcServerTunnelCrypto.decrypt(key, event.optString("message")) ?: continue
            val json = runCatching { JSONObject(plain) }.getOrNull() ?: continue
            val url = json.optString("url").trim().trimEnd('/')
            val t = json.optLong("t", Long.MIN_VALUE)
            if (!url.startsWith("http://") && !url.startsWith("https://")) continue
            if (t >= bestT) {
                bestT = t
                best = url
            }
        }
        return best
    }

    /** Addresses announced by servidor.py on this Wi-Fi (empty when none answers in ~1.5 s). */
    suspend fun discover(): List<String> = withContext(Dispatchers.IO) {
        val found = LinkedHashSet<String>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 1500
                val ask = "NOX-OCR?".toByteArray()
                socket.send(DatagramPacket(ask, ask.size, InetAddress.getByName("255.255.255.255"), PORT))
                val buffer = ByteArray(2048)
                val until = System.currentTimeMillis() + 1500
                while (System.currentTimeMillis() < until) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val json = runCatching { JSONObject(String(packet.data, 0, packet.length)) }.getOrNull() ?: continue
                    if (json.optInt("nox_ocr") != 1) continue
                    // the address the answer came from works on this Wi-Fi for sure: try it first
                    found += normalize(packet.address.hostAddress.orEmpty())
                    val list = json.optJSONArray("enderecos")
                    for (i in 0 until (list?.length() ?: 0)) found += normalize(list!!.getString(i))
                }
            }
        }
        found.filter { it.isNotEmpty() && !isRemote(it) }
    }
}

/**
 * Decrypts the tunnel-URL messages servidor.py publishes on ntfy (HMAC-SHA256 stream cipher + 16-byte tag):
 * k = SHA256(key); raw = nonce(16) | ct | tag(16); tag = HMAC(k, "mac"|nonce|ct)[:16];
 * keystream = HMAC(k, "enc"|nonce|i as 4-byte big endian) for i = 0, 1, ...; plaintext = ct XOR keystream.
 */
internal object PcServerTunnelCrypto {

    private const val NONCE_SIZE = 16
    private const val TAG_SIZE = 16

    /** Plaintext (UTF-8), or null when the message is malformed or was not made with this key. */
    fun decrypt(key: String, message: String): String? {
        val raw = runCatching { Base64.getDecoder().decode(message.trim()) }.getOrNull() ?: return null
        if (raw.size < NONCE_SIZE + TAG_SIZE) return null
        val k = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val nonce = raw.copyOfRange(0, NONCE_SIZE)
        val ct = raw.copyOfRange(NONCE_SIZE, raw.size - TAG_SIZE)
        val tag = raw.copyOfRange(raw.size - TAG_SIZE, raw.size)
        val expected = hmac(k, "mac".toByteArray(Charsets.US_ASCII) + nonce + ct).copyOf(TAG_SIZE)
        if (!MessageDigest.isEqual(expected, tag)) return null
        val out = ByteArray(ct.size)
        var counter = 0
        var offset = 0
        while (offset < ct.size) {
            val block = hmac(k, "enc".toByteArray(Charsets.US_ASCII) + nonce + counter.toBigEndian())
            var j = 0
            while (j < block.size && offset < ct.size) {
                out[offset] = (ct[offset].toInt() xor block[j].toInt()).toByte()
                offset++
                j++
            }
            counter++
        }
        return String(out, Charsets.UTF_8)
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun Int.toBigEndian(): ByteArray = byteArrayOf(
        (this ushr 24).toByte(),
        (this ushr 16).toByte(),
        (this ushr 8).toByte(),
        this.toByte(),
    )
}
