package com.olahvideo

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View

class Timeline(ctx: Context, private val p: Project, private val onSeek: (Int) -> Unit) : View(ctx) {
    var pos = 0
    private val paint = Paint()

    override fun onDraw(c: Canvas) {
        val n = p.frameCount
        if (n == 0) return
        fun x(f: Int) = width.toFloat() * f / n
        p.segs.forEachIndexed { i, g ->
            paint.color = if (g.cut) Color.rgb(90, 40, 40) else if (i == p.indexAt(pos)) Color.rgb(70, 130, 190) else Color.rgb(60, 80, 100)
            c.drawRect(x(g.start) + 2, height * 0.2f, x(g.end) - 2, height.toFloat(), paint)
        }
        paint.color = Color.YELLOW
        for ((s, e) in p.zooms) c.drawRect(x(s), 0f, x(e), height * 0.14f, paint)
        paint.color = Color.WHITE
        c.drawRect(x(pos) - 2, 0f, x(pos) + 2, height.toFloat(), paint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (p.frameCount == 0 || !isEnabled) return false
        parent.requestDisallowInterceptTouchEvent(true)
        pos = (e.x / width * p.frameCount).toInt().coerceIn(0, p.frameCount - 1)
        onSeek(pos)
        invalidate()
        return true
    }
}
