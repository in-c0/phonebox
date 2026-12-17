package carry

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.TextView

/**
 * What the owner is saying, at the bottom of the screen, over other apps. Always two lines high, so nothing jumps when the words change;
 * longer text shows its last two lines. Takes no touch. Belongs to [Panel], which decides when it shows. Design: design/CARRY-STATUS.md.
 */
class Caption(private val service: AccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java); private val d get() = service.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()
    private val view = Lines(service).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; setTextColor(0xFFFFF7E3.toInt()); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); gravity = Gravity.START; includeFontPadding = false; isFallbackLineSpacing = false      // Korean glyphs come from another font; they must not make the lines taller than the box
        background = GradientDrawable().apply { setColor(0xFF141414.toInt()); cornerRadius = 12 * d; setStroke(dp(1f), 0xFF414141.toInt()) } }
    private val at = WindowManager.LayoutParams(0, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; title = "Carry caption"; windowAnimations = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS; fitInsetsTypes = 0 }
    private var shown = false; private var refused = false; private var fitted: Any? = null
    /** Top edge on the screen; 0 while hidden. */
    val top get() = if (shown) at.y else 0

    /** Settles its size and place, shown or not, and returns the top edge it has or will have. */
    fun line(): Int = place().third

    private fun place(): Triple<Int, Int, Int> {
        val area = wm.currentWindowMetrics; val safe = area.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val low = area.bounds.height() < LOW * d; val side = dp(if (low) 16f else 24f)
        val fit = Triple(low, d, service.resources.configuration.fontScale); if (fit != fitted) { fitted = fit; view.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (low) 18f else 20f); view.setLineHeight(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, if (low) 24f else 26f, service.resources.displayMetrics).toInt()); view.setPadding(dp(16f), dp(if (low) 10f else 12f), dp(16f), dp(if (low) 10f else 12f)) }
        val w = minOf(area.bounds.width() - safe.left - safe.right - 2 * side, dp(560f)); val h = 2 * view.lineHeight + view.paddingTop + view.paddingBottom
        val y = area.bounds.height() - maxOf(safe.bottom + dp(8f), dp(if (low) 16f else 40f)) - h
        return Triple(w, h, y)
    }

    /** Returns whether it is on screen: Android may refuse the window. */
    fun show(text: String): Boolean {
        val (w, h, y) = place()
        if (view.text.toString() != text) view.text = text
        if (shown && at.width == w && at.height == h && at.y == y) return true
        at.width = w; at.height = h; at.y = y
        if (shown) wm.updateViewLayout(view, at) else runCatching { wm.addView(view, at); shown = true }.onFailure { if (!refused) { refused = true; Diary.add("CAPTION refused: $it") } }
        return shown
    }
    fun hide() { if (shown) { shown = false; runCatching { wm.removeViewImmediate(view) }; view.text = "" } }

    private class Lines(c: Context) : TextView(c) {
        override fun computeScroll() { val l = layout ?: return; val y = if (l.lineCount > 2) l.getLineTop(l.lineCount - 2) else 0; if (scrollY != y) scrollTo(0, y) }     // asked before each drawing
    }
}
