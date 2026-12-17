package com.rklab.healthvault.autofill

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.rklab.healthvault.HealthVaultApp
import com.rklab.healthvault.data.AutofillLogin
import com.rklab.healthvault.data.VaultAutofillStore
import com.rklab.healthvault.ui.screens.lock.PinLockScreen
import com.rklab.healthvault.ui.theme.HealthVaultTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Opened by the system when the user taps a Vault Hub autofill suggestion.
 * Verifies the user (fingerprint / face / screen lock, else the app PIN), then
 * returns the filled values. In "pick" mode it shows a searchable list first.
 */
class AutofillAuthActivity : FragmentActivity() {

    private var usernameId: AutofillId? = null
    private var passwordId: AutofillId? = null
    private var webDomain: String? = null
    private var targetPackage: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usernameId = parcelable(VaultAutofillService.EXTRA_USERNAME_ID)
        passwordId = parcelable(VaultAutofillService.EXTRA_PASSWORD_ID)
        webDomain = intent.getStringExtra(VaultAutofillService.EXTRA_WEB_DOMAIN)
        targetPackage = intent.getStringExtra(VaultAutofillService.EXTRA_PACKAGE)
        // configChanges in the manifest keeps this from being recreated mid-prompt.
        verifyUser { afterUnlock() }
    }

    private fun afterUnlock() {
        when (intent.getStringExtra(VaultAutofillService.EXTRA_MODE)) {
            VaultAutofillService.MODE_FILL -> {
                val id = intent.getStringExtra(VaultAutofillService.EXTRA_LOGIN_ID)
                val login = id?.let { VaultAutofillStore.find(this, it) }
                if (login == null) {
                    Toast.makeText(this, "That login is no longer in Vault Hub", Toast.LENGTH_SHORT).show()
                    cancel()
                } else {
                    deliver(login)
                }
            }
            else -> showPicker()
        }
    }

    // ---------- verification ----------

    private fun verifyUser(onOk: () -> Unit) {
        if (System.currentTimeMillis() < unlockedUntil) {
            onOk()
            return
        }
        val done = {
            unlockedUntil = System.currentTimeMillis() + GRACE_MS
            onOk()
        }
        val allowed = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(allowed) == BiometricManager.BIOMETRIC_SUCCESS) {
            val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done()
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = cancel()
                })
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Autofill with Vault Hub")
                    .setSubtitle("Unlock to fill ${targetLabel()}")
                    .setAllowedAuthenticators(allowed)
                    .build()
            )
            return
        }
        val tokens = (application as HealthVaultApp).repository.tokenManager
        if (tokens.hasAppPin()) {
            setContent {
                HealthVaultTheme {
                    var error by remember { mutableStateOf(false) }
                    PinLockScreen(error = error) { pin ->
                        if (tokens.verifyAppPin(pin)) done() else error = true
                    }
                }
            }
            return
        }
        // No screen lock and no app PIN: nothing stronger to ask for than the
        // phone itself. Still never fill silently: the user tapped a suggestion.
        done()
    }

    // ---------- results ----------

    private fun deliver(login: AutofillLogin) {
        val dataset = VaultAutofillService.filledDataset(login, usernameId, passwordId)
        setResult(Activity.RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset))
        copyTotp(login)
        finish()
    }

    private fun copyTotp(login: AutofillLogin) {
        val secret = login.totp_secret?.takeIf { it.isNotBlank() } ?: return
        val code = AutofillMatch.totp(secret) ?: return
        val clip = ClipData.newPlainText("Verification code", code)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        Toast.makeText(this, "Verification code copied: $code", Toast.LENGTH_LONG).show()
    }

    private fun cancel() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    // ---------- "Search Vault Hub" ----------

    private fun showPicker() {
        val logins = VaultAutofillStore.load(this).sortedBy { it.name.lowercase() }
        val rememberUri = AutofillMatch.uriFor(webDomain, targetPackage)
        setContent {
            HealthVaultTheme {
                LoginPicker(
                    target = targetLabel(),
                    logins = logins,
                    canRemember = rememberUri != null,
                    onPick = { login, link ->
                        if (link && rememberUri != null) {
                            val repo = (application as HealthVaultApp).repository
                            linkScope.launch { runCatching { repo.linkAutofillUri(login.id, rememberUri) } }
                        }
                        deliver(login)
                    },
                    onCancel = { cancel() }
                )
            }
        }
    }

    private fun targetLabel(): String =
        AutofillMatch.hostOf(webDomain)
            ?: targetPackage?.let { VaultAutofillService.appLabel(this, it) ?: it }
            ?: "this app"

    @Suppress("DEPRECATION")
    private fun parcelable(key: String): AutofillId? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(key, AutofillId::class.java)
        else intent.getParcelableExtra(key)

    companion object {
        /** Unlock once, then fill a few forms in a row without re-prompting. */
        private const val GRACE_MS = 2 * 60 * 1000L
        @Volatile private var unlockedUntil = 0L
        private val linkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

@Composable
private fun LoginPicker(
    target: String,
    logins: List<AutofillLogin>,
    canRemember: Boolean,
    onPick: (AutofillLogin, link: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var linkForTarget by remember { mutableStateOf(true) }
    val shown = remember(query, logins) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) logins
        else logins.filter { l ->
            l.name.lowercase().contains(q) || (l.username ?: "").lowercase().contains(q) ||
                l.uris.any { it.lowercase().contains(q) }
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("AUTOFILL", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text("Choose a login", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "For $target. Only fill a login you saved for this site or app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search logins") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (canRemember) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { linkForTarget = !linkForTarget }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = linkForTarget, onCheckedChange = { linkForTarget = it })
                    Text("Suggest this login for $target next time", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (shown.isEmpty()) {
                Text(
                    if (logins.isEmpty()) "No logins yet. Open Vault Hub → Passwords once to load them."
                    else "No login matches “$query”.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp)
                )
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.id }) { login ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { onPick(login, linkForTarget && canRemember) }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                login.name.take(1).uppercase(),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(login.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(
                                    login.username?.takeIf { it.isNotBlank() },
                                    login.uris.firstOrNull()?.let { AutofillMatch.hostOf(it) ?: it }
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
