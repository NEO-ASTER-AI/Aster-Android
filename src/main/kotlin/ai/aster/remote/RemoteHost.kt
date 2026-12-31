package ai.aster.remote

import android.content.Context
import android.security.KeyChain
import org.json.JSONObject
import java.net.Socket
import java.net.URI
import java.security.Principal
import java.security.KeyStore
import java.security.cert.CertificateFactory
import android.net.Uri
import javax.net.ssl.TrustManagerFactory
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager

// KeyChain keeps the private key in the platform keystore. Only the selected alias is used.
private class DeviceIdentity(context: Context, private val id: String) : X509KeyManager {
    private val key = requireNotNull(KeyChain.getPrivateKey(context, id))
    private val chain = requireNotNull(KeyChain.getCertificateChain(context, id))

    override fun chooseClientAlias(types: Array<String>, issuers: Array<Principal>?, socket: Socket?) =
        id.takeIf { key.algorithm in types }
    override fun getClientAliases(type: String, issuers: Array<Principal>?) =
        arrayOf(id).takeIf { type == key.algorithm }
    override fun getCertificateChain(alias: String): Array<X509Certificate>? = chain.takeIf { alias == id }
    override fun getPrivateKey(alias: String): PrivateKey? = key.takeIf { alias == id }
    override fun chooseServerAlias(type: String, issuers: Array<Principal>?, socket: Socket?): String? = null
    override fun getServerAliases(type: String, issuers: Array<Principal>?): Array<String>? = null
}

class RemoteHost(context: Context, address: String, private val token: String, alias: String?, ca: Uri?) {
    private val endpoint = URI(address).let { origin ->
        require(origin.scheme == "https" && origin.host != null && origin.userInfo == null &&
            origin.query == null && origin.fragment == null && origin.path in listOf("", "/")) {
            "Enter an HTTPS server origin"
        }
        origin.resolve("/v1/call").toURL()
    }
    val addressLabel:String = endpoint.authority
    internal val drafts=mutableMapOf<String,TurnDraft>()
    internal var projectFilter=""
    internal val questionDrafts=mutableMapOf<String,QuestionDraft>()
    fun memory(session:String,op:String,vararg args:Pair<String,Any>): JSONObject {
        val action=JSONObject().put("op",op)
        args.forEach { (key,value) -> action.put(key,value) }
        return call("memory","session" to session,"action" to action)
    }
    private val tls = SSLContext.getInstance("TLS").apply {
        require((alias == null) == (ca == null)) { "Select both server CA and device identity" }
        val trust = ca?.let {
            val certificate = requireNotNull(context.contentResolver.openInputStream(it)).use { input ->
                CertificateFactory.getInstance("X.509").generateCertificate(input)
            }
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("server", certificate)
            }
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(store)
            }.trustManagers
        }
        init(alias?.let { arrayOf(DeviceIdentity(context, it)) }, trust, null)
    }.socketFactory

    fun call(method: String, vararg args: Pair<String, Any>): JSONObject {
        val body = JSONObject().put("method", method)
        args.forEach { (key, value) -> body.put(key, value) }
        return post(body, false)
    }

    fun workspace(session: String, op:String, vararg args:Pair<String,Any>):JSONObject {
        val action=JSONObject().put("op",op)
        args.forEach { (key,value) -> action.put(key,value) }
        return call("workspace","session" to session,"action" to action)
    }

    fun enroll(invitation:Invitation, name:String):JSONObject =
        post(JSONObject().put("id",invitation.id).put("code",invitation.code).put("name",name), true)
            .getJSONObject("data")

    private fun post(body:JSONObject, pairing:Boolean):JSONObject {
        val url=if(pairing) endpoint.toURI().resolve("/v1/pair").toURL() else endpoint
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.sslSocketFactory = tls
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 12000
            connection.requestMethod = "POST"
            connection.doOutput = true
            if(!pairing) connection.setRequestProperty("Authorization", "Bearer " + token)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            check(connection.responseCode == 200) { "HTTP " + connection.responseCode }
            return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }
}
