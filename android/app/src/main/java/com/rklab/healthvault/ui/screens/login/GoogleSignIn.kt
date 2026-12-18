package com.rklab.healthvault.ui.screens.login

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential

/** Result of asking Google for an ID token on this phone. */
sealed class GoogleIdResult {
    data class Token(val idToken: String) : GoogleIdResult()
    data object Cancelled : GoogleIdResult()
    data class Failed(val message: String) : GoogleIdResult()
}

/**
 * Shows Google's account picker and returns an ID token for [serverClientId]
 * (the server's web OAuth client). [context] must be an Activity context.
 */
suspend fun requestGoogleIdToken(context: Context, serverClientId: String): GoogleIdResult {
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(GetSignInWithGoogleOption.Builder(serverClientId).build())
        .build()
    return try {
        val cred = CredentialManager.create(context).getCredential(context, request).credential
        if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            GoogleIdResult.Token(GoogleIdTokenCredential.createFrom(cred.data).idToken)
        } else {
            GoogleIdResult.Failed("Google returned an unexpected sign-in type")
        }
    } catch (e: GetCredentialCancellationException) {
        GoogleIdResult.Cancelled
    } catch (e: NoCredentialException) {
        GoogleIdResult.Failed("No Google account on this phone. Add one in Android Settings → Accounts.")
    } catch (e: GetCredentialException) {
        // Most often: this app's package + signing key isn't registered as an
        // Android client in the server's Google Cloud project.
        GoogleIdResult.Failed("Google sign-in isn't available: ${e.message ?: e.type}")
    } catch (e: Exception) {
        GoogleIdResult.Failed("Google sign-in failed: ${e.message ?: "unknown error"}")
    }
}

private val GoogleShape = RoundedCornerShape(18.dp)

@Composable
fun OrDivider() {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(Color.White.copy(alpha = 0.12f)))
        Text("  or  ", color = Color.White.copy(alpha = 0.45f), fontSize = 12.sp)
        Box(Modifier.weight(1f).height(1.dp).background(Color.White.copy(alpha = 0.12f)))
    }
}

@Composable
fun GoogleButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(GoogleShape)
            .background(Color.White)
            .border(1.dp, Color(0xFFDADCE0), GoogleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Simple "G" mark; avoids shipping Google's logo asset.
        Box(
            Modifier.size(22.dp).clip(CircleShape).background(Color(0xFF4285F4)),
            contentAlignment = Alignment.Center
        ) { Text("G", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.width(12.dp))
        Text(text, color = Color(0xFF1F1F1F), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}
