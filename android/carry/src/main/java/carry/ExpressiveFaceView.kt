package carry

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.opengl.GLES30 as GL
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import android.view.View
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Renders the approved fragment shader directly; animation only while this screen is resumed. */
class ExpressiveFaceView(context: Context): GLSurfaceView(context) {
    @Volatile var look = Look.ASLEEP
        set(value) { field=value; reduced=!ValueAnimator.areAnimatorsEnabled(); requestRender() }
    @Volatile private var reduced = false
    var placed: (Float)->Unit = {}
    private val motion=EyeMotion()
    init {
        setEGLContextClientVersion(3)
        setRenderer(EyesRenderer())
        renderMode=RENDERMODE_WHEN_DIRTY
    }
    override fun onSizeChanged(w:Int,h:Int,ow:Int,oh:Int) {
        super.onSizeChanged(w,h,ow,oh)
        placed(h*centre(h)+minOf(w,h)*(if(w>h) .30f else .25f))
    }
    private fun centre(h:Int) = if(h<LOW*resources.displayMetrics.density) .33f else .42f
    private inner class EyesRenderer: Renderer {
        private var program=0; private var vao=0; private var vbo=0
        private var res=-1; private var origin=-1; private var scale=-1; private var left=-1; private var right=-1
        private var w=1; private var h=1
        private val vertices=ByteBuffer.allocateDirect(6*4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f,-1f,3f,-1f,-1f,3f)); position(0)
        }
        private fun compile(type:Int,src:String):Int {
            val shader=GL.glCreateShader(type); GL.glShaderSource(shader,src); GL.glCompileShader(shader)
            val ok=IntArray(1); GL.glGetShaderiv(shader,GL.GL_COMPILE_STATUS,ok,0)
            if(ok[0]==0){ val message=GL.glGetShaderInfoLog(shader); GL.glDeleteShader(shader); error(message) }
            return shader
        }
        override fun onSurfaceCreated(unused:GL10?,config:EGLConfig?) {
            GL.glClearColor(0f,0f,0f,1f)
            program=0
            try {
                val vs=compile(GL.GL_VERTEX_SHADER,"#version 300 es\nlayout(location=0) in vec2 p; void main(){gl_Position=vec4(p,0.,1.);}")
                val fs=compile(GL.GL_FRAGMENT_SHADER,context.assets.open("eyes.frag").bufferedReader().use{it.readText()})
                val p=GL.glCreateProgram(); GL.glAttachShader(p,vs); GL.glAttachShader(p,fs); GL.glLinkProgram(p)
                GL.glDeleteShader(vs); GL.glDeleteShader(fs)
                val ok=IntArray(1); GL.glGetProgramiv(p,GL.GL_LINK_STATUS,ok,0)
                if(ok[0]==0){ val message=GL.glGetProgramInfoLog(p); GL.glDeleteProgram(p); error(message) }
                program=p
                val ids=IntArray(1); GL.glGenVertexArrays(1,ids,0); vao=ids[0]; GL.glBindVertexArray(vao)
                GL.glGenBuffers(1,ids,0); vbo=ids[0]; GL.glBindBuffer(GL.GL_ARRAY_BUFFER,vbo)
                vertices.position(0); GL.glBufferData(GL.GL_ARRAY_BUFFER,6*4,vertices,GL.GL_STATIC_DRAW)
                GL.glEnableVertexAttribArray(0); GL.glVertexAttribPointer(0,2,GL.GL_FLOAT,false,0,0)
                GL.glBindVertexArray(0); GL.glBindBuffer(GL.GL_ARRAY_BUFFER,0)
                res=GL.glGetUniformLocation(p,"uResolution"); origin=GL.glGetUniformLocation(p,"uOrigin"); scale=GL.glGetUniformLocation(p,"uScale")
                left=GL.glGetUniformLocation(p,"uLeft[0]"); right=GL.glGetUniformLocation(p,"uRight[0]")
            } catch(e:Exception){ Log.e("CarryEyes","Renderer initialization failed",e); Diary.add("EYES failed: $e") }
        }
        override fun onSurfaceChanged(unused:GL10?,width:Int,height:Int){ w=width; h=height; GL.glViewport(0,0,w,h) }
        override fun onDrawFrame(unused:GL10?) {
            GL.glClear(GL.GL_COLOR_BUFFER_BIT); if(program==0)return
            val now=SystemClock.uptimeMillis(); val poses=motion.sample(look,now,reduced,Ears.level)
            val s=minOf(w,h).toFloat(); val minute=now/60_000L
            // Preserve the original OLED burn-in protection, independent of expression.
            val dx=(minute%3-1)*.012f*s; val dy=(minute/3%3-1)*.012f*s
            GL.glUseProgram(program); GL.glUniform2f(res,w.toFloat(),h.toFloat())
            GL.glUniform2f(origin,w/2f+dx,h*(1f-centre(h))-dy)
            GL.glUniform1f(scale,1.28f*s)
            GL.glUniform4fv(left,3,poses[0],0); GL.glUniform4fv(right,3,poses[1],0)
            GL.glBindVertexArray(vao); GL.glDrawArrays(GL.GL_TRIANGLES,0,3); GL.glBindVertexArray(0)
            if(motion.moving) requestRender() // otherwise the Activity's existing 100 ms tick supplies updates
        }
    }
}

/** The same eyes, small, for the panel over other apps. Drawn from the same poses without OpenGL, whose surface cannot sit in a rounded panel. */
class SmallEyes(context: Context): View(context) {
    var look = Look.ASLEEP
        set(v) { if (field != v) { field = v; invalidate() } }
    private val motion = EyeMotion(); private val path = Path(); private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun shape(p: FloatArray, color: Int, s: Float, canvas: Canvas) {
        path.rewind(); for (i in p.indices step 2) { val x = width / 2f + p[i] * s; val y = height / 2f - p[i + 1] * s; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        path.close(); paint.color = color; canvas.drawPath(path, paint)
    }
    override fun onDraw(canvas: Canvas) {
        val s = 2.3f * minOf(width, height)
        for (e in motion.sample(look, SystemClock.uptimeMillis(), !ValueAnimator.areAnimatorsEnabled(), Ears.level)) {
            val b = maxOf(e[11], .8f); shape(EyeMotion.lids(e), Color.rgb((255 * b).toInt(), (247 * b).toInt(), (227 * b).toInt()), s, canvas)      // this small, closed eyes need more light
            if (e[7] + e[8] < .2f) { paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.2f * resources.displayMetrics.density; canvas.drawPath(path, paint); paint.style = Paint.Style.FILL }
            val dark = EyeMotion.pupilStrength(e); if (dark > 0f) shape(EyeMotion.pupil(e), Color.argb((255 * dark).toInt(), 0, 0, 0), s, canvas)
        }
        if (motion.moving) postInvalidateOnAnimation() else postInvalidateDelayed(100)
    }
}
