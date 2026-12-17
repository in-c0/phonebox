package carry
import org.junit.Assert.*
import org.junit.Test

class EyeMotionTest {
    @Test fun asleepAndWakeAndInterrupt() {
        val m=EyeMotion()
        val closed=m.sample(Look.ASLEEP,0,false).map{it.copyOf()}
        m.sample(Look.ASLEEP,200,false)
        m.sample(Look.READY,201,false)
        val peek=m.sample(Look.READY,701,false)
        assertTrue("left eye wakes first",peek[0][7]>peek[1][7])
        m.sample(Look.ASLEEP,702,false)
        val end=m.sample(Look.ASLEEP,822,false)
        for(i in 0..1) assertArrayEquals(closed[i],end[i],.00001f)
        for(t in 900L..12000L step 50L) for(p in m.sample(Look.ASLEEP,t,false)) assertTrue(p[7]<.04f)
    }
    @Test fun reducedMotionChangesImmediately() {
        val m=EyeMotion()
        m.sample(Look.ASLEEP,0,true)
        assertEquals(1f,m.sample(Look.READY,1,true)[0][7],.00001f)
        assertEquals(.035f,m.sample(Look.ASLEEP,2,true)[0][7],.00001f)
        assertFalse(m.moving)
    }
    @Test fun allStatesFiniteAndEyesSeparated() {
        val m=EyeMotion(); var t=0L
        for(l in Look.entries) {
            m.sample(l,t,false)
            repeat(120) {
                t+=10; val p=m.sample(l,t,false)
                for(e in p) { assertTrue(e.all{it.isFinite()}); assertTrue(e[2]>0f && e[3]>0f); assertTrue(e[7]>=0f && e[8]>=0f) }
                assertTrue(p[0][0]+p[0][2]<p[1][0]-p[1][2])
            }
        }
    }
}
