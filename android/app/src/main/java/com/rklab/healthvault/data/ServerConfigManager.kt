package com.rklab.healthvault.data

import android.content.Context
import com.rklab.healthvault.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Holds the user-configured server base URL (e.g. "https://bucket.rklab.online/"
 * or "https://marketmind.rklab.online/health-vault-api/"), set from the
 * in-app server setup screen — same idea as Immich's "configure server"
 * flow. Stored in plain SharedPreferences (synchronous, and not sensitive —
 * unlike the JWT, a server address alone isn't a secret) so it can be read
 * synchronously from the network interceptor without blocking on DataStore.
 */
class ServerConfigManager(context: Context) {

    private val prefs = context.getSharedPreferences("healthvault_server_config", Context.MODE_PRIVATE)

    init {
        // Installs that kept the old built-in LAN default move to the public server.
        if (prefs.getString(KEY_URL, null) == OLD_DEFAULT_URL) {
            prefs.edit().putString(KEY_URL, BuildConfig.DEFAULT_SERVER_URL).apply()
        }
    }

    fun getServerUrl(): String? = prefs.getString(KEY_URL, null)

    fun isConfigured(): Boolean = !getServerUrl().isNullOrBlank()

    fun setServerUrl(rawUrl: String) {
        prefs.edit().putString(KEY_URL, normalize(rawUrl)).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_URL).apply()
    }

    /**
     * Ensures a scheme and a trailing slash. A bare domain gets https
     * ("bucket.rklab.online" -> "https://bucket.rklab.online/"); a LAN IP or
     * localhost gets http ("192.168.0.50:8000" -> "http://192.168.0.50:8000/").
     */
    fun normalize(input: String): String {
        var url = input.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            val host = url.substringBefore('/').substringBefore(':')
            val local = host == "localhost" || host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) || host.endsWith(".local")
            url = (if (local) "http://" else "https://") + url
        }
        if (!url.endsWith("/")) url += "/"
        return url
    }

    /**
     * One-off connectivity check against {url}/health. Uses its own throwaway
     * OkHttpClient — deliberately doesn't touch the saved config or the
     * app-wide Retrofit client, so testing a candidate URL never affects
     * in-flight requests elsewhere in the app.
     */
    suspend fun testConnection(rawUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val url = normalize(rawUrl)
            val client = OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder().url("${url}health").get().build()
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) Result.success(Unit)
                else Result.failure(Exception("Server responded with ${response.code}"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        private const val KEY_URL = "server_base_url"
        private const val OLD_DEFAULT_URL = "http://192.168.0.50:8000/"
    }
}
