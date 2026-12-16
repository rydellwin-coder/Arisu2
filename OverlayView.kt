package com.instant.screentranslator

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import kotlin.math.max

@SuppressLint("ViewConstructor")
class OverlayView(
    context: Context,
    blocks: List<TranslatedBlock>,
    private val onDismiss: () -> Unit,
) : View(context) {

    private class Item(val rect: RectF, val layout: StaticLayout, val textTop: Float, val color: Int)

    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val location = IntArray(2)
    private val items = blocks.map(::layoutBlock) // tính sẵn, onDraw không cấp phát

    private fun layoutBlock(block: TranslatedBlock): Item {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = block.textColor }
        val box = block.box
        var size = box.height().toFloat() / block.lines * 0.85f
        val minSize = max(9 * density, size * 0.6f)
        var layout: StaticLayout
        while (true) {
            size = max(size, minSize)
            paint.textSize = size
            layout = StaticLayout.Builder
                .obtain(block.text, 0, block.text.length, paint, max(box.width(), 1))
                .setIncludePad(false)
                .build()
            if (layout.height <= box.height() * 1.1f || size <= minSize) break
            size *= 0.92f
        }
        val pad = 2 * density
        val boxHeight = max(box.height(), layout.height)
        val rect = RectF(box.left - pad, box.top - pad, box.right + pad, box.top + boxHeight + pad)
        return Item(rect, layout, box.top + (boxHeight - layout.height) / 2f, block.background)
    }

    override fun onDraw(canvas: Canvas) {
        // Đổi tọa độ màn hình (của ảnh chụp) sang tọa độ cửa sổ.
        getLocationOnScreen(location)
        canvas.translate(-location[0].toFloat(), -location[1].toFloat())
        for (item in items) {
            fill.color = item.color
            canvas.drawRoundRect(item.rect, 4 * density, 4 * density, fill)
            canvas.save()
            canvas.translate(item.rect.left + 2 * density, item.textTop)
            item.layout.draw(canvas)
            canvas.restore()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onDismiss()
        return true
    }
}
