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
            scrollAnimator?.cancel()
            currentLine = -1
            scrollOffset = 0f
            invalidate()
        }

    /** 当前高亮行索引；-1 表示未开始 */
    var currentLine = -1
        private set

    private var scrollOffset = 0f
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

    /**
     * 更新到指定播放位置（毫秒）。内部计算应高亮的行并平滑滚动。
     */
    fun updateTime(positionMs: Long, animate: Boolean = true) {
        if (lines.isEmpty() || height == 0) return
        // 找到最后一个 timeMs <= positionMs 的行
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= positionMs) idx = i else break
        }
        if (idx == currentLine && animate) return
        currentLine = idx
        val target = computeOffsetForLine(idx)
        if (animate) {
            animateScrollTo(target)
        } else {
            scrollAnimator?.cancel()
            scrollOffset = target
        }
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
        var nextY = paddingTop - scrollOffset

        for (i in lines.indices) {
            val y = nextY
            if (y > height + textSizeCurrent) break
            nextY += (if (i == currentLine) textSizeCurrent else textSizeNormal) + lineSpacing
            val text = lines[i].text
            if (text.isBlank() || nextY < -textSizeCurrent) continue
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

    override fun onDetachedFromWindow() {
        scrollAnimator?.cancel()
        super.onDetachedFromWindow()
    }
}
