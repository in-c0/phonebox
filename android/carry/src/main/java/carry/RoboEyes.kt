/*
 * Kotlin port, for Android, of FluxGarage RoboEyes for OLED Displays V 1.1.1
 * Copyright (C) 2024-2025 Dennis Hoelscher, www.fluxgarage.com, https://github.com/FluxGarage/RoboEyes
 * Changes (2026-12-17, in-c0): fractions of the screen instead of pixels, shapes returned instead of drawn, unused moods
 * and macros left out, straight cheek line and slower, smaller shakes.
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
 * License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
 * version. This program is distributed WITHOUT ANY WARRANTY. See <https://www.gnu.org/licenses/>.
 */
package carry

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

enum class Mood { DEFAULT, TIRED, HAPPY, LEVEL, GLAD }

/**
 * The library's motion: every 20 ms each value moves half of the way to its target. Lengths are fractions of the
 * screen's shorter side, positions are relative to the face's centre, y points down.
 */
class RoboEyes(private val random: Random = Random.Default) {
    companion object {
        const val FRAME_MS = 20L
        private const val CHEEK = 0.33f      // how much of the eye HAPPY cuts off the bottom: a dome, as in the owner's picture
        private const val SHUT = 0.02f       // the library closes to 1 px of 36
        private const val MACRO_MS = 500L; private const val SHAKE_MS = 60L
    }
    // targets, set by Face
    var width = 0.44f; var height = 0.44f; var gap = 0.29f
    var gazeX = 0f; var gazeY = 0f; var mood = Mood.DEFAULT
    var curious = 0f                         // how much taller the right eye is, while looking right
    var blinkMs: IntRange? = null            // time between blinks, null for none
    // now, and one frame ago (for drawing between frames)
    private class V(var now: Float) { var was = now; fun to(t: Float) { was = now; now = (now + t) / 2 }; fun jump(t: Float) { was = t; now = t }; fun at(f: Float) = was + (now - was) * f }
    private val w = V(width); private val h = V(0f); private val g = V(gap); private val x = V(0f); private val y = V(0f); private val tired = V(0f); private val level = V(0f); private val cheek = V(0f); private val odd = V(0f)
    private val all = listOf(w, h, g, x, y, tired, level, cheek, odd)
    private var blinking = false; private var nextBlink = 0L
    private var confusedAt = -MACRO_MS; private var laughAt = -MACRO_MS
    val still get() = all.all { kotlin.math.abs(it.now - it.was) < 0.0005f }
    val openness get() = h.now

    fun confused(now: Long) { confusedAt = now }
    fun laugh(now: Long) { laughAt = now }
    fun frame(now: Long) {
        val every = blinkMs
        if (every == null) { blinking = false; nextBlink = 0 }
        else if (nextBlink == 0L) nextBlink = now + random.nextInt(every.first, every.last + 1)
        else if (now >= nextBlink) { blinking = true; nextBlink = now + random.nextInt(every.first, every.last + 1) }
        h.to(if (blinking) 0f else height)
        if (blinking && h.now <= SHUT) blinking = false
        w.to(width); g.to(gap)
        fun shake(since: Long, size: Float) = if (now - since in 0 until MACRO_MS) (if ((now - since) / SHAKE_MS % 2 == 0L) size else -size) * (1 - (now - since) / MACRO_MS.toFloat()) else 0f
        x.to(gazeX + shake(confusedAt, 0.12f * width)); y.to(gazeY + shake(laughAt, 0.10f * width))
        tired.to(if (mood == Mood.TIRED) 0.5f else 0f); level.to(if (mood == Mood.LEVEL) 0.5f else 0f); cheek.to(smile()); odd.to(curious)
    }
    private fun smile() = when (mood) { Mood.HAPPY -> CHEEK; Mood.GLAD -> 0.6f; else -> 0f }
    /** For reduced motion: no movement between states. */
    fun jump() { w.jump(width); h.jump(height); g.jump(gap); x.jump(gazeX); y.jump(gazeY); tired.jump(if (mood == Mood.TIRED) 0.5f else 0f); level.jump(if (mood == Mood.LEVEL) 0.5f else 0f); cheek.jump(smile()); odd.jump(curious); blinking = false }

    /** Outline of one eye as x, y pairs; [part] is how far between the last two frames we are. */
    fun outline(left: Boolean, part: Float = 1f): FloatArray {
        val w = w.at(part); val h = h.at(part) * (if (left) 1f else 1 + odd.at(part)); val cx = x.at(part) + (if (left) -1 else 1) * (w + g.at(part)) / 2; val cy = y.at(part)
        val r = minOf(w, h) / 2; var p = ArrayList<Float>(140)
        for ((q, sx, sy) in listOf(Triple(0, 1, 1), Triple(1, -1, 1), Triple(2, -1, -1), Triple(3, 1, -1)))
            for (i in 0..16) { val a = (q + i / 16.0) * PI / 2; p.add(cx + sx * (w / 2 - r) + r * cos(a).toFloat()); p.add(cy + sy * (h / 2 - r) + r * sin(a).toFloat()) }
        val top = cy - h / 2; val lid = tired.at(part) * h; val flat = level.at(part) * 0.9f * h; val c = cheek.at(part) * h
        // a tired lid slopes down to the outer corner, a level one does not; the cheek is a level line
        if (flat > 0.001f) p = cut(p) { _, py -> py - (top + flat) }
        if (lid > 0.001f) { val outer = if (left) cx - w / 2 else cx + w / 2; val k = lid / w; p = cut(p) { px, py -> py - (top + lid - k * kotlin.math.abs(px - outer)) } }
        if (c > 0.001f) p = soften(cut(p) { _, py -> cy + h / 2 - c - py }, cy + h / 2 - c, minOf(0.1f * w, 0.4f * (h - c)))
        return p.toFloatArray()
    }
    /** Rounds the two corners where the cheek line meets the eye. */
    private fun soften(p: ArrayList<Float>, line: Float, r: Float): ArrayList<Float> {
        val n = p.size / 2; val o = ArrayList<Float>(p.size + 24)
        fun px(i: Int) = p[2 * ((i + n) % n)]
        fun py(i: Int) = p[2 * ((i + n) % n) + 1]
        fun flat(i: Int) = kotlin.math.abs(py(i) - line) < 1e-4f
        val corners = (0 until n).filter { flat(it) && flat(it - 1) != flat(it + 1) }
        if (corners.size != 2 || r < 1e-4f) return p
        fun near(i: Int) = corners.any { k -> k != i && !flat(i) && kotlin.math.hypot(px(i) - px(k), py(i) - py(k)) < r }
        for (i in 0 until n) if (i in corners) {
            val x = px(i); val y = py(i); val arc = if (flat(i - 1)) 1 else -1; var j = i + arc; while (near(j)) j += arc
            val ax = px(j); val ay = py(j); val len = kotlin.math.hypot(ax - x, ay - y); val t = minOf(1f, r / len); val sx = x + (ax - x) * t; val sy = y + (ay - y) * t
            val ex = x + (if (px(i - arc) > x) r else -r); val steps = if (arc == 1) 6 downTo 0 else 0..6
            for (k in steps) { val u = k / 6f; val v = 1 - u; o.add(v * v * sx + 2 * u * v * x + u * u * ex); o.add(v * v * sy + 2 * u * v * y + u * u * y) }
        } else if (!near(i)) { o.add(px(i)); o.add(py(i)) }
        return o
    }
    /** Keeps the part of a convex shape where [side] is positive. */
    private fun cut(p: ArrayList<Float>, side: (Float, Float) -> Float): ArrayList<Float> {
        val o = ArrayList<Float>(p.size + 8); val n = p.size / 2
        for (i in 0 until n) {
            val ax = p[2 * i]; val ay = p[2 * i + 1]; val j = (i + 1) % n; val bx = p[2 * j]; val by = p[2 * j + 1]; val a = side(ax, ay); val b = side(bx, by)
            if (a >= 0) { o.add(ax); o.add(ay) }
            if (a >= 0 != b >= 0) { val t = a / (a - b); o.add(ax + (bx - ax) * t); o.add(ay + (by - ay) * t) }
        }
        return o
    }
}
