package carry

/**
 * Things Carry never does by itself: pay, send, post, delete, type secrets, or work inside money and password apps.
 * Checked on every tap and key, whether a reflex or the model chose it. The model reads screens that strangers can
 * write on, so nothing it says can switch this off.
 */
object Guard {
    private val WORDS = Regex("\\b(pay|buy|purchase|order now|place order|checkout|check out|subscribe|donate|transfer|send|post|publish|submit|delete|erase|remove|uninstall|factory reset|reset|sign out|log out|call)\\b", RegexOption.IGNORE_CASE)
    private val KO = listOf("결제", "구매", "주문", "송금", "이체", "보내기", "전송", "게시", "삭제", "구독", "탈퇴", "초기화", "로그아웃", "통화", "제출", "충전하기")
    private val PRICE = Regex("(?:[$€£₩]|A\\$|US\\$)\\s?\\d|\\d[\\d,.]*\\s?(?:원|USD|AUD|KRW)\\b|\\d원")
    private val CLOSED = listOf("bank", "wallet", "spay", "samsungpay", "paypal", "authenticator", "password", "bitwarden", "lastpass", "kakaopay", "toss", "commbank", "nab.", "westpac", "anz.", "revolut", "wise", "coinbase", "binance", "com.android.settings.password")
    private val CHAT = listOf("whatsapp", "kakao.talk", "telegram", "messaging", "mms", "android.gm", "instagram", "discord", "slack", "facebook", "twitter", "line.android", "signal", "outlook", "linkedin")

    /** Null when allowed, otherwise the reason in plain words. */
    fun app(pkg: String): String? = CLOSED.firstOrNull { pkg.lowercase().contains(it) }?.let { "Carry does not work inside payment, banking or password apps" }
    fun tap(label: String, pkg: String): String? = app(pkg) ?: when {
        WORDS.containsMatchIn(label) || KO.any { label.contains(it) } -> "“${label.take(40)}” is yours to press"
        PRICE.containsMatchIn(label) -> "“${label.take(40)}” looks like a purchase; it is yours to press"
        else -> null
    }
    fun type(isPassword: Boolean, pkg: String): String? = app(pkg) ?: if (isPassword) "Carry does not type passwords" else null
    /** True for a reason that came from here, not from a tap that missed. */
    fun isRefusal(why: String) = "yours to press" in why || why.startsWith("Carry does not")
    /** Enter sends in chat apps. */
    fun enter(pkg: String): String? = app(pkg) ?: if (CHAT.any { pkg.lowercase().contains(it) }) "Enter would send the message; it is yours to press" else null
}
