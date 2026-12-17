package carry.body

/**
 * Turns what the owner says about Carry into changes of its [Nature]. Plain rules, English and Korean, no model: it
 * answers at once and works while the model is asleep. Track B's engine can replace it; both end in [Natures.propose].
 */
object Words {
    sealed interface Heard { data class Change(val set: Map<String, Float>, val say: String) : Heard; object Undo : Heard; object Birth : Heard }
    private class Rule(val pattern: Regex, val say: String, val change: (Nature) -> Map<String, Float>)
    private fun re(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private fun Nature.scaled(vararg k: Pair<String, Float>) = k.associate { (n, f) -> val l = Nature.LIMITS.getValue(n); n to (this[n] * f).coerceIn(l.lo, l.hi) }
    private fun Nature.moved(k: String, by: Float): Map<String, Float> { val l = Nature.LIMITS.getValue(k); return mapOf(k to (this[k] + by).coerceIn(l.lo, l.hi)) }

    // Each pattern is a whole sentence (or a part between "and", "but", a comma) about Carry. "Bigger text", "a quiet song" and the like are for the phone.
    private const val KO = "( ?(해|움직여|행동해|있어|다녀|날아|걸어|변해))?( ?(줘|봐|주세요|줄래))?"
    private const val BIT = "(a bit |a little |a lot |much |even )?"
    private val RULES = listOf(
        Rule(re("((move|be|act|behave|walk|fly|jump|play) )?(more )?like (a |an )?(curious )?(cat|kitten)|(호기심 많은 )?고양이(처럼|같이)$KO"), "Light feet, quick starts, always looking") { mapOf("speed" to 1050f, "push" to 6200f, "bounce" to 0f, "squash" to 1.3f, "curiosity" to 2.2f, "energy" to 1.4f, "hop" to .7f, "grip" to 40f) },
        Rule(re("((move|be|act|behave|walk) )?(more )?like (a |an )?(snail|turtle|sloth)|(거북이|달팽이|나무늘보)(처럼|같이)$KO"), "Slow and heavy") { mapOf("speed" to 160f, "push" to 600f, "energy" to .4f, "curiosity" to .6f, "hop" to 0f) },
        Rule(re("(stop|don'?t|do not|quit|no|never) (cover|block|hid|sit|sitt|stand)(e|ing)?( on| over| in front of)?( my| the| any)? (texts?|words?|screen|buttons?)|((you'?re|you are) )(covering|blocking|hiding)( my| the)? (texts?|words?|screen|buttons?)|(글|글자|글씨|텍스트|화면|버튼)(을|를|은|는)?( 위에)?( 좀)? (가리|덮|막|앉)지 ?(마|말아|않게 해)( ?(줘|주세요))?"), "Keeping further away from text") { it.moved("distance", 16f) },
        Rule(re("(don'?t|do not|stop|never) (fall|slip|slid|drop)(e|ing|ping)?( off| down| over)?( (when|if|while) .*\\b(tilt|shake|move|turn|hold)\\w*\\b.*)?|((폰|휴대폰|핸드폰|전화기)(을|를)? )?(기울여도|흔들어도) 안 (떨어지|미끄러지|넘어지)게( ?해)?( ?(줘|주세요))?|((폰|휴대폰|핸드폰|전화기)(을|를)? )?((기울여도|흔들어도|움직여도|기울일 때|흔들 때) )?(떨어지|미끄러지|넘어지)지 ?(마|말아|않게 해)( ?(줘|주세요))?"), "Holding on, however the phone tilts") { mapOf("grip" to 90f) },
        Rule(re("(ignore|don'?t react to|stop reacting to)( the| my| when)?( phone'?s?)? ?(tilt\\w*|shak\\w*|motion|movements?)( of (the|my) phone)?|no gravity|((폰|휴대폰|핸드폰)(을|를|이)? )?(흔들|기울)\\S* (반응하지 ?(마|말아)|무시해)( ?줘)?|중력(을|를)? ?(없애|꺼|끄)( ?줘)?"), "Not minding how the phone moves") { mapOf("gravity" to 0f, "inertia" to 0f) },
        Rule(re("((be|act|move) )?${BIT}(less|not so) (energetic|active|hyper|busy|lively|distracting|much)|((you'?re|you are) )?(being )?too (energetic|active|hyper|busy|lively|distracting)|(stop being|don'?t be) (so|too) (energetic|active|hyper|busy|lively|distracting)|(you'?re |you are |stop )distracting me|calm down|settle down|move less|너무 많이 움직이지 ?(마|말아)( ?줘)?|((be|act) )${BIT}(calm|calmer)|calmer|((좀|더|조금) )*(얌전히|얌전하게|차분히|차분하게|가만히)( 좀)?$KO|((좀|조금) )?덜 (움직여|활발하게|산만하게|까불어|까불게)$KO|너무 (활발해|산만해|정신없어|많이 움직여)"), "Calmer") { it.scaled("energy" to .4f, "curiosity" to .6f, "speed" to .8f) },
        Rule(re("stop moving( around)?|(stay|be|hold|keep) still|don'?t move( around)?|움직이지 ?(마|말아)( ?줘)?"), "Staying where I am") { mapOf("energy" to 0f) },
        Rule(re("((be|act|move) )?${BIT}more (energetic|active|lively|playful)|(be )?${BIT}livelier|play more|move more|((좀|조금) )?더 (활발하게|신나게|까불어|까불게|많이 움직여)$KO"), "Livelier") { it.scaled("curiosity" to 1.5f) + ("energy" to (it["energy"] * 1.8f).coerceIn(.6f, Nature.LIMITS.getValue("energy").hi)) },
        Rule(re("((you'?re|you are) )?(moving |flying )?too fast|((move|fly|go|be) )?${BIT}(more slowly|slower)|slow down|((좀|더|조금) )*(천천히|느리게)$KO|너무 빨라"), "Slower") { it.scaled("speed" to .6f, "push" to .6f) },
        Rule(re("((you'?re|you are) )?(moving |flying )?too slow|((move|fly|go|be) )?${BIT}(more quickly|faster)|speed up|((좀|조금) )?더 (빨리|빠르게)$KO|(빨리|빠르게) (움직여|다녀|날아)( ?(줘|봐))?|너무 느려"), "Faster") { it.scaled("speed" to 1.4f, "push" to 1.5f) },
        Rule(re("((you'?re|you are|your eyes are) )too big|make yourself ${BIT}smaller|((be|get) )?${BIT}smaller|((몸|눈|너)(을|를|은|는)? )((좀|더|조금) )*작게$KO|((좀|더|조금) )*작아져( ?(줘|봐))?|(너|넌|눈이) ?너무 (커|크다)"), "Smaller") { it.scaled("size" to .8f) },
        Rule(re("((you'?re|you are|your eyes are) )too small|make yourself ${BIT}(bigger|larger)|((be|get) )?${BIT}(bigger|larger)|((몸|눈|너)(을|를|은|는)? )((좀|더|조금) )*크게$KO|((좀|더|조금) )*커져( ?(줘|봐))?|(너|넌|눈이) ?너무 작(아|다)"), "Bigger") { it.scaled("size" to 1.25f) },
        Rule(re("(be )?${BIT}(more bouncy|bouncier)|bounce more|((좀|더|조금) )*(통통 )?튀어$KO"), "Bouncier") { it.moved("bounce", .25f) },
    )
    private val EASIER = re("make (your|carry'?s) settings( \\w+)? (easier|simpler|clearer|bigger|larger|less confusing)( to (use|read|understand))?|simplify your settings|your settings are (too )?(confusing|complicated|hard to (use|read|understand))|((네|너의|캐리) )?설정(을|은|이|화면을|화면이)? ((좀|더|조금|너무) )*((쉽게|간단하게|(보기|쓰기) (쉽게|편하게))( ?(만들어|바꿔|해))?( ?(줘|주세요))?|복잡해|어려워)|(네|너의|캐리) 설정(을|은)? ((좀|더|조금) )*크게( ?(만들어|해))?( ?줘)?")
    private val MORE = re("show (me )?(all( of)?|more of|every one of) your settings|(네|너의|캐리) 설정(을)? (전부|모두|자세히) (보여|다 보여)( ?줘)?")
    private val UNDO = re("undo (that|the last) change|undo that|go back to (how you were( before)?|before)|that was better before|revert that|be as (you were )?before|아까가 (더 )?(좋았어|나았어|나아|좋아)|아까처럼( ?해)?( ?줘)?|원래대로 돌아가( ?줘)?")
    /** Also said to the phone. About Carry only right after Carry changed. */
    private val UNDO_SOON = re("undo|revert|as before|되돌려( ?줘)?|취소해( ?줘)?|원래대로( ?해)?( ?줘)?")
    /** Also said about a video, a song or small text. About Carry only right after Carry changed. */
    private val BARE = re("${BIT}(faster|slower|bigger|larger|smaller)|speed up|slow down|too fast|too slow|((좀|더|조금) )*(천천히|느리게|빨리|빠르게)( ?해)?( ?(줘|봐|주세요))?")
    enum class Place { AWAY, ASIDE, BACK }
    private val AWAY = re("go away( now| for now)?|hide( yourself)?( now| for now)?|disappear|leave me alone|get lost|(turn|switch) yourself off|저리(로)? ?가( ?(있어|줘|줄래))?|숨어( ?(있어|줘|줄래))?|사라져( ?(줘|줄래))?|꺼져|안 보이게( ?(해|있어))?( ?줘)?|없어져( ?줘)?")
    private val ASIDE = re("(get|move|go) (out of the way|aside)|move over|(you'?re|you are) in the way|(좀 )?비켜( ?(줘|봐|주세요|줄래))?|(좀 )?옆으로 (가|비켜)( ?(줘|봐|줄래))?")
    private val BACK = re("come (back|here|out)|show yourself|돌아와( ?줘)?|(다시 )?나와( ?(줘|봐))?|이리 ?와( ?(줘|봐))?")
    private fun plain(text: String): String { var t = text.trim().replace('’', '\'').trimEnd('.', '!', '?', ' ').replace(Regex("\\s+"), " "); repeat(3) { t = t.replace(NAME, "") }; return t }
    /** Where the owner wants Carry to be, when that is the whole sentence. */
    fun place(text: String): Place? = plain(text).let { if (AWAY.matches(it)) Place.AWAY else if (ASIDE.matches(it)) Place.ASIDE else if (BACK.matches(it)) Place.BACK else null }
    private val BIRTH = re("be (yourself|like new) again|start over as (you|yourself)|처음(처럼|으로 돌아가)( ?(해))?( ?줘)?")
    private val NAME = re("^((hey|ok|okay) )?(carry|캐리(야)?)[, ]+|^(please|could you|can you|좀) |[, ]+(please|carry|캐리(야)?)$")
    private val PARTS = re(" *(?:,|;|[.!?]+(?= )) *(?:and |but )?| (?:and|but|그리고|하지만) ")

    /** Null when this is not about Carry itself, so the words go on to be a command. [recent]: it has just changed. */
    fun hear(text: String, n: Nature, recent: Boolean = false): Heard? {
        val t = plain(text)
        if (!recent && BARE.matches(t)) return null
        if (UNDO.matches(t) || recent && UNDO_SOON.matches(t)) return Heard.Undo
        if (BIRTH.matches(t)) return Heard.Birth
        if (EASIER.matches(t)) return Heard.Change(mapOf("settings_text" to 1.25f, "settings_detail" to 0f), "Larger settings, only the ones people use")
        if (MORE.matches(t)) return Heard.Change(mapOf("settings_detail" to 1f), "All settings")
        val parts = t.split(PARTS).filter { it.isNotBlank() }; if (parts.isEmpty()) return null
        val hit = parts.map { p -> RULES.firstOrNull { it.pattern.matches(p) } ?: return null }        // one part that is not about Carry: none of it is
        var now = n; val set = LinkedHashMap<String, Float>()
        for (r in hit) { val c = r.change(now); set += c; now = now.with(c) }
        return Heard.Change(set, hit.joinToString(". ") { it.say })
    }
}
