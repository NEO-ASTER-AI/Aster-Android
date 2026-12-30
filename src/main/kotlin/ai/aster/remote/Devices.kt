package ai.aster.remote

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Invitation(input: String) {
    private val url = Uri.parse(input.trim())
    val origin = url.getQueryParameter("host")
    val id = requireNotNull(url.getQueryParameter("id"))
    val code = requireNotNull(url.getQueryParameter("code"))
    init {
        require(url.scheme == "aster" && url.authority == "pair" && url.path.isNullOrEmpty() &&
            url.fragment == null && url.queryParameterNames.all { it in listOf("host","id","code") &&
            url.getQueryParameters(it).size == 1 } && UUID.fromString(id).toString() == id &&
            code.matches(Regex("[0-9]{6}")))
        origin?.let {
            val server = URI(it)
            require(server.scheme == "https" && server.host != null && server.userInfo == null &&
                server.query == null && server.fragment == null && server.path in listOf("", "/") &&
                (server.port == -1 || server.port in 1..65535))
        }
    }
}

// The origin is part of the authenticated data. Never save administrator credentials.
class Devices(context: Context) {
    private val prefs = context.getSharedPreferences("paired", Context.MODE_PRIVATE)
    private val alias = "aster.paired.devices"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val spec = KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance("AES","AndroidKeyStore").apply { init(spec) }.generateKey()
    }
    fun origins() = prefs.all.keys.sorted()
    fun forget(origin:String) = prefs.edit().remove(origin).apply()
    fun save(origin:String, token:String) {
        require(token.startsWith("aster_") && token.length==70)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        cipher.updateAAD(origin.toByteArray())
        val bytes=cipher.iv+cipher.doFinal(token.toByteArray())
        check(prefs.edit().putString(origin,Base64.encodeToString(bytes,Base64.NO_WRAP)).commit())
    }
    fun read(origin:String):String {
        val bytes=Base64.decode(requireNotNull(prefs.getString(origin,null)),Base64.NO_WRAP)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes,0,12))
        cipher.updateAAD(origin.toByteArray())
        return String(cipher.doFinal(bytes,12,bytes.size-12),Charsets.UTF_8)
    }
}
