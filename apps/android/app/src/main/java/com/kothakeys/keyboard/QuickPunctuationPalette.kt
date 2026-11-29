package com.kothakeys.keyboard

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils

/** Painted on the keyboard's overlay so the original pointer stays with the key deck. */
internal class QuickPunctuationPalette(
    grid: View, key: View, private val colors: KeyboardColors, private val mark: String,
) : Drawable() {
    companion object {
        const val SYMBOLS = "&%+\"-:'@;/()#!,?"
        val names = listOf("Ampersand", "Percent", "Plus", "Double quote", "Hyphen", "Colon", "Apostrophe", "At sign",
            "Semicolon", "Slash", "Left parenthesis", "Right parenthesis", "Number sign", "Exclamation mark", "Comma", "Question mark")
        private const val DEFAULT = 14
        // The reference begins opening eight 30-fps frames after the key preview.
        // Honor a deliberately extended Android touch-and-hold delay.
        fun holdMillis(): Long = when (val configured = ViewConfiguration.getLongPressTimeout()) {
            400, 500 -> 275L
            else -> configured.toLong()
        }
    }

    private val host = grid.rootView.findViewById<View>(R.id.keyboard_surface) ?: grid
    private val gridOffset: PointF
    private val anchor: RectF
    private val panel: RectF
    private val cell: Float
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val surface = ColorUtils.blendARGB(colors.background, colors.ink, .13f)
    private val highlight = ColorUtils.blendARGB(colors.accent, Color.WHITE, .45f)
    private var selected = DEFAULT
    private var progress = 0f
    private var animation: ValueAnimator? = null
    private var selectionAnimation: ValueAnimator? = null
    private var highlightX = 0f
    private var highlightY = 0f
    var isOpen = false
        private set
    val highlighted get() = SYMBOLS.getOrNull(selected)?.toString()

    init {
        val origin = IntArray(2).also(host::getLocationInWindow)
        val gridAt = IntArray(2).also(grid::getLocationInWindow)
        gridOffset = PointF((gridAt[0] - origin[0]).toFloat(), (gridAt[1] - origin[1]).toFloat())
        val keyAt = IntArray(2).also(key::getLocationInWindow)
        val x = (keyAt[0] - origin[0]).toFloat()
        val y = (keyAt[1] - origin[1]).toFloat()
        anchor = RectF(x, y, x + key.width, y + key.height)
        // Measured in the reference: 119px column pitch at 1260px width,
        // 1023px panel width and 308px height. Keep the comma above the period.
        cell = minOf(grid.width * (119f / 1260), key.height * .96f,
            (anchor.top - host.paddingTop) / 2.58f).coerceAtLeast(1f)
        val left = (anchor.centerX() - 6.8f * cell).coerceIn(gridOffset.x,
            maxOf(gridOffset.x, gridOffset.x + grid.width - 8.6f * cell))
        panel = RectF(left, anchor.top - 2.58f * cell, left + 8.6f * cell, anchor.top)
        setBounds(0, 0, host.width, host.height)
        host.overlay.add(this)
    }

    fun open() {
        isOpen = true
        highlightX = columnX(DEFAULT)
        highlightY = rowY(DEFAULT)
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 110
            interpolator = DecelerateInterpolator()
            addUpdateListener { progress = it.animatedValue as Float; invalidateSelf() }
            start()
        }
        invalidateSelf()
    }

    fun move(gridX: Float, gridY: Float) {
        val x = gridX + gridOffset.x
        val y = gridY + gridOffset.y
        val next = when {
            anchor.contains(x, y) -> DEFAULT
            // Slide along the period row with the menu visible above the finger.
            x >= panel.left && x < panel.right && y >= panel.top && y < anchor.bottom -> {
                val col = ((x - panel.left) / cell - .3f).toInt().coerceIn(0, 7)
                col + if (y < panel.centerY()) 0 else 8
            }
            else -> -1
        }
        if (next != selected) {
            selectionAnimation?.cancel()
            if (next >= 0) {
                val fromX = highlightX
                val fromY = highlightY
                val toX = columnX(next)
                val toY = rowY(next)
                if (selected < 0) {
                    highlightX = toX
                    highlightY = toY
                } else {
                    selectionAnimation = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 55
                        interpolator = DecelerateInterpolator()
                        addUpdateListener {
                            val fraction = it.animatedValue as Float
                            highlightX = fromX + (toX - fromX) * fraction
                            highlightY = fromY + (toY - fromY) * fraction
                            invalidateSelf()
                        }
                        start()
                    }
                }
            }
            selected = next
            invalidateSelf()
        }
    }

    fun close() {
        animation?.cancel()
        selectionAnimation?.cancel()
        host.overlay.remove(this)
    }

    private fun columnX(index: Int) = panel.left + (.8f + index % 8) * cell
    private fun rowY(index: Int) = panel.top + (.79f + index / 8) * cell

    fun centerInGrid(symbol: String): PointF {
        val index = SYMBOLS.indexOf(symbol.single())
        require(index >= 0)
        return PointF(columnX(index) - gridOffset.x, rowY(index) - gridOffset.y)
    }

    override fun draw(canvas: Canvas) {
        if (!isOpen) {
            val radius = cell * .79f
            val x = anchor.centerX().coerceIn(radius, bounds.width() - radius)
            val y = anchor.top - radius
            paint.color = surface
            paint.setShadowLayer(.10f * cell, 0f, .04f * cell, 0x33000000)
            canvas.drawCircle(x, y, radius, paint)
            paint.clearShadowLayer()
            text(canvas, mark, x, y - .03f * cell, .90f * cell, colors.ink)
            text(canvas, "…", x, y + .46f * cell, .34f * cell, colors.secondary)
            return
        }
        canvas.drawColor(ColorUtils.setAlphaComponent(colors.background, (162 * progress).toInt()))
        val count = canvas.save()
        val scale = .95f + .05f * progress
        canvas.scale(scale, scale, anchor.centerX(), panel.bottom)
        paint.color = surface
        canvas.drawRoundRect(panel, .8f * cell, .8f * cell, paint)
        if (selected >= 0) {
            paint.color = highlight
            canvas.drawCircle(highlightX, highlightY, cell * .5f, paint)
        }
        for (i in SYMBOLS.indices) {
            val x = columnX(i)
            val y = rowY(i)
            val ink = if (i == selected && ColorUtils.calculateContrast(colors.ink, highlight) < 4.5)
                Color.BLACK else colors.ink
            text(canvas, SYMBOLS[i].toString(), x, y, .55f * cell, ink)
        }
        canvas.restoreToCount(count)
    }

    private fun text(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int) {
        paint.color = color
        paint.textSize = size
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
