package com.rklab.healthvault.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.rklab.healthvault.data.remote.VaultUnlockCenter
import com.rklab.healthvault.ui.theme.StampRed
import com.rklab.healthvault.ui.theme.TextGray
import com.rklab.healthvault.ui.theme.VaultGold
import kotlinx.coroutines.launch

/**
 * Put once above the nav graph. Shows the unlock prompt whenever a request hits
 * a vault lock (HTTP 423); the parked request resumes on its own after unlock.
 */
@Composable
fun VaultUnlockDialogHost() {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> VaultUnlockCenter.uiActive = true
                Lifecycle.Event.ON_STOP -> {
                    VaultUnlockCenter.uiActive = false
                    // The app PIN/biometric gate takes over on return; don't leave calls parked.
                    VaultUnlockCenter.cancelAll()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            VaultUnlockCenter.uiActive = true
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            VaultUnlockCenter.uiActive = false
            VaultUnlockCenter.cancelAll()
        }
    }

    val queue by VaultUnlockCenter.queue.collectAsState()
    val challenge = queue.firstOrNull() ?: return
    VaultUnlockDialog(challenge)
}

@Composable
private fun VaultUnlockDialog(challenge: VaultUnlockCenter.Challenge) {
    val scope = rememberCoroutineScope()
    var code by remember(challenge.key) { mutableStateOf("") }
    var busy by remember(challenge.key) { mutableStateOf(false) }
    var error by remember(challenge.key) { mutableStateOf<String?>(null) }
    var info by remember(challenge.key) { mutableStateOf<String?>(null) }
    val canUnlock = challenge.authenticator || challenge.email

    fun submit() {
        if (busy || code.isBlank()) return
        busy = true
        error = null
        scope.launch {
            error = VaultUnlockCenter.unlock(challenge, code)
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) VaultUnlockCenter.cancel(challenge) },
        title = { Text("Unlock ${challenge.label}") },
        text = {
            Column {
                Text(challenge.message, color = TextGray, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                if (!canUnlock) {
                    Text(
                        "No unlock method is set up. Turn on the authenticator or outbound email on the website.",
                        color = StampRed,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { v -> code = v.filter { it.isDigit() }.take(8) },
                        label = {
                            Text(
                                when {
                                    challenge.authenticator && challenge.email -> "Authenticator or emailed code"
                                    challenge.authenticator -> "Authenticator code"
                                    else -> "Emailed code"
                                }
                            )
                        },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (challenge.email) {
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                error = null
                                scope.launch {
                                    val err = VaultUnlockCenter.sendEmailCode(challenge)
                                    if (err == null) info = "Code sent to your email." else error = err
                                    busy = false
                                }
                            }
                        ) { Text("Email me a code", color = VaultGold) }
                    }
                    info?.let { Text(it, color = TextGray, style = MaterialTheme.typography.bodySmall) }
                    error?.let { Text(it, color = StampRed, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            if (canUnlock) {
                TextButton(enabled = !busy && code.length >= 6, onClick = { submit() }) {
                    if (busy) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.height(18.dp))
                    else Text("Unlock", color = VaultGold)
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { VaultUnlockCenter.cancel(challenge) }) { Text("Cancel") }
        }
    )
}
