package ambient.voice

import ambient.voice.android.Diag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiagTest {
    @Test fun onlyWakeNamesLeaveThePhone() {
        assertEquals("· 자비스 · · 3", Diag.mask("오늘 자비스 몇 시야 3"))
        assertEquals("자비 스(0.41)", Diag.mask("자비 스(0.41)"))
        val m = Diag.mask("name inside running speech (after \"나 오늘\")")
        assertFalse(m.contains("오늘"))
        assertEquals("false wake → sleep: low confidence 0.20", Diag.mask("false wake → sleep: low confidence 0.20"))
    }
}
