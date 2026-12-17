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

    private val RULES = listOf(
        Rule(re("like (a |an )?(curious )?(cat|kitten)|고양이"), "Light feet, quick starts, always looking") { mapOf("speed" to 1050f, "push" to 6200f, "bounce" to 0f, "squash" to 1.3f, "curiosity" to 2.2f, "energy" to 1.4f, "hop" to .7f, "grip" to 40f) },
        Rule(re("like (a |an )?(snail|turtle|sloth)|거북이|달팽이|나무늘보"), "Slow and heavy") { mapOf("speed" to 160f, "push" to 600f, "energy" to .4f, "curiosity" to .6f, "hop" to 0f) },
        Rule(re("(stop|don.?t|do not|quit|no) (cover|block|hid|sit|stand)\\w*.*(text|word|read|screen|button)|(글|글자|텍스트|화면|버튼).*(가리|덮|막)"), "Keeping further away from text") { it.moved("distance", 16f) },
        Rule(re("(don.?t|do not|stop|never) (fall|slip|slid|drop)\\w*|(떨어지|미끄러지|넘어지)\\S*\\s*(마|말|않)|안\\s*(떨어|미끄러|넘어)"), "Holding on, however the phone tilts") { mapOf("grip" to 90f) },
        Rule(re("(ignore|don.?t react to|stop reacting to) .*(tilt|shak|motion)|no gravity|(흔들|기울).*(반응하지|무시)|중력.*(없|꺼|끄)"), "Not minding how the phone moves") { mapOf("gravity" to 0f, "inertia" to 0f) },
        Rule(re("(less|not so|too|stop being so|calm|quiet|settle)\\W*(energetic|active|hyper|busy|much|lively|down|distract\\w*)?.*(energetic|active|hyper|busy|lively|distract|down|calm|quiet|move)|too (energetic|active|hyper|busy|lively|much)|calm down|move less|(얌전|차분|조용|가만)|덜\\s*(움직|활발|산만|까불)|너무\\s*(활발|산만|움직|정신)"), "Calmer") { it.scaled("energy" to .4f, "curiosity" to .6f, "speed" to .8f) },
        Rule(re("more (energetic|active|lively|playful)|livelier|play more|더\\s*(활발|많이 움직|신나|까불)"), "Livelier") { it.scaled("energy" to 1.8f, "curiosity" to 1.5f) },
        Rule(re("(too fast|slower|slow down)|천천히|너무\\s*빨|느리게"), "Slower") { it.scaled("speed" to .6f, "push" to .6f) },
        Rule(re("(too slow|faster|speed up)|빨리|너무\\s*느|빠르게"), "Faster") { it.scaled("speed" to 1.4f, "push" to 1.5f) },
        Rule(re("(too big|smaller)|작게|너무\\s*(커|크)|더\\s*작"), "Smaller") { it.scaled("size" to .8f) },
        Rule(re("(too small|bigger|larger)(?!.*(setting|text|font))|크게(?!.*(설정|글))|너무\\s*작|더\\s*커"), "Bigger") { it.scaled("size" to 1.25f) },
        Rule(re("bounc(y|ier)|bounce more|통통|더\\s*튀"), "Bouncier") { it.moved("bounce", .25f) },
    )
    private val SETTINGS = re("setting|설정")
    private val EASIER = re("easier|simpl|clear|big|confus|hard|쉽|쉬운|간단|크게|복잡|어려")
    private val MORE = re("all|every|advanced|more|전부|모두|자세")

    /** Null when this is not about Carry itself, so the words go on to be a command. */
    fun hear(text: String, n: Nature): Heard? {
        val t = text.trim().replace('’', '\'')
        if (re("^(undo( that)?|go back to (how you were|before)|that was better before|revert( that)?|as (you were )?before|되돌려(줘)?|아까가 (더 )?(좋|나)\\S*|원래대로( 해줘| 돌아가)?|취소해( 줘)?)[.!]?$").matches(t)) return Heard.Undo
        if (re("^(be (yourself|like new) again|start over as (you|yourself)|처음(처럼|으로 돌아가)( 해줘)?)[.!]?$").matches(t)) return Heard.Birth
        if (SETTINGS.containsMatchIn(t)) {
            if (EASIER.containsMatchIn(t)) return Heard.Change(mapOf("settings_text" to 1.25f, "settings_detail" to 0f), "Larger settings, only the ones people use")
            if (MORE.containsMatchIn(t) && !re("open|열어").containsMatchIn(t)) return Heard.Change(mapOf("settings_detail" to 1f), "All settings")
            return null
        }
        if (re("^(open|launch|type|write|search|call|tap|click|play|열어|검색|전화)\\b").containsMatchIn(t)) return null
        val hit = RULES.filter { it.pattern.containsMatchIn(t) }; if (hit.isEmpty()) return null
        var now = n; val set = LinkedHashMap<String, Float>()
        for (r in hit) { val c = r.change(now); set += c; now = now.with(c) }
        return Heard.Change(set, hit.joinToString(". ") { it.say })
    }
}
