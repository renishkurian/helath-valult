package com.rklab.healthvault.autofill

import android.app.assist.AssistStructure
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId

/** The login fields found on a screen, and where it came from. */
data class LoginFields(
    val usernameId: AutofillId?,
    val passwordId: AutofillId?,
    /** A sign-up / change-password form: offer to save, don't fill an old password. */
    val newPassword: Boolean,
    val webDomain: String?,
    val packageName: String?,
) {
    val isEmpty: Boolean get() = usernameId == null && passwordId == null
    val ids: List<AutofillId> get() = listOfNotNull(usernameId, passwordId)
}

object AutofillFields {

    private val USER_WORDS = listOf("user", "login", "email", "e-mail", "mail", "account", "phone", "mobile", "uid", "identifier")
    private val PASS_WORDS = listOf("password", "passwd", "pwd", "passcode")
    private val SKIP_WORDS = listOf("search", "captcha", "otp", "coupon", "promo", "comment", "message", "address", "zip")

    fun parse(structure: AssistStructure): LoginFields {
        var username: AutofillId? = null
        var password: AutofillId? = null
        var newPassword = false
        var webDomain: String? = null
        var lastTextField: AutofillId? = null
        var textBeforePassword: AutofillId? = null

        for (i in 0 until structure.windowNodeCount) {
            walk(structure.getWindowNodeAt(i).rootViewNode) { node ->
                if (webDomain == null && !node.webDomain.isNullOrBlank()) webDomain = node.webDomain
                val id = node.autofillId ?: return@walk
                if (node.autofillType != View.AUTOFILL_TYPE_TEXT) return@walk
                if (node.visibility != View.VISIBLE) return@walk

                val hints = node.autofillHints?.map { it.lowercase() }.orEmpty()
                val html = node.htmlInfo
                val htmlType = html?.attributes?.firstOrNull { it.first == "type" }?.second?.lowercase()
                val autocomplete = html?.attributes?.firstOrNull { it.first == "autocomplete" }?.second?.lowercase().orEmpty()
                val htmlName = html?.attributes
                    ?.filter { it.first == "name" || it.first == "id" }
                    ?.joinToString(" ") { it.second.orEmpty() }.orEmpty().lowercase()
                if (html != null && html.tag?.lowercase() == "input" &&
                    htmlType in setOf("hidden", "submit", "button", "checkbox", "radio")
                ) return@walk

                val words = listOf(
                    node.idEntry.orEmpty(), node.hint.orEmpty(), htmlName,
                    node.contentDescription?.toString().orEmpty(),
                ).joinToString(" ").lowercase()

                val isPassword = hints.any { "password" in it } ||
                    "password" in autocomplete || htmlType == "password" ||
                    isPasswordInputType(node.inputType) ||
                    (PASS_WORDS.any { it in words } && SKIP_WORDS.none { it in words })
                val isUser = !isPassword && (
                    hints.any { it == View.AUTOFILL_HINT_USERNAME.lowercase() || it == View.AUTOFILL_HINT_EMAIL_ADDRESS.lowercase() || "username" in it || "email" in it } ||
                        "username" in autocomplete || "email" in autocomplete || htmlType == "email" ||
                        isEmailInputType(node.inputType) ||
                        (USER_WORDS.any { it in words } && SKIP_WORDS.none { it in words })
                    )

                when {
                    isPassword -> {
                        if ("new-password" in autocomplete || hints.any { "new" in it } || "new" in words || "confirm" in words) {
                            newPassword = true
                        }
                        if (password == null) {
                            password = id
                            textBeforePassword = lastTextField
                        }
                    }
                    isUser && username == null -> username = id
                    else -> lastTextField = id
                }
            }
        }
        // Many login forms label nothing: take the text box right before the password.
        if (username == null && password != null) username = textBeforePassword
        return LoginFields(username, password, newPassword, webDomain, structure.activityComponent?.packageName)
    }

    /** Typed text for [id] in a filled form (used for Save). */
    fun valueOf(structure: AssistStructure, id: AutofillId?): String? {
        if (id == null) return null
        var out: String? = null
        for (i in 0 until structure.windowNodeCount) {
            walk(structure.getWindowNodeAt(i).rootViewNode) { node ->
                if (out == null && node.autofillId == id) {
                    val v = node.autofillValue
                    out = if (v != null && v.isText) v.textValue?.toString() else node.text?.toString()
                }
            }
        }
        return out?.takeIf { it.isNotEmpty() }
    }

    private fun isPasswordInputType(type: Int): Boolean {
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    private fun isEmailInputType(type: Int): Boolean {
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        val variation = type and InputType.TYPE_MASK_VARIATION
        return variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
    }

    private fun walk(node: AssistStructure.ViewNode, visit: (AssistStructure.ViewNode) -> Unit) {
        visit(node)
        for (i in 0 until node.childCount) walk(node.getChildAt(i), visit)
    }
}
