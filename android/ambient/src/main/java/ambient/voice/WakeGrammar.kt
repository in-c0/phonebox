package ambient.voice

import org.json.JSONArray

/**
 * Keyword spotting with the small Korean Vosk model: a free (ungrammared) recogniser mostly fails to write
 * the names (benchmark 2026-12-02: "자비스" heard as "자 B 씨 다", "클로드" as "글로", "지피티" as "GPS"). A grammar of
 * the names plus ~600 common words the model itself outputs (fillers, from Zeroth-Korean, disjoint from the
 * benchmark's noise clips) lets it choose between "a name" and "ordinary speech". The model has no [unk], so the
 * fillers stand in for it. Particles are among the fillers, so "클로드가" still comes out as "클로드 가" (a mention).
 */
object WakeGrammar {
    /** How each name is spelled in the model's vocabulary ("지피티" isn't a word, its syllables are). */
    val spelled: Map<String, String> = mapOf("자비스" to "자비스", "클로드" to "클로드", "메타" to "메타", "지피티" to "지 피 티")

    val OPENERS = listOf("야", "헤이", "저기", "오케이", "헤")

    fun json(fillers: List<String>): String {
        val arr = JSONArray()
        spelled.values.forEach { arr.put(it) }
        // openers people put before a name ("야 자비스", "헤이 클로드"); without them the grammar forces a filler there,
        // which then looks like running speech
        OPENERS.forEach { arr.put(it) }
        fillers.map { it.trim() }.filter { it.isNotEmpty() && it !in spelled.keys }.distinct().forEach { arr.put(it) }
        return arr.toString()
    }
}
