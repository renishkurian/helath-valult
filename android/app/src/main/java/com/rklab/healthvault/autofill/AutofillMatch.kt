package com.rklab.healthvault.autofill

import java.net.URI
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin rules for which saved login may be offered where. No Android
 * types here so the rules can be unit-tested on the JVM.
 *
 * Matching is deliberately strict, like Bitwarden / 1Password:
 *  - websites: same base domain ("accounts.google.com" and "m.google.com" share
 *    "google.com"; "evilgoogle.com", "le.com" and "google.com.evil.io" do not;
 *    "alice.github.io" and "bob.github.io" do not);
 *  - apps: only an explicit `androidapp://<package>` URI on the login.
 * Anything else is reachable only through "Search Vault Hub", behind unlock.
 */
object AutofillMatch {

    const val APP_SCHEME = "androidapp://"

    /** Lower-case host without a leading "www.", or null for app URIs / junk. */
    fun hostOf(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s.startsWith(APP_SCHEME, ignoreCase = true)) return null
        val withScheme = if ("://" in s) s else "https://$s"
        val host = runCatching { URI(withScheme).host }.getOrNull() ?: return null
        return host.lowercase().removePrefix("www.").trimEnd('.').takeIf { it.contains('.') }
    }

    fun appPackageOf(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (!s.startsWith(APP_SCHEME, ignoreCase = true)) return null
        return s.substring(APP_SCHEME.length).trim().trimEnd('/').lowercase().takeIf { it.isNotEmpty() }
    }

    /**
     * Suffixes under which each name belongs to a different owner. Two-level
     * country suffixes, plus shared hosting where "alice.github.io" and
     * "mallory.github.io" must never share a login.
     */
    private val PUBLIC_SUFFIXES = setOf(
        "co.in", "net.in", "org.in", "gov.in", "ac.in", "edu.in", "res.in", "firm.in", "gen.in", "ind.in",
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk",
        "com.au", "net.au", "org.au", "edu.au", "gov.au",
        "co.nz", "co.jp", "co.kr", "co.za", "com.br", "com.sg", "com.my", "com.mx", "com.cn", "com.hk",
        "com.tr", "com.sa", "com.pk", "com.bd", "com.ng", "co.id", "com.ph", "com.vn", "com.ar",
        "github.io", "gitlab.io", "blogspot.com", "herokuapp.com", "netlify.app", "vercel.app",
        "pages.dev", "workers.dev", "web.app", "firebaseapp.com", "appspot.com", "azurewebsites.net",
        "cloudfront.net", "onrender.com", "fly.dev", "glitch.me", "repl.co", "wordpress.com",
        "ngrok.io", "ngrok-free.app", "trycloudflare.com", "duckdns.org", "s3.amazonaws.com",
    )

    /** "mail.google.co.in" -> "google.co.in"; "alice.github.io" -> "alice.github.io". */
    fun baseDomain(host: String): String {
        val labels = host.split('.')
        for (take in 3 downTo 2) {
            if (labels.size > take) {
                val suffix = labels.takeLast(take).joinToString(".")
                if (suffix in PUBLIC_SUFFIXES) return labels.takeLast(take + 1).joinToString(".")
            }
        }
        val two = labels.takeLast(2).joinToString(".")
        if (two in PUBLIC_SUFFIXES) return host  // the suffix itself: no sharing
        return two
    }

    /** Same site = same base domain (Bitwarden's default "base domain" rule). */
    fun hostMatches(savedHost: String, pageHost: String): Boolean =
        pageHost == savedHost || baseDomain(pageHost) == baseDomain(savedHost)

    /**
     * True when [uris] (from one saved login) may be offered for this page/app.
     * A web domain wins over the package: a browser's package says nothing
     * about the site being shown.
     */
    fun matches(uris: List<String>, webDomain: String?, packageName: String?): Boolean {
        val page = hostOf(webDomain)
        if (page != null) {
            return uris.mapNotNull { hostOf(it) }.any { hostMatches(it, page) }
        }
        val pkg = packageName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        return uris.mapNotNull { appPackageOf(it) }.any { it == pkg }
    }

    /** The URI to remember a login by, for this page or app. */
    fun uriFor(webDomain: String?, packageName: String?): String? {
        hostOf(webDomain)?.let { return "https://$it" }
        return packageName?.trim()?.takeIf { it.isNotEmpty() }?.let { APP_SCHEME + it }
    }

    // ---------- TOTP (RFC 6238, SHA-1, 6 digits, 30 s) ----------

    fun totp(secretBase32: String, timeMillis: Long = System.currentTimeMillis()): String? {
        val key = base32Decode(secretBase32) ?: return null
        if (key.isEmpty()) return null
        var counter = timeMillis / 1000 / 30
        val msg = ByteArray(8)
        for (i in 7 downTo 0) {
            msg[i] = (counter and 0xff).toByte()
            counter = counter shr 8
        }
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")) }
        val h = mac.doFinal(msg)
        val o = h[h.size - 1].toInt() and 0x0f
        val bin = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or
            ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        return (bin % 1_000_000).toString().padStart(6, '0')
    }

    private fun base32Decode(raw: String): ByteArray? {
        // Accept otpauth:// URIs too: take their secret= parameter.
        val text = if (raw.startsWith("otpauth://", ignoreCase = true)) {
            raw.substringAfter("secret=", "").substringBefore('&')
        } else raw
        val clean = text.uppercase().filter { !it.isWhitespace() && it != '-' }.trimEnd('=')
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in clean) {
            val v = alphabet.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xff)
                bits -= 8
            }
        }
        return out.toByteArray()
    }
}
