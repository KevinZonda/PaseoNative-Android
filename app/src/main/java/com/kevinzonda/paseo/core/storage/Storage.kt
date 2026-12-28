package com.kevinzonda.paseo.core.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.objects
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.json.JSONArray

/**
 * Credentials, private device identities and drafts stay in the local app sandbox, sealed at rest.
 */
class Storage(context: Context) {
    val prefs = context.getSharedPreferences("native", Context.MODE_PRIVATE)
    private val key by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey("paseo.v1", null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore")
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                                "paseo.v1",
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                            )
                            .setKeySize(256)
                            .setBlockModes("GCM")
                            .setEncryptionPaddings("NoPadding")
                            .build()
                    )
                }
                .generateKey()
    }

    internal val cipher = DeviceCipher { key }

    fun save(name: String, data: String) {
        if (data.isEmpty()) {
            prefs.edit().remove(name).apply()
            return
        }
        prefs.edit().putString(name, cipher.encrypt(name, data.toByteArray()).b64()).apply()
    }

    fun load(name: String): String {
        val data = prefs.getString(name, null)?.bytes64() ?: return ""
        return cipher.decrypt(name, data).decodeToString()
    }

    fun hosts() = JSONArray(load("hosts").ifBlank { "[]" }).objects().map { Host.read(it) }

    fun store(hosts: List<Host>) = save("hosts", JSONArray(hosts.map { it.encode() }).toString())
}
