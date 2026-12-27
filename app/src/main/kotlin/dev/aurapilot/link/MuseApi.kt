package dev.aurapilot.link

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class Vm(val id: String, val token: String, val isDefault: Boolean)

/** What pairing gave this device. [refreshPending]: a refresh went out and its answer never arrived. */
data class Credentials(
    val nodeId: String, val accessToken: String, val refreshToken: String, val savedAtMs: Long,
    val preferredVm: String = "", val refreshPending: Boolean = false,
) {
    fun json(): JSONObject = JSONObject().put("node", nodeId).put("access", accessToken).put("refresh", refreshToken)
        .put("saved", savedAtMs).put("vm", preferredVm).put("pending", refreshPending)
    override fun toString() = "Credentials($nodeId)" // never the tokens

    companion object {
        fun from(json: JSONObject) = Credentials(json.getString("node"), json.getString("access"),
            json.getString("refresh"), json.getLong("saved"), json.optString("vm"), json.optBoolean("pending"))
    }
}

/** The account side of Muse. Hosts are fixed: tokens must not follow a name that pairing or a redirect supplies. */
class MuseApi(private val base: HttpUrl = API.toHttpUrl()) {
    /** Also used for the WebSocket. Redirects are off because every request carries a token. */
    val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS).minWebSocketMessageToCompress(Long.MAX_VALUE).build()

    /** The machines to connect to and the HTTP status. */
    fun vms(accessToken: String): Pair<List<Vm>, Int> = client.newCall(request("fetch_vms", "Bearer $accessToken").build())
        .execute().use { response ->
            val list = if (response.isSuccessful) JSONObject(response.body.string()).optJSONArray("vm_list") else null
            (0 until (list?.length() ?: 0)).mapNotNull { list!!.optJSONObject(it) }.mapNotNull { vm ->
                val token = vm.optString("vm_auth_token")
                val id = vm.optString("vm_id").ifEmpty { hostLabel(vm.optString("vm_url")) }
                if (token.isEmpty() || id.isEmpty()) null else Vm(id, token, vm.optBoolean("default"))
            } to response.code
        }

    /**
     * Replaces the token pair. The server takes each refresh token once, so this never retries. Throws IOException
     * when no usable answer came back.
     */
    fun refresh(old: Credentials, sdkToken: String?, now: Long): Pair<Credentials?, Int> {
        val body = JSONObject().put("device_id", old.nodeId).apply { sdkToken?.let { put("sdk_token", it) } }
        val raw = old.refreshToken.substringAfterLast(':')
        return client.newCall(request("device_token/refresh", "Bearer hatch_refresh:$raw").post(body.toString().toRequestBody(JSON)).build())
            .execute().use { response ->
                if (!response.isSuccessful) return null to response.code
                val json = JSONObject(response.body.string()).let { it.optJSONObject("payload") ?: it }
                val access = json.optString("access_token")
                val refresh = json.optString("refresh_token")
                if (access.isEmpty() || refresh.isEmpty()) throw IOException("refresh answer has no tokens")
                old.copy(accessToken = access, refreshToken = refresh, savedAtMs = now, refreshPending = false) to response.code
            }
    }

    /** Starts a sleeping machine. */
    fun wake(accessToken: String, vmId: String): Int = client.newCall(request("vm/wake", "Bearer $accessToken")
        .post(JSONObject().put("vm_id", vmId).toString().toByteArray().toRequestBody(JSON)).build()).execute().use {
            if (!it.isSuccessful) refusal = it.body.string().take(300) // why, never a token
            it.code
        }
    /** What the server said when it last refused to wake the machine. */
    @Volatile var refusal = ""
        private set

    fun socketRequest(vm: Vm): Request {
        val url = "https://$NOISE_HOST/v1/noise".toHttpUrl().newBuilder().addQueryParameter("vm_id", vm.id).build()
        return Request.Builder().url(url).header("Authorization", "Bearer ${vm.token}").header("User-Agent", AGENT).build()
    }

    private fun request(path: String, authorization: String) = Request.Builder()
        .url(base.newBuilder().addPathSegments(path).build())
        .header("Authorization", authorization).header("X-API-Version", "1.0.0").header("User-Agent", AGENT)

    companion object {
        const val API = "https://api.muse.ai"
        const val NOISE_HOST = "hatch.metaaivm.com"
        private const val AGENT = "aura-pilot/0.2.0 (Android)"
        private val JSON = "application/json".toMediaType()

        fun hostAllowed(url: String) = url.isEmpty() || url == API || url == "https://hatch-api.meta.ai"
        fun noiseAllowed(host: String) = host.isEmpty() || host == NOISE_HOST

        fun choose(vms: List<Vm>, preferred: String): Vm? =
            vms.firstOrNull { it.id == preferred } ?: vms.firstOrNull { it.isDefault } ?: vms.firstOrNull()

        private fun hostLabel(url: String) = url.substringAfter("://", "").substringBefore('.', "")
            .takeIf { it.matches(Regex("[A-Za-z0-9-]+")) }.orEmpty()
    }
}
