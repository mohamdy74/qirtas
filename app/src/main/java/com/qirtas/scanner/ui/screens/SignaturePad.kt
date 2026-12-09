package com.qirtas.scanner.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * Hand-drawn signature pad (finger/stylus). The caller owns a
 * [SignaturePadState] (strokes + pad size) so it can clear the pad and
 * render the strokes to a transparent PNG at any size. Used by the
 * saved signature stamp (Settings) and the one-off manual signature
 * (PdfDetail). Transparent background; ink is near-black.
 */
class SignaturePadState {
    var strokes by mutableStateOf<List<List<Offset>>>(emptyList())
        private set
    var padSize by mutableStateOf(IntSize.Zero)
        internal set

    fun clear() {
        strokes = emptyList()
    }

    /** True when there is at least one finished stroke to undo. */
    val canUndo: Boolean
        get() = strokes.isNotEmpty()

    /** Removes the last finished stroke (one undo step). */
    fun undo() {
        if (strokes.isNotEmpty()) strokes = strokes.dropLast(1)
    }

    fun toBitmap(): Bitmap? = renderSignatureBitmap(strokes, padSize)

    internal fun beginStroke(at: Offset) {
        current = listOf(at)
    }

    internal fun extendStroke(at: Offset) {
        current = current + at
    }

    internal fun endStroke() {
        if (current.size > 1) strokes = strokes + listOf(current)
        current = emptyList()
    }

    internal fun cancelStroke() {
        current = emptyList()
    }

    var current by mutableStateOf<List<Offset>>(emptyList())
        private set
}

@Composable
fun rememberSignaturePadState(): SignaturePadState = remember { SignaturePadState() }

@Composable
fun SignaturePad(
    state: SignaturePadState,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(200.dp)
            .background(Color.White)
            .clipToBounds()
            .onSizeChanged { state.padSize = it }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset -> state.beginStroke(offset) },
                    onDragEnd = { state.endStroke() },
                    onDragCancel = { state.cancelStroke() },
                    onDrag = { change, _ ->
                        change.consume()
                        // The finger keeps reporting positions after it
                        // leaves the pad — a stroke must end at the edge,
                        // never draw over the fields below the pad.
                        val size = state.padSize
                        if (change.position.x in 0f..size.width.toFloat() &&
                            change.position.y in 0f..size.height.toFloat()
                        ) {
                            state.extendStroke(change.position)
                        } else {
                            state.endStroke()
                        }
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            for (stroke in state.strokes) drawStroke(stroke)
            drawStroke(state.current)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStroke(stroke: List<Offset>) {
    if (stroke.size < 2) return
    val path = Path().apply {
        moveTo(stroke.first().x, stroke.first().y)
        for (i in 1 until stroke.size) lineTo(stroke[i].x, stroke[i].y)
    }
    drawPath(path, Color.Black, style = Stroke(width = 6f, cap = StrokeCap.Round))
}

/** Renders drawn strokes to a transparent bitmap of [widthPx] x [heightPx]. Null when empty. */
fun renderSignatureBitmap(
    strokes: List<List<Offset>>,
    padSize: IntSize,
    widthPx: Int = 600,
    heightPx: Int = 240
): Bitmap? {
    if (strokes.isEmpty() || padSize.width <= 0 || padSize.height <= 0) return null
    val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint().apply {
        color = android.graphics.Color.BLACK
        strokeWidth = 8f
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
        isAntiAlias = true
    }
    val sx = widthPx.toFloat() / padSize.width
    val sy = heightPx.toFloat() / padSize.height
    for (stroke in strokes) {
        if (stroke.size < 2) continue
        val path = android.graphics.Path().apply {
            moveTo(stroke.first().x * sx, stroke.first().y * sy)
            for (i in 1 until stroke.size) lineTo(stroke[i].x * sx, stroke[i].y * sy)
        }
        canvas.drawPath(path, paint)
    }
    return bitmap
}

/** Renders typed text as a signature bitmap (serif italic, centered). */
fun renderTypedSignature(text: String, widthPx: Int = 600, heightPx: Int = 240): Bitmap? {
    val clean = text.trim()
    if (clean.isEmpty()) return null
    val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint().apply {
        color = android.graphics.Color.BLACK
        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        textSize = 96f
        isAntiAlias = true
        textAlign = Paint.Align.CENTER
    }
    // Shrink until it fits.
    var size = 96f
    while (paint.measureText(clean) > widthPx - 32 && size > 24f) {
        size -= 8f
        paint.textSize = size
    }
    val y = heightPx / 2f - (paint.descent() + paint.ascent()) / 2f
    canvas.drawText(clean, widthPx / 2f, y, paint)
    return bitmap
}
