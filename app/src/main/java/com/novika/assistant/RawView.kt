package com.novika.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/** হুবহু টাচ রেকর্ডের জন্য পুরো-স্ক্রিন স্বচ্ছ পর্দা: আঙুলের প্রতিটি বিন্দু (x, y, সময়) ধরে রাখে। */
class RawView(ctx: Context) : View(ctx) {
    /** points = (x, y, ms since down), durationMs */
    var onGesture: ((List<Triple<Float, Float, Long>>, Long) -> Unit)? = null
    private val pts = ArrayList<Triple<Float, Float, Long>>()
    private var t0 = 0L
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6C63FF.toInt(); strokeWidth = 10f; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; alpha = 210
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF5FA2.toInt(); style = Paint.Style.FILL; alpha = 220 }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pts.clear()
                t0 = e.eventTime
                pts.add(Triple(e.rawX, e.rawY, 0L))
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val l = pts.lastOrNull()
                if (l == null || Math.hypot((e.rawX - l.first).toDouble(), (e.rawY - l.second).toDouble()) >= 6.0) {
                    pts.add(Triple(e.rawX, e.rawY, e.eventTime - t0))
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val dur = e.eventTime - t0
                val l = pts.lastOrNull()
                if (l == null || l.first != e.rawX || l.second != e.rawY) pts.add(Triple(e.rawX, e.rawY, dur))
                val copy = pts.toList()
                pts.clear()
                invalidate()
                onGesture?.invoke(copy, dur)
            }
            MotionEvent.ACTION_CANCEL -> { pts.clear(); invalidate() }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        if (pts.isEmpty()) return
        for (i in 1 until pts.size) c.drawLine(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second, line)
        val last = pts.last()
        c.drawCircle(last.first, last.second, 28f, dot)
    }
}
