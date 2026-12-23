package com.example.phoneagent

import org.json.JSONObject

data class Verdict(val confirm: Boolean = false, val reason: String = "", val blockMsg: String? = null)

/**
 * Local safety gate. It runs on EVERY action, independently of what the model says, so a prompt-injected
 * or confused model still cannot pay, delete or send without your tap. It is a safety net, not a guarantee:
 * it reads labels, view IDs and screen context, so unusual or unlabeled controls can still slip through.
 * Use "ask before every tap" in Settings for maximum caution.
 */
object Safety {
    private const val L = "(?<![\\p{L}\\p{N}])"
    private const val R = "(?![\\p{L}\\p{N}])"
    private fun rx(words: String) = Regex("$L($words)$R", RegexOption.IGNORE_CASE)

    private val MONEY = rx(
        "pay|pay now|buy|buy now|purchase|place order|place your order|order now|checkout|check out|subscribe|donate|send money|transfer|withdraw|top up|add funds|confirm payment|complete order|upgrade|" +
            "pagar|comprar|suscribirse|donar|transferir|payer|acheter|commander|abonner|bezahlen|kaufen|jetzt kaufen|spenden|pagare|acquista|ordina|pague|compre"
    )
    private val SEND = rx(
        "send|post|publish|tweet|reply|share|submit|forward|invite|call|dial|" +
            "enviar|publicar|compartir|responder|llamar|envoyer|publier|partager|répondre|appeler|senden|posten|teilen|antworten|anrufen|inviare|condividi|rispondi|chiamare|compartilhar|ligar"
    )
    private val DESTROY = rx(
        "delete|remove|erase|wipe|clear (all|data|storage|cache|history|chat|conversation)|reset|factory|format|uninstall|empty (trash|bin)|discard|deactivate|close account|unlink|sign out|log out|logout|revoke|" +
            "eliminar|borrar|quitar|restablecer|desinstalar|supprimer|effacer|réinitialiser|désinstaller|löschen|entfernen|zurücksetzen|deinstallieren|elimina|cancella|ripristina|disinstalla|excluir|apagar|redefinir|desinstalar"
    )
    private val SECURITY = rx(
        "device admin|screen lock|install unknown|unknown sources|unknown apps|developer options|play protect|accessibility|biometric|fingerprint|face unlock|encryption|certificate|backup"
    )
    private val CHECKOUT_CTX = rx(
        "order summary|payment method|place your order|total due|order total|card number|cvv|billing address|confirm purchase|confirm order|subscription|free trial|renews|transfer to|recipient"
    )
    private val PROCEED = rx("continue|next|confirm|ok|yes|done|submit|place|complete|finish|agree|accept|proceed|authorize|approve|allow")
    private val CONFIRMISH = Regex("^\\s*(ok|yes|confirm|continue|proceed|allow|agree|accept|done)\\s*$", RegexOption.IGNORE_CASE)
    private val IRREVERSIBLE = rx("can't be undone|cannot be undone|permanently|irreversible|are you sure|no se puede deshacer|irréversible|nicht rückgängig")
    private val SENSITIVE_PKG = Regex("bank|wallet|pay|finance|paypal|venmo|cash|revolut|trading|invest|crypto|coinbase|zelle|stripe|klarna|wise", RegexOption.IGNORE_CASE)
    private val SYSTEM_PROMPT_PKG = Regex("packageinstaller|permissioncontroller|devicepolicy|settings\\.intelligence", RegexOption.IGNORE_CASE)
    private val MESSAGING_PKG = Regex("whatsapp|telegram|messag|sms|mms|signal|\\.gm\\b|mail|outlook|slack|discord|teams|viber|wechat|instagram|facebook|twitter|linkedin|snapchat", RegexOption.IGNORE_CASE)
    private val CARDISH = Regex("(?:\\d[ -]?){13,19}")

    /** Pure text classifier (unit-tested). Returns a human-readable reason, or null if nothing looks risky. */
    fun scan(text: String): String? {
        if (text.isBlank()) return null
        val t = text.take(80)
        return when {
            MONEY.containsMatchIn(text) -> "This looks like a payment or purchase: “$t”"
            DESTROY.containsMatchIn(text) -> "This looks like it deletes or resets something: “$t”"
            SEND.containsMatchIn(text) -> "This looks like it sends, posts, shares or calls: “$t”"
            SECURITY.containsMatchIn(text) -> "This touches security or system-access settings: “$t”"
            else -> null
        }
    }

    fun check(type: String, a: JSONObject, snap: Snapshot, modelReason: String?, ownPkg: String): Verdict {
        val mutating = type in setOf("click", "long_click", "tap_xy", "type", "swipe")
        if (mutating && snap.pkg == ownPkg) {
            return Verdict(blockMsg = "BLOCKED: that screen is the Phone Agent app itself. Press home or open another app.")
        }
        val checkout = CHECKOUT_CTX.containsMatchIn(snap.text)
        var reason: String? = null
        when (type) {
            "click", "long_click" -> {
                val id = a.optInt("id", -1)
                val signal = snap.signalOf(id)
                val label = snap.labelOf(id)
                reason = scan(signal)
                if (reason == null && CONFIRMISH.matches(label) && IRREVERSIBLE.containsMatchIn(snap.text)) {
                    reason = "You are confirming a warning that says this can't be undone"
                }
                if (reason == null && checkout && (PROCEED.containsMatchIn(signal) || label.isBlank())) {
                    reason = "This screen looks like a checkout or payment step"
                }
                if (reason == null && SYSTEM_PROMPT_PKG.containsMatchIn(snap.pkg) && PROCEED.containsMatchIn(signal)) {
                    reason = "This is a system install or permission prompt"
                }
                if (reason == null && label.isBlank() && SENSITIVE_PKG.containsMatchIn(snap.pkg)) {
                    reason = "Unlabeled control inside a payments/banking app"
                }
            }
            "tap_xy" -> {
                val x = a.optInt("x"); val y = a.optInt("y")
                val signal = snap.signalAt(x, y)
                reason = scan(signal)
                if (reason == null && signal.isBlank() &&
                    (checkout || SENSITIVE_PKG.containsMatchIn(snap.pkg) || MESSAGING_PKG.containsMatchIn(snap.pkg) || SYSTEM_PROMPT_PKG.containsMatchIn(snap.pkg))
                ) {
                    reason = "A blind tap in a sensitive screen or app (nothing readable at that spot)"
                }
            }
            "swipe" -> {
                reason = when {
                    SENSITIVE_PKG.containsMatchIn(snap.pkg) -> "A swipe inside a banking or payment app can change or submit a transaction"
                    MESSAGING_PKG.containsMatchIn(snap.pkg) -> "A swipe inside a messaging or social app can send, archive or delete content"
                    SYSTEM_PROMPT_PKG.containsMatchIn(snap.pkg) -> "A swipe on a system installation or permission screen can change device access"
                    SECURITY.containsMatchIn(snap.text) -> "A swipe on a security or privacy settings screen can change device protections"
                    else -> null
                }
            }
            "type" -> {
                val id = a.optInt("id", -1)
                if (snap.element(id)?.password == true) {
                    return Verdict(blockMsg = "BLOCKED: password field. Use ask_user so the user types it themselves.")
                }
                if (CARDISH.containsMatchIn(a.optString("text"))) {
                    reason = "The text looks like a card or account number"
                } else if (a.optBoolean("submit") && (MESSAGING_PKG.containsMatchIn(snap.pkg) || checkout)) {
                    reason = "Pressing Enter here may send a message or submit a form"
                }
            }
        }
        if (reason == null && !modelReason.isNullOrBlank()) reason = modelReason
        if (reason == null && Store.approval == 1 && mutating) reason = "You chose to approve every tap and keystroke"
        return Verdict(confirm = reason != null, reason = reason ?: "")
    }
}
