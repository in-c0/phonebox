package carry

/** What Carry can do without asking the model. */
sealed interface Act {
    data class Open(val app: App) : Act
    data class Tap(val label: String) : Act
    data class Type(val text: String) : Act
    data class Scroll(val dir: String) : Act
    data class Global(val what: String) : Act   // home, back, recents, notifications
    data object Stop : Act
    data class NoApp(val name: String) : Act    // "open X" where X is not an installed app
}
data class App(val label: String, val pkg: String, val system: Boolean = false)

/**
 * Direct commands, English and Korean. Returns null for anything not plainly one action, and the model takes it.
 * Deliberately narrow: a wrong reflex is worse than a slow answer.
 */
object Reflex {
    private val ALIAS = mapOf(
        "유튜브" to "youtube", "카톡" to "kakaotalk", "카카오톡" to "kakaotalk", "크롬" to "chrome", "지메일" to "gmail",
        "인스타" to "instagram", "인스타그램" to "instagram", "설정" to "settings", "카메라" to "camera", "갤러리" to "gallery",
        "사진" to "gallery", "photos" to "gallery", "지도" to "maps", "구글 지도" to "maps", "시계" to "clock", "계산기" to "calculator",
        "캘린더" to "calendar", "달력" to "calendar", "전화" to "phone", "메시지" to "messages", "넷플릭스" to "netflix", "스포티파이" to "spotify",
    )
    private val GLOBAL = mapOf(
        "home" to setOf("home", "go home", "home screen", "go to home screen", "홈", "홈으로", "홈 화면", "홈으로 가", "홈으로 가 줘", "홈 화면으로"),
        "back" to setOf("back", "go back", "뒤로", "뒤로 가", "뒤로 가 줘", "이전", "이전으로"),
        "recents" to setOf("recents", "recent apps", "show recent apps", "최근 앱", "최근 앱 보여 줘"),
        "notifications" to setOf("notifications", "show notifications", "open notifications", "알림", "알림 보여 줘", "알림창", "알림창 열어 줘"),
    )
    private val STOP = setOf("stop", "cancel", "stop it", "never mind", "멈춰", "그만", "취소", "중지", "스톱")
    private val SCROLL = listOf(
        "down" to Regex("^(scroll|go|page) down$|^(아래로|밑으로)( (스크롤|내려|내려 줘|스크롤 해 줘))?$|^(스크롤 )?내려 줘?$"),
        "up" to Regex("^(scroll|go|page) up$|^위로( (스크롤|올려|올려 줘|스크롤 해 줘))?$|^(스크롤 )?올려 줘?$"),
        "left" to Regex("^scroll left$|^왼쪽으로( 스크롤)?$"),
        "right" to Regex("^scroll right$|^오른쪽으로( 스크롤)?$"),
    )
    private val COMPOUND = Regex("\\b(and|then|after|before|if|when)\\b|,| (하고|해서|다음에|그리고|그다음|면) |(고|서) ")
    private val OPEN = listOf(Regex("^(?:please )?(?:open|launch|start)(?: up)?(?: the)? (.+?)(?: app)?(?: please)?$"),
        Regex("^(.+?)(?: 앱)?(?:을|를)? ?(?:열어|켜|실행해|실행 해|틀어)(?: ?줘| ?주세요)?$"), Regex("^go to (.+)$"))
    private val TAP = listOf(Regex("^(?:tap|press|click|select|choose)(?: on)?(?: the)? (.+?)(?: button)?$"),
        Regex("^(.+?)(?: 버튼)?(?:을|를)? ?(?:눌러|클릭해|클릭 해|선택해)(?: ?줘| ?주세요)?$"))
    private val TYPE = listOf(Regex("^(?:type|write|enter)(?: in)? (.+)$", RegexOption.IGNORE_CASE), Regex("^(.+?)(?:이라고|라고) ?(?:입력해|써|적어|쳐)(?: ?줘| ?주세요)?$"))

    /** What speech recognition wrote, without its [notes] and without the same sentence over and over. */
    fun clean(heard: String): String {
        val t = heard.replace(Regex("\\[[^]]*]|\\([^)]*\\)"), "").replace("\uFFFD", "").trim()
        val parts = t.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        if (parts.size < 2) return t
        val same = parts.dropLast(1).all { key(it) == key(parts[0]) } && key(parts[0]).startsWith(key(parts.last()))
        return if (same) parts[0] else t
    }
    fun norm(s: String) = s.lowercase().replace(Regex(" ?(주세요|줄래)"), "줘").replace(Regex("[.!?…\"'“”]"), " ").replace(Regex("(해|가|어|아|려|러|와)줘"), "$1 줘").replace(Regex("\\s+"), " ").trim()

    fun parse(said: String, apps: List<App>): Act? {
        val t = norm(said)
        if (t.isEmpty()) return null
        if (t in STOP) return Act.Stop
        GLOBAL.forEach { (k, v) -> if (t in v) return Act.Global(k) }
        SCROLL.forEach { (d, r) -> if (r.matches(t)) return Act.Scroll(d) }
        // dictated text may hold "and" or commas, so typing is checked before the compound rule
        TYPE.forEach { r -> r.find(said.trim().trimEnd('.'))?.let { return Act.Type(it.groupValues[1].trim('"', '\'', '“', '”', ' ')) } }
        if (COMPOUND.containsMatchIn(t)) return null
        for (r in OPEN) r.find(t)?.let { m -> app(m.groupValues[1], apps)?.let { return Act.Open(it) } }
        // A short name that fits no app is answered at once. The model would spend minutes to find the same.
        OPEN[0].find(t)?.let { m -> if (m.groupValues[1].split(" ").size <= 2) return Act.NoApp(m.groupValues[1]) }
        OPEN[1].find(t)?.let { m -> if (m.groupValues[1].split(" ").size <= 2) return Act.NoApp(m.groupValues[1]) }
        for (r in TAP) r.find(t)?.let { return Act.Tap(it.groupValues[1].trim()) }
        return null
    }

    /** Safe to act on without waiting for more words. Dictation and names to tap may go on after a pause. */
    fun whole(said: String, apps: List<App>) = when (parse(said, apps)) { is Act.Open, is Act.Global, is Act.Scroll, Act.Stop -> true; else -> false }

    /**
     * Exact name, then alias, then a name that starts with it, then one that sounds nearly the same ("camara"). Several apps
     * of the same name: the one that came with the phone. Otherwise two candidates mean none.
     */
    fun app(name: String, apps: List<App>): App? {
        val q = norm(name); val names = listOfNotNull(q, ALIAS[q]).map { key(it) }.filter { it.isNotEmpty() }
        fun one(l: List<App>) = l.singleOrNull() ?: l.filter { it.system }.singleOrNull()
        for (n in names) apps.filter { key(it.label) == n }.let { l -> if (l.isNotEmpty()) return one(l) ?: l.first() }
        for (n in names) if (n.length >= 3) apps.filter { key(it.label).startsWith(n) }.let { l -> one(l)?.let { return it } }
        for (n in names) if (n.length >= 5) apps.filter { far(key(it.label), n) <= if (n.length >= 8) 2 else 1 }.let { l -> one(l)?.let { return it } }
        return null
    }
    /** Edit distance. */
    private fun far(a: String, b: String): Int { var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) { val next = IntArray(b.length + 1); next[0] = i; for (k in 1..b.length) next[k] = minOf(row[k] + 1, next[k - 1] + 1, row[k - 1] + if (a[i - 1] == b[k - 1]) 0 else 1); row = next }
        return row[b.length] }
    fun key(s: String) = norm(s).replace(" ", "")
}
