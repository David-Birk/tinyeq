package com.tinyeq

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/** Was nach dem Koppeln bleibt: Zertifikat des Rechners (SHA-256) und der Schlüssel dieses Geräts, beide als Hex. */
data class HostKey(val fingerprint: String, val key: String)

/**
 * App-Seite des Koppelns: SRP-6a (RFC 5054, 2048 Bit, SHA-256), Gegenstück zu `src/auth.rs`.
 * Beide Seiten beweisen, dass sie die PIN kennen, ohne sie zu verraten. Der Beweis enthält das
 * gesehene Zertifikat, damit sich niemand dazwischensetzen kann.
 */
class PairingProof(
    pin: String,
    saltHex: String,
    daemonPublicHex: String,
    private val fingerprint: ByteArray,
    secret: ByteArray = ByteArray(64).also { SecureRandom().nextBytes(it) },
) {
    private val shared: ByteArray
    val public: String
    val proof: String

    init {
        val a = BigInteger(1, secret)
        val ourPublic = G.modPow(a, N)
        val theirPublic = BigInteger(1, daemonPublicHex.unhex())
        require(theirPublic.mod(N).signum() != 0) { "Ungültiger Wert vom Rechner" }
        val x = number(sha256(saltHex.unhex() + sha256("tinyeq:$pin".toByteArray())))
        val k = number(sha256(N.bytes() + ByteArray(N.bytes().size - 1) + G.bytes()))
        val u = number(sha256(ourPublic.bytes() + theirPublic.bytes()))
        shared = (theirPublic - k * G.modPow(x, N)).mod(N).modPow(a + u * x, N).bytes()
        public = ourPublic.bytes().hex()
        proof = prove("app").hex()
    }

    /** Kannte auch der Rechner die PIN? */
    fun accepts(daemonProof: String): Boolean =
        runCatching { MessageDigest.isEqual(daemonProof.unhex(), prove("daemon")) }.getOrDefault(false)

    private fun prove(role: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(shared, "HmacSHA256"))
        doFinal(role.toByteArray() + fingerprint)
    }

    private companion object {
        val G: BigInteger = BigInteger.valueOf(2)
        val N = BigInteger(
            "AC6BDB41324A9A9BF166DE5E1389582FAF72B6651987EE07FC3192943DB56050A37329CBB4A099ED8193E0757767A13DD52312AB4B03310D" +
                "CD7F48A9DA04FD50E8083969EDB767B0CF6095179A163AB3661A05FBD5FAAAE82918A9962F0B93B855F97993EC975EEAA80D740ADBF4FF74" +
                "7359D041D5C33EA71D281E446B14773BCA97B43A23FB801676BD207A436C6481F1D2B9078717461A5B9D32E688F87748544523B524B0D57D" +
                "5EA77A2775D2ECFA032CFBDBF52FB3786160279004E57AE6AF874E7303CE53299CCC041C7BC308D82A5698F3A8D0C38271AE35F8E9DBFBB6" +
                "94B5C803D89F7AE435DE236D525F54759B65E372FCD68EF20FA7111F9E4AFF73",
            16,
        )

        fun number(bytes: ByteArray) = BigInteger(1, bytes)

        /** Ohne das Vorzeichen-Byte, das Java bei gesetztem oberstem Bit voranstellt. */
        fun BigInteger.bytes(): ByteArray = toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.drop(1).toByteArray() else it }
    }
}

/**
 * Das Zertifikat des Rechners ist selbst signiert. Statt einer Zertifizierungsstelle zählt der
 * beim Koppeln gemerkte Fingerabdruck; ohne [expected] wird er nur notiert und dann per PIN bestätigt.
 */
class HostTrust(private val expected: String?) : X509TrustManager {
    @Volatile var seen: String? = null
        private set

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val fingerprint = sha256(chain[0].encoded).hex()
        seen = fingerprint
        if (expected != null && fingerprint != expected) throw CertificateException("Anderer Rechner als beim Koppeln")
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    /** Eigener SSLContext je Verbindung, damit keine Sitzung ohne diese Prüfung fortgesetzt wird. */
    fun applyTo(http: OkHttpClient): OkHttpClient {
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@HostTrust), null) }
        return http.newBuilder()
            .sslSocketFactory(context.socketFactory, this)
            .hostnameVerifier { _, _ -> true } // der Fingerabdruck sagt mehr als der Name
            .build()
    }
}

/** Verschlüsselt [HostKey]s mit einem Schlüssel, der den Android-Keystore nie verlässt. */
object KeyVault {
    private const val ALIAS = "tinyeq-hosts"
    private const val IV_SIZE = 12

    fun seal(key: HostKey): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val sealed = cipher.doFinal("${key.fingerprint}:${key.key}".toByteArray())
        return Base64.getEncoder().encodeToString(cipher.iv + sealed)
    }

    /** Null, wenn es nicht (mehr) lesbar ist, etwa nach dem Umzug auf ein neues Handy. */
    fun open(sealed: String): HostKey? = runCatching {
        val bytes = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        val (fingerprint, key) = String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE)).split(":")
        HostKey(fingerprint, key)
    }.getOrNull()

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }
}

private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

internal fun String.unhex(): ByteArray {
    require(length % 2 == 0) { "Ungültige Hex-Zahl" }
    return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
