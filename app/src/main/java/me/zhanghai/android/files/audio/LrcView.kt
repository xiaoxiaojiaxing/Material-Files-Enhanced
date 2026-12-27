/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.max

/**
 * Apple Music 风格歌词视图。
 *
 * 当前行居中、字号放大、高亮白；其余行按距离渐小渐暗。
 * 切换行时平滑滚动 + 字号/透明度插值过渡。
 */
class LrcView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var lines: List<LrcParser.Line> = emptyList()
        set(value) {
            field = value
            currentLine = -1
            scrollOffset = 0f
            invalidate()
        }

    /** 当前高亮行索引；-1 表示未开始 */
    var currentLine = -1
        private set

    private var scrollOffset = 0f
    private var targetOffset = 0f
    private var scrollAnimator: ValueAnimator? = null

    // 尺寸（px）
    private val density = resources.displayMetrics.density
    private val textSizeCurrent = 22f * density
    private val textSizeNormal = 16f * density
    private val lineSpacing = 18f * density
    private val paddingTop = 24f * density

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }

    private val textBounds = Rect()

    /**
     * 更新到指定播放位置（毫秒）。内部计算应高亮的行并平滑滚动。
     */
    fun updateTime(positionMs: Long) {
        if (lines.isEmpty() || height == 0) return
        // 找到最后一个 timeMs <= positionMs 的行
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= positionMs) idx = i else break
        }
        if (idx == currentLine) return
        currentLine = idx
        val target = computeOffsetForLine(idx)
        animateScrollTo(target)
        invalidate()
    }

    /** 让第 index 行居中所需的 scrollOffset */
    private fun computeOffsetForLine(index: Int): Float {
        if (index < 0) return 0f
        val centerY = height / 2f
        var y = paddingTop
        for (i in 0..index) {
            val size = if (i == index) textSizeCurrent else textSizeNormal
            y += size + lineSpacing
        }
        // y 现在是第 index 行底部，减去半行高得到行中心
        val lineHeight = textSizeCurrent
        return y - lineHeight / 2f - lineSpacing / 2f - centerY
    }

    private fun animateScrollTo(target: Float) {
        scrollAnimator?.cancel()
        targetOffset = target
        val animator = ValueAnimator.ofFloat(scrollOffset, target).apply {
            duration = 350
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                scrollOffset = it.animatedValue as Float
                invalidate()
            }
        }
        scrollAnimator = animator
        animator.start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (lines.isEmpty()) return
        val centerX = width / 2f
        val centerY = height / 2f

        for (i in lines.indices) {
            val line = lines[i]
            val text = line.text
            if (text.isBlank()) continue

            // 计算该行的 y 基线位置（含滚动偏移）
            var y = paddingTop - scrollOffset
            for (j in 0 until i) {
                val s = if (j == currentLine) textSizeCurrent else textSizeNormal
                y += s + lineSpacing
            }
            val dist = abs(i - currentLine)
            val textSize = if (dist == 0) textSizeCurrent
            else if (dist == 1) textSizeCurrent * 0.72f + textSizeNormal * 0.28f
            else max(textSizeNormal, textSizeCurrent - dist * 1.6f * density)

            val alpha = when {
                dist == 0 -> 255
                dist == 1 -> 180
                dist == 2 -> 120
                else -> max(60, 150 - (dist - 2) * 25)
            }

            paint.textSize = textSize
            paint.alpha = alpha
            paint.isFakeBoldText = dist == 0

            val baseline = y + textSize
            // 跳过超出屏幕的行
            if (baseline < -textSize || baseline > height + textSize) continue

            // 文字渐变效果：当前行两侧微弱渐变（Apple Music 风格）
            canvas.drawText(text, centerX, baseline, paint)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (lines.isEmpty()) return
        // 内容高度 = 所有行高 + 间距 + 上下留白
        var h = paddingTop
        for (i in lines.indices) {
            val s = if (i == currentLine) textSizeCurrent else textSizeNormal
            h += s + lineSpacing
        }
        h += paddingTop
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, maxOf(h, MeasureSpec.getSize(heightMeasureSpec).toFloat()).toInt())
    }
}
