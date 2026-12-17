package dev.tip.spatial.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import dev.tip.core.apps.SpatialAppInstance
import dev.tip.core.apps.SpatialAppLifecycle
import dev.tip.core.apps.SpatialUiComponent
import dev.tip.core.apps.SpatialUiComponentType
import kotlin.math.min
import kotlin.math.roundToInt

/** Renders validated declarative controls into an Android bitmap; apps never provide drawing code. */
internal object SpatialAppSurfaceCanvas {
    fun render(instance: SpatialAppInstance): Bitmap {
        val scale = min(
            MAX_TEXTURE_EDGE / instance.spec.surfaceWidthUnits,
            MAX_TEXTURE_EDGE / instance.spec.surfaceHeightUnits,
        )
        val width = (instance.spec.surfaceWidthUnits * scale).roundToInt().coerceIn(MIN_TEXTURE_EDGE, MAX_TEXTURE_EDGE)
        val height = (instance.spec.surfaceHeightUnits * scale).roundToInt().coerceIn(MIN_TEXTURE_EDGE, MAX_TEXTURE_EDGE)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(9, 16, 22))
            val density = min(width, height).toFloat()
            val surface = RectF(4f, 4f, width - 4f, height - 4f)
            val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(17, 28, 37) }
            canvas.drawRoundRect(surface, density * 0.025f, density * 0.025f, surfacePaint)
            val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = (density * 0.006f).coerceAtLeast(2f)
                color = Color.rgb(67, 104, 122)
            }
            canvas.drawRoundRect(surface, density * 0.025f, density * 0.025f, border)

            instance.spec.components.forEach { component ->
                drawComponent(canvas, bitmap.width, bitmap.height, component, instance)
            }
            if (instance.lifecycle != SpatialAppLifecycle.ACTIVE) drawLifecycleOverlay(canvas, width, height, instance)
        }
    }

    private fun drawComponent(
        canvas: Canvas,
        surfaceWidth: Int,
        surfaceHeight: Int,
        component: SpatialUiComponent,
        instance: SpatialAppInstance,
    ) {
        val bounds = component.bounds
        val left = (bounds.x * surfaceWidth).toFloat()
        val top = (bounds.y * surfaceHeight).toFloat()
        val right = ((bounds.x + bounds.width) * surfaceWidth).toFloat()
        val bottom = ((bounds.y + bounds.height) * surfaceHeight).toFloat()
        val rect = RectF(left, top, right, bottom)
        val corner = (rect.height() * 0.12f).coerceAtLeast(6f)
        val value = component.stateKey?.let { instance.state[it].orEmpty() }.orEmpty()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL) }

        when (component.type) {
            SpatialUiComponentType.TEXT -> {
                val text = when {
                    component.label.isNotBlank() && value.isNotBlank() -> "${component.label}  $value"
                    component.label.isNotBlank() -> component.label
                    else -> value
                }
                if (text.isNotBlank()) {
                    paint.color = Color.rgb(221, 232, 238)
                    drawContainedText(canvas, text, rect, paint, maxOf(15f, rect.height() * 0.60f), centered = false)
                }
            }
            SpatialUiComponentType.TEXT_FIELD -> {
                paint.color = if (component.id == instance.focusedComponentId) Color.rgb(27, 52, 65) else Color.rgb(23, 39, 49)
                canvas.drawRoundRect(rect, corner, corner, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = (rect.height() * 0.035f).coerceAtLeast(2f)
                paint.color = if (component.id == instance.focusedComponentId) Color.rgb(74, 204, 191) else Color.rgb(68, 102, 118)
                canvas.drawRoundRect(rect, corner, corner, paint)
                paint.style = Paint.Style.FILL
                paint.color = if (value.isBlank()) Color.rgb(153, 174, 184) else Color.WHITE
                val shownValue = if (component.secure && value.isNotEmpty()) "•".repeat(value.length) else value
                val text = shownValue.ifBlank { component.label }
                drawContainedText(canvas, text, rect, paint, rect.height() * 0.43f, centered = false)
                if (component.id == instance.focusedComponentId && !component.secure) {
                    val content = text.ifBlank { "" }
                    val cursorX = (rect.left + rect.height() * 0.20f + paint.measureText(content)).coerceAtMost(rect.right - 10f)
                    paint.color = Color.rgb(105, 232, 216)
                    paint.strokeWidth = (rect.height() * 0.025f).coerceAtLeast(2f)
                    canvas.drawLine(cursorX, rect.top + rect.height() * 0.23f, cursorX, rect.bottom - rect.height() * 0.23f, paint)
                }
            }
            SpatialUiComponentType.BUTTON -> {
                paint.color = if (component.label == "=") Color.rgb(25, 121, 114) else Color.rgb(33, 49, 60)
                canvas.drawRoundRect(rect, corner, corner, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = (rect.height() * 0.025f).coerceAtLeast(2f)
                paint.color = if (component.label == "=") Color.rgb(73, 207, 190) else Color.rgb(66, 94, 108)
                canvas.drawRoundRect(rect, corner, corner, paint)
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                drawContainedText(canvas, component.label, rect, paint, rect.height() * 0.49f, centered = true)
            }
        }
    }

    private fun drawContainedText(
        canvas: Canvas,
        text: String,
        rect: RectF,
        paint: Paint,
        requestedSize: Float,
        centered: Boolean,
    ) {
        paint.textSize = requestedSize.coerceIn(14f, 68f)
        val horizontalPadding = rect.height() * 0.20f
        val available = (rect.width() - horizontalPadding * 2f).coerceAtLeast(1f)
        val clipped = if (paint.measureText(text) <= available) text else {
            val count = paint.breakText(text, true, available, null)
            if (count <= 1) "…" else text.take(count - 1) + "…"
        }
        val x = if (centered) rect.centerX() - paint.measureText(clipped) / 2f else rect.left + horizontalPadding
        val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(clipped, x, baseline, paint)
    }

    private fun drawLifecycleOverlay(canvas: Canvas, width: Int, height: Int, instance: SpatialAppInstance) {
        val overlay = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD90B1117.toInt() }
        canvas.drawRoundRect(RectF(8f, 8f, width - 8f, height - 8f), 24f, 24f, overlay)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (min(width, height) * 0.07f).coerceIn(20f, 56f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val message = when (instance.lifecycle) {
            SpatialAppLifecycle.SUSPENDED -> "SUSPENDED"
            SpatialAppLifecycle.PERMISSION_REQUIRED -> "PERMISSION REQUIRED"
            else -> instance.lifecycle.name
        }
        canvas.drawText(message, width * 0.08f, height * 0.53f, title)
        title.textSize = (title.textSize * 0.52f).coerceAtLeast(14f)
        title.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        canvas.drawText(instance.message.orEmpty().take(80), width * 0.08f, height * 0.61f, title)
    }

    private const val MAX_TEXTURE_EDGE = 1024.0
    private const val MIN_TEXTURE_EDGE = 256
}
