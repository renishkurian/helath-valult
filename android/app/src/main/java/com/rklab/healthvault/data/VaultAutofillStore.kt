package com.rklab.healthvault.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.rklab.healthvault.data.model.VaultItemOut

data class AutofillLogin(
    val id: String,
    val name: String,
    val username: String?,
    val password: String?,
    val uris: List<String>,
    val totp_secret: String? = null
)

object VaultAutofillStore {
    private const val PREFS = "vault_autofill_cache"
    private const val KEY = "logins"
    private val gson = Gson()

    private fun prefs(context: Context) = EncryptedSharedPreferences.create(
        context,
        PREFS,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun save(context: Context, items: List<VaultItemOut>) {
        val logins = items.filter { it.item_type == "login" && it.deleted_at == null }.map {
            AutofillLogin(it.id, it.name, it.username, it.password, it.uris, it.totp_secret)
        }
        prefs(context).edit().putString(KEY, gson.toJson(logins)).apply()
    }

    fun load(context: Context): List<AutofillLogin> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        val type = object : TypeToken<List<AutofillLogin>>() {}.type
        return runCatching { gson.fromJson<List<AutofillLogin>>(raw, type) }.getOrNull().orEmpty()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).apply()
    }

    fun find(context: Context, id: String): AutofillLogin? = load(context).firstOrNull { it.id == id }

    /** Strict site/app match; see [com.rklab.healthvault.autofill.AutofillMatch]. */
    fun matches(login: AutofillLogin, webDomain: String?, packageName: String?): Boolean =
        com.rklab.healthvault.autofill.AutofillMatch.matches(login.uris, webDomain, packageName)
}
