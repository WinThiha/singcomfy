package com.singcomfy.app.recorder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.singcomfy.app.ui.Gold
import com.singcomfy.app.ui.Pink
import com.singcomfy.app.ui.Surface1
import com.singcomfy.app.ui.Surface2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure crop math + Bitmap baker shared by ImageCropDialog, live preview, and OutputVideoExporter.
 * Keeps the original source Bitmap untouched so re-cropping and aspect switches stay non-destructive.
 */
internal object ImageCropper {
    fun rotateBitmapIfNeeded(src: Bitmap, rotationDeg: Int): Bitmap {
        val rot = ((rotationDeg % 360) + 360) % 360
        if (rot == 0) return src
        val m = Matrix().apply { postRotate(rot.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /**
     * Renders the cropped region for [targetAspect] (width / height) using normalized [crop].
     * Always fills the target frame with zero black borders.
     */
    fun renderCropped(
        source: Bitmap,
        targetAspect: Float,
        crop: CropTransform,
        maxSide: Int = 1080,
    ): Bitmap {
        val safeAspect = targetAspect.coerceIn(0.25f, 4f)
        val outW: Int
        val outH: Int
        if (safeAspect >= 1f) {
            outW = maxSide
            outH = max(64, (maxSide / safeAspect).roundToInt())
        } else {
            outH = maxSide
            outW = max(64, (maxSide * safeAspect).roundToInt())
        }

        val rot = crop.normalizedRotation
        val swapDims = rot == 90 || rot == 270
        val effW = (if (swapDims) source.height else source.width).toFloat().coerceAtLeast(1f)
        val effH = (if (swapDims) source.width else source.height).toFloat().coerceAtLeast(1f)
        val zoom = crop.zoom.coerceIn(1f, 4f)
        val baseScale = max(outW / effW, outH / effH)
        val totalScale = baseScale * zoom
        val drawW = effW * totalScale
        val drawH = effH * totalScale
        val maxPanX = max(0f, (drawW - outW) * 0.5f)
        val maxPanY = max(0f, (drawH - outH) * 0.5f)
        val ox = crop.panX.coerceIn(-1f, 1f) * maxPanX
        val oy = crop.panY.coerceIn(-1f, 1f) * maxPanY

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val m = Matrix().apply {
            postTranslate(-source.width * 0.5f, -source.height * 0.5f)
            if (rot != 0) postRotate(rot.toFloat())
            postScale(totalScale, totalScale)
            postTranslate(outW * 0.5f + ox, outH * 0.5f + oy)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(source, m, paint)
        return out
    }
}

private enum class VinylGuide(val label: String) {
    SLEEVE("Sleeve 1:1"),
    BOTH("Sleeve + Disc"),
    DISC("Disc label"),
}

private enum class AudioGuide(val label: String) {
    CLEAN("Clean"),
    SAFE("UI Safe Zone"),
}

/**
 * Concept 3: Full-screen social-media style image cropper with drag-to-pan, pinch/slider zoom,
 * 90-degree rotate, and Vinyl/Audio frame guides.
 */
@Composable
internal fun ImageCropDialog(
    source: Bitmap,
    isVinyl: Boolean,
    aspectLabel: String,
    targetAspect: Float,
    initial: CropTransform,
    onApply: (CropTransform) -> Unit,
    onCancel: () -> Unit,
) {
    var panX by remember { mutableFloatStateOf(initial.panX.coerceIn(-1f, 1f)) }
    var panY by remember { mutableFloatStateOf(initial.panY.coerceIn(-1f, 1f)) }
    var zoom by remember { mutableFloatStateOf(initial.zoom.coerceIn(1f, 4f)) }
    var rotDeg by remember { mutableIntStateOf(initial.normalizedRotation) }
    var vinylGuide by remember { mutableStateOf(VinylGuide.BOTH) }
    var audioGuide by remember { mutableStateOf(AudioGuide.SAFE) }
    var dragging by remember { mutableStateOf(false) }

    BackHandler(onBack = onCancel)

    // Render as an in-window overlay so edge-to-edge safeDrawingPadding matches RecorderReviewScreen
    // on Android 15/16 without Dialog window inset clipping.
    Box(
        Modifier
            .fillMaxSize()
            .zIndex(50f)
            .background(androidx.compose.ui.graphics.Color(0xFF09080E))
            .clickable(enabled = false) {},
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Top bar
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        if (isVinyl) "Adjust Cover Crop" else "Adjust Backdrop Crop",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = androidx.compose.ui.graphics.Color.White,
                    )
                    Text(
                        "${"%.2f".format(zoom)}x  ·  ${rotDeg}°",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = Surface2,
                    modifier = Modifier.border(1.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f), RoundedCornerShape(99.dp)),
                ) {
                    Text(
                        aspectLabel,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                    )
                }
            }

            // Frame guide toggle pills
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
            ) {
                if (isVinyl) {
                    VinylGuide.entries.forEach { g ->
                        val active = vinylGuide == g
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = if (active) Pink.copy(alpha = 0.24f) else Surface2,
                            modifier = Modifier
                                .border(
                                    1.dp,
                                    if (active) Pink else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.12f),
                                    RoundedCornerShape(99.dp),
                                )
                                .clip(RoundedCornerShape(99.dp))
                                .clickable { vinylGuide = g },
                        ) {
                            Text(
                                g.label,
                                fontSize = 11.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) androidx.compose.ui.graphics.Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                } else {
                    AudioGuide.entries.forEach { g ->
                        val active = audioGuide == g
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = if (active) Pink.copy(alpha = 0.24f) else Surface2,
                            modifier = Modifier
                                .border(
                                    1.dp,
                                    if (active) Pink else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.12f),
                                    RoundedCornerShape(99.dp),
                                )
                                .clip(RoundedCornerShape(99.dp))
                                .clickable { audioGuide = g },
                        ) {
                            Text(
                                g.label,
                                fontSize = 11.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) androidx.compose.ui.graphics.Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            // Full-width interactive crop stage
            var stageW by remember { mutableFloatStateOf(1f) }
            var stageH by remember { mutableFloatStateOf(1f) }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(androidx.compose.ui.graphics.Color(0xFF050408))
                    .pointerInput(targetAspect, rotDeg) {
                        detectTransformGestures { _, pan, gestureZoom, _ ->
                            dragging = true
                            val nextZoom = (zoom * gestureZoom).coerceIn(1f, 4f)
                            val cut = computeCutout(stageW, stageH, targetAspect)
                            val swap = rotDeg == 90 || rotDeg == 270
                            val effW = (if (swap) source.height else source.width).toFloat().coerceAtLeast(1f)
                            val effH = (if (swap) source.width else source.height).toFloat().coerceAtLeast(1f)
                            val baseScale = max(cut.width() / effW, cut.height() / effH)
                            val maxPanX = max(0f, (effW * baseScale * nextZoom - cut.width()) * 0.5f)
                            val maxPanY = max(0f, (effH * baseScale * nextZoom - cut.height()) * 0.5f)

                            val curPxX = panX * max(0f, (effW * baseScale * zoom - cut.width()) * 0.5f) + pan.x
                            val curPxY = panY * max(0f, (effH * baseScale * zoom - cut.height()) * 0.5f) + pan.y
                            zoom = nextZoom
                            panX = if (maxPanX > 0.5f) (curPxX / maxPanX).coerceIn(-1f, 1f) else 0f
                            panY = if (maxPanY > 0.5f) (curPxY / maxPanY).coerceIn(-1f, 1f) else 0f
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    stageW = size.width
                    stageH = size.height
                    val c = drawContext.canvas.nativeCanvas
                    val cut = computeCutout(size.width, size.height, targetAspect)
                    val swap = rotDeg == 90 || rotDeg == 270
                    val effW = (if (swap) source.height else source.width).toFloat().coerceAtLeast(1f)
                    val effH = (if (swap) source.width else source.height).toFloat().coerceAtLeast(1f)
                    val baseScale = max(cut.width() / effW, cut.height() / effH)
                    val totalScale = baseScale * zoom
                    val maxPanX = max(0f, (effW * totalScale - cut.width()) * 0.5f)
                    val maxPanY = max(0f, (effH * totalScale - cut.height()) * 0.5f)
                    val ox = panX * maxPanX
                    val oy = panY * maxPanY

                    val imgMatrix = Matrix().apply {
                        postTranslate(-source.width * 0.5f, -source.height * 0.5f)
                        if (rotDeg != 0) postRotate(rotDeg.toFloat())
                        postScale(totalScale, totalScale)
                        postTranslate(cut.centerX() + ox, cut.centerY() + oy)
                    }
                    val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    if (!source.isRecycled) {
                        c.drawBitmap(source, imgMatrix, bmpPaint)
                    }

                    // Dimmed scrim outside the cutout (even-odd path)
                    val scrimPath = Path().apply {
                        fillType = Path.FillType.EVEN_ODD
                        addRect(0f, 0f, size.width, size.height, Path.Direction.CW)
                        if (isVinyl && vinylGuide == VinylGuide.DISC) {
                            addCircle(cut.centerX(), cut.centerY(), min(cut.width(), cut.height()) * 0.5f, Path.Direction.CW)
                        } else {
                            addRect(cut, Path.Direction.CW)
                        }
                    }
                    val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(176, 6, 5, 10)
                        style = Paint.Style.FILL
                    }
                    c.drawPath(scrimPath, scrimPaint)

                    // Rule-of-thirds grid inside cutout
                    val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(if (dragging) 96 else 42, 255, 255, 255)
                        strokeWidth = 1.2f
                        style = Paint.Style.STROKE
                    }
                    for (i in 1..2) {
                        val gx = cut.left + cut.width() * (i / 3f)
                        val gy = cut.top + cut.height() * (i / 3f)
                        c.drawLine(gx, cut.top, gx, cut.bottom, gridPaint)
                        c.drawLine(cut.left, gy, cut.right, gy, gridPaint)
                    }

                    // Outer cutout border
                    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0xFFFF3D8B.toInt()
                        strokeWidth = 3f
                        style = Paint.Style.STROKE
                    }
                    if (isVinyl && vinylGuide == VinylGuide.DISC) {
                        c.drawCircle(cut.centerX(), cut.centerY(), min(cut.width(), cut.height()) * 0.5f, borderPaint)
                    } else {
                        c.drawRect(cut, borderPaint)
                    }

                    // Vinyl Sleeve + Disc guide (dashed gold circle)
                    if (isVinyl && vinylGuide == VinylGuide.BOTH) {
                        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(210, 245, 158, 11)
                            strokeWidth = 2.6f
                            style = Paint.Style.STROKE
                            pathEffect = android.graphics.DashPathEffect(floatArrayOf(12f, 10f), 0f)
                        }
                        val r = min(cut.width(), cut.height()) * 0.46f
                        c.drawCircle(cut.centerX(), cut.centerY(), r, discPaint)
                        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(235, 245, 158, 11)
                            textSize = 24f
                            textAlign = Paint.Align.CENTER
                            isFakeBoldText = true
                        }
                        c.drawText("DISC LABEL SAFE", cut.centerX(), cut.centerY() - r + 28f, labelPaint)
                    }

                    // Audio UI Safe Zone guide (watermark top + title/visualizer bottom band)
                    if (!isVinyl && audioGuide == AudioGuide.SAFE) {
                        val safePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(46, 139, 92, 246)
                            style = Paint.Style.FILL
                        }
                        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(175, 167, 139, 250)
                            strokeWidth = 2f
                            style = Paint.Style.STROKE
                            pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 8f), 0f)
                        }
                        val botTop = cut.bottom - cut.height() * 0.22f
                        c.drawRect(cut.left, botTop, cut.right, cut.bottom, safePaint)
                        c.drawLine(cut.left, botTop, cut.right, botTop, linePaint)
                        val lbl = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(220, 224, 215, 255)
                            textSize = 22f
                            textAlign = Paint.Align.CENTER
                            isFakeBoldText = true
                        }
                        c.drawText("TITLE & VISUALIZER ZONE", cut.centerX(), botTop + 28f, lbl)
                    }

                    // Crisp corner brackets
                    val brLen = min(cut.width(), cut.height()) * 0.08f
                    val brPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        strokeWidth = 5f
                        strokeCap = Paint.Cap.ROUND
                        style = Paint.Style.STROKE
                    }
                    if (!(isVinyl && vinylGuide == VinylGuide.DISC)) {
                        c.drawLine(cut.left, cut.top, cut.left + brLen, cut.top, brPaint)
                        c.drawLine(cut.left, cut.top, cut.left, cut.top + brLen, brPaint)
                        c.drawLine(cut.right, cut.top, cut.right - brLen, cut.top, brPaint)
                        c.drawLine(cut.right, cut.top, cut.right, cut.top + brLen, brPaint)
                        c.drawLine(cut.left, cut.bottom, cut.left + brLen, cut.bottom, brPaint)
                        c.drawLine(cut.left, cut.bottom, cut.left, cut.bottom - brLen, brPaint)
                        c.drawLine(cut.right, cut.bottom, cut.right - brLen, cut.bottom, brPaint)
                        c.drawLine(cut.right, cut.bottom, cut.right, cut.bottom - brLen, brPaint)
                    }
                }
            }

            Text(
                "Drag to pan · Pinch or slide to zoom",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )

            // Zoom slider + 90-degree rotate button
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "${"%.1f".format(zoom)}x",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.width(34.dp),
                )
                Slider(
                    value = zoom,
                    onValueChange = { zoom = it.coerceIn(1f, 4f) },
                    valueRange = 1f..4f,
                    colors = SliderDefaults.colors(
                        thumbColor = Pink,
                        activeTrackColor = Pink,
                        inactiveTrackColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.2f),
                    ),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        rotDeg = (rotDeg + 90) % 360
                        panX = 0f
                        panY = 0f
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.height(36.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.RotateRight, "Rotate 90 degrees", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("90°", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            // Footer: Reset / Cancel / Apply
            Row(
                Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        panX = 0f
                        panY = 0f
                        zoom = 1f
                        rotDeg = 0
                    },
                    modifier = Modifier.weight(0.8f).height(42.dp),
                ) {
                    Text("Reset", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).height(42.dp),
                ) {
                    Text("Cancel", fontSize = 13.sp)
                }
                Button(
                    onClick = { onApply(CropTransform(panX, panY, zoom, rotDeg)) },
                    colors = ButtonDefaults.buttonColors(containerColor = Pink),
                    modifier = Modifier.weight(1.2f).height(42.dp),
                ) {
                    Text("Apply", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = androidx.compose.ui.graphics.Color.White)
                }
            }
        }
    }
}

private fun computeCutout(stageW: Float, stageH: Float, aspect: Float): RectF {
    val maxW = stageW * 0.88f
    val maxH = stageH * 0.88f
    val safeAspect = aspect.coerceIn(0.25f, 4f)
    val w: Float
    val h: Float
    if (maxW / maxH > safeAspect) {
        h = maxH
        w = h * safeAspect
    } else {
        w = maxW
        h = w / safeAspect
    }
    val cx = stageW * 0.5f
    val cy = stageH * 0.5f
    return RectF(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
}
