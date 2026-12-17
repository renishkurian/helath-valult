package com.rklab.healthvault.data.remote

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.rklab.healthvault.data.ServerConfigManager
import com.rklab.healthvault.data.TokenManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Vault locks (Password Vault / Document Vault / Health documents, and single
 * 2FA-protected items) are switched on from the website. When one is on, the
 * server answers that area's API calls with HTTP 423 until the client sends a
 * short-lived unlock token in `X-Vault-Unlock`.
 *
 * [VaultUnlockInterceptor] attaches every live token to outgoing calls. On a
 * 423 it parks the call, raises a [Challenge] for the UI (see
 * VaultUnlockDialogHost), and replays the call once the user unlocks, so
 * screens get their data without knowing locks exist. If no UI is in the
 * foreground (background sync), the 423 is passed through untouched.
 */
object VaultUnlockCenter {

    data class Challenge(
        /** "module:locker" or "item:locker:<id>"; one prompt per key. */
        val key: String,
        val module: String? = null,
        val itemKind: String? = null,
        val itemId: String? = null,
        val label: String,
        val message: String,
        val authenticator: Boolean,
        val email: Boolean,
    )

    private data class Grant(val token: String, val expiresAtMs: Long)

    private val grants = ConcurrentHashMap<String, Grant>()
    private val waiters = ConcurrentHashMap<String, CompletableFuture<Boolean>>()
    private val dismissedUntil = ConcurrentHashMap<String, Long>()

    private val _queue = MutableStateFlow<List<Challenge>>(emptyList())
    /** Challenges waiting for the user; the dialog shows the first. */
    val queue: StateFlow<List<Challenge>> = _queue.asStateFlow()

    /** True while an activity with the unlock dialog host is started. */
    @Volatile var uiActive: Boolean = false

    private const val WAIT_SECONDS = 180L
    private const val DISMISS_COOLDOWN_MS = 30_000L

    private val gson = Gson()
    private val JSON = "application/json; charset=utf-8".toMediaType()
    @Volatile private var client: OkHttpClient? = null
    @Volatile private var tokenManager: TokenManager? = null

    /** Called once from [RetrofitClient.create]. */
    fun init(tokenManager: TokenManager, serverConfig: ServerConfigManager) {
        this.tokenManager = tokenManager
        // A separate client: unlock calls must never queue behind the parked
        // requests they are meant to release (OkHttp's per-host limit is 5).
        client = OkHttpClient.Builder()
            .addInterceptor(DynamicBaseUrlInterceptor(serverConfig))
            .addInterceptor(AuthInterceptor(tokenManager))
            .authenticator(TokenRefreshAuthenticator(tokenManager, serverConfig))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun liveTokens(): List<String> {
        val now = System.currentTimeMillis()
        grants.entries.removeIf { it.value.expiresAtMs <= now }
        return grants.values.map { it.token }
    }

    /** True when a live unlock token exists for [module] (passwords / locker / health). */
    fun isUnlocked(module: String): Boolean {
        val g = grants["module:$module"] ?: return false
        return g.expiresAtMs > System.currentTimeMillis()
    }

    fun clear() {
        grants.clear()
        dismissedUntil.clear()
        cancelAll()
    }

    /** Blocks the calling OkHttp thread until the user unlocks, cancels or times out. */
    internal fun awaitUnlock(challenge: Challenge): Boolean {
        if (!uiActive) return false
        val until = dismissedUntil[challenge.key]
        if (until != null && until > System.currentTimeMillis()) return false
        val future = waiters.computeIfAbsent(challenge.key) {
            _queue.update { q -> if (q.any { it.key == challenge.key }) q else q + challenge }
            CompletableFuture<Boolean>()
        }
        return try {
            future.get(WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (_: Exception) {
            finish(challenge.key, false)
            false
        }
    }

    fun cancel(challenge: Challenge) {
        dismissedUntil[challenge.key] = System.currentTimeMillis() + DISMISS_COOLDOWN_MS
        finish(challenge.key, false)
    }

    fun cancelAll() {
        waiters.keys.toList().forEach { finish(it, false) }
        _queue.value = emptyList()
    }

    private fun finish(key: String, ok: Boolean) {
        waiters.remove(key)?.complete(ok)
        _queue.update { q -> q.filterNot { it.key == key } }
    }

    /** Verifies [code] with the server. Returns null on success, else an error message. */
    suspend fun unlock(challenge: Challenge, code: String): String? = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            addProperty("code", code.trim())
            addProperty("method", "auto")
            if (challenge.itemId != null) {
                addProperty("kind", challenge.itemKind)
                addProperty("item_id", challenge.itemId)
            } else {
                addProperty("module", challenge.module)
            }
        }
        val path = if (challenge.itemId != null) "auth/vault-lock/item-unlock" else "auth/vault-lock/unlock"
        try {
            post(path, body).use { res ->
                val text = res.body?.string().orEmpty()
                if (!res.isSuccessful) return@withContext errorDetail(text) ?: "Invalid code"
                val json = JsonParser.parseString(text).asJsonObject
                val token = json.get("unlock_token")?.asString.orEmpty()
                if (token.isBlank()) return@withContext "Server did not return an unlock token"
                val ttl = json.get("expires_in_seconds")?.asLong ?: 900L
                // Renew a little early so a call is never sent with a token about to lapse.
                grants[challenge.key] = Grant(token, System.currentTimeMillis() + (ttl - 30).coerceAtLeast(30) * 1000)
                dismissedUntil.remove(challenge.key)
                finish(challenge.key, true)
                null
            }
        } catch (e: Exception) {
            e.message ?: "Network error"
        }
    }

    /** Asks the server to email a one-time code. Returns null on success, else an error. */
    suspend fun sendEmailCode(challenge: Challenge): String? = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            if (challenge.itemId != null) {
                addProperty("kind", challenge.itemKind)
                addProperty("item_id", challenge.itemId)
            } else {
                addProperty("module", challenge.module)
            }
        }
        val path = if (challenge.itemId != null) "auth/vault-lock/item-email" else "auth/vault-lock/email"
        try {
            post(path, body).use { res ->
                if (res.isSuccessful) null else errorDetail(res.body?.string().orEmpty()) ?: "Could not send code"
            }
        } catch (e: Exception) {
            e.message ?: "Network error"
        }
    }

    private fun post(path: String, body: JsonObject): Response {
        val c = client ?: error("VaultUnlockCenter not initialised")
        val req = Request.Builder()
            .url("http://localhost/$path")
            .post(gson.toJson(body).toRequestBody(JSON))
            .build()
        return c.newCall(req).execute()
    }

    private fun errorDetail(text: String): String? = runCatching {
        val d = JsonParser.parseString(text).asJsonObject.get("detail")
        when {
            d == null || d.isJsonNull -> null
            d.isJsonPrimitive -> d.asString
            d.isJsonObject -> d.asJsonObject.get("message")?.asString
            else -> null
        }
    }.getOrNull()

    /** Parses a 423 body into a challenge, or null if it is not a vault lock. */
    internal fun parseChallenge(text: String): Challenge? = runCatching {
        val d = JsonParser.parseString(text).asJsonObject.getAsJsonObject("detail") ?: return null
        val code = d.get("code")?.asString
        val methods = d.getAsJsonObject("methods")
        val totp = methods?.get("authenticator")?.asBoolean ?: false
        val email = methods?.get("email")?.asBoolean ?: false
        val label = d.get("label")?.asString ?: "Vault"
        val message = d.get("message")?.asString ?: "$label is locked."
        when (code) {
            "vault_locked" -> {
                val module = d.get("module")?.asString ?: return null
                Challenge("module:$module", module = module, label = label, message = message,
                    authenticator = totp, email = email)
            }
            "item_locked" -> {
                val kind = d.get("kind")?.asString ?: return null
                val id = d.get("item_id")?.asString ?: return null
                Challenge("item:$kind:$id", itemKind = kind, itemId = id, label = label, message = message,
                    authenticator = totp, email = email)
            }
            else -> null
        }
    }.getOrNull()
}

class VaultUnlockInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var response = chain.proceed(withTokens(chain.request()))
        // A locked item inside a locked vault needs two unlocks: allow a couple of rounds.
        repeat(MAX_ROUNDS) {
            if (response.code != 423) return response
            val challenge = VaultUnlockCenter.parseChallenge(response.peekBody(64L * 1024).string())
                ?: return response
            if (!VaultUnlockCenter.awaitUnlock(challenge)) return response
            response.close()
            response = chain.proceed(withTokens(chain.request()))
        }
        return response
    }

    private fun withTokens(request: Request): Request {
        val tokens = VaultUnlockCenter.liveTokens()
        if (tokens.isEmpty()) return request
        return request.newBuilder().header("X-Vault-Unlock", tokens.joinToString(",")).build()
    }

    private companion object {
        const val MAX_ROUNDS = 3
    }
}
