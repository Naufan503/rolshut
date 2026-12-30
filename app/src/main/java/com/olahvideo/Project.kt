package com.olahvideo

import android.net.Uri
import kotlin.math.abs

data class Settings(
    val on: Int = 7, // bit: X, Y, rotasi, skala
    val smooth: List<Int> = listOf(24, 24, 24, 24),
    val mode: Int = 0, val maxCrop: Float = 1.15f, val jelly: Float = 0f, val keepZoom: Boolean = false,
)

data class Seg(var start: Int, var end: Int, var cut: Boolean = false, var speed: Float = 1f, var s: Settings = Settings())

class Project {
    var uri: Uri? = null
    var core = 0L
    var info: Info? = null
    var pts = LongArray(0)
    val segs = mutableListOf<Seg>()
    val zooms = mutableListOf<Pair<Int, Int>>()
    var rs = 0f
    @Volatile var autoCrop = true
    @Volatile var mirror = false
    @Volatile var skew = FloatArray(0)
    @Volatile var plans: List<ClipPlan> = emptyList()

    val frameCount get() = pts.size
    fun indexAt(f: Int) = segs.indexOfFirst { f >= it.start && f < it.end }.coerceAtLeast(0)

    fun nearest(us: Long): Int {
        var i = pts.binarySearch(us)
        if (i >= 0) return i
        i = -i - 1
        if (i >= pts.size) return pts.size - 1
        return if (i > 0 && us - pts[i - 1] < pts[i] - us) i - 1 else i
    }

    fun plan(g: Seg): ClipPlan {
        val z = IntArray(zooms.size * 2) { if (it % 2 == 0) zooms[it / 2].first else zooms[it / 2].second }
        val s = g.s
        return ClipPlan(g.start, g.end, Core.plan(core, g.start, g.end, s.on, s.smooth.toIntArray(), s.mode, s.maxCrop, s.jelly, s.keepZoom, z))
    }

    fun replan() {
        if (core == 0L) return
        skew = Core.skew(core, rs)
        plans = segs.map { plan(it) }
        crops.clear()
    }

    /** zoom tetap per klip, cukup untuk menutup geseran RS terbesar (maksimal 1.2) */
    private val crops = java.util.concurrent.ConcurrentHashMap<ClipPlan, Float>()
    private fun cropFor(plan: ClipPlan): Float =
        if (!autoCrop) 1f else crops.getOrPut(plan) { measureCrop(plan) }

    private fun measureCrop(plan: ClipPlan): Float {
        val s = skew
        val w = info!!.w.toFloat()
        val h = info!!.h.toFloat()
        var z = 1f
        for (i in plan.start until plan.end) {
            val x = abs(s[i * 4]) / 2 + abs(s[i * 4 + 2]) / 8
            val zx = 1f / (1f - (x / (w / 2)).coerceAtMost(0.5f))
            val zy = 1f / (1f - (s[i * 4 + 1] / h).coerceIn(0f, 0.5f)) + abs(s[i * 4 + 3]) / (4 * h)
            z = maxOf(z, zx, zy)
        }
        return z.coerceAtMost(1.2f)
    }

    fun frame(i: Int, plan: ClipPlan) = Frame(plan, i, skew[i * 4], skew[i * 4 + 1],
        skew[i * 4 + 2], skew[i * 4 + 3], cropFor(plan), mirror, info!!.w)
}
