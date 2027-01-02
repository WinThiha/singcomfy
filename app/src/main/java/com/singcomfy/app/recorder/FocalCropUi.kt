package com.singcomfy.app.recorder

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.singcomfy.app.ui.Pink
import com.singcomfy.app.ui.Surface1
import com.singcomfy.app.ui.Surface2
import kotlin.math.abs
import kotlin.math.roundToInt

/** Compact focal-point crop row + modal picker matching desktop FocalCropPicker.tsx. */
@Composable
internal fun FocalCropPicker(
    previewBitmap: Bitmap?,
    focus: NormalizedPoint,
    onChange: (NormalizedPoint) -> Unit,
    label: String = "Focal Point",
) {
    var open by remember { mutableStateOf(false) }
    val pctX = (focus.x * 100f).roundToInt()
    val pctY = (focus.y * 100f).roundToInt()
    val isCentered = abs(focus.x - 0.5f) < 0.01f && abs(focus.y - 0.5f) < 0.01f

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Surface2,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp)),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(width = 48.dp, height = 36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF0D0B14)),
            ) {
                if (previewBitmap != null && !previewBitmap.isRecycled) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(
                        color = Pink,
                        radius = 4.dp.toPx(),
                        center = Offset(focus.x.coerceIn(0f, 1f) * size.width, focus.y.coerceIn(0f, 1f) * size.height),
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("$pctX%, $pctY%", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            if (!isCentered) {
                TextButton(onClick = { onChange(NormalizedPoint.CENTER) }) { Text("Center", fontSize = 11.sp) }
            }
            TextButton(onClick = { open = true }) { Text("Adjust Crop", fontSize = 11.sp, color = Pink) }
        }
    }

    if (open) {
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Surface1,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp)),
            ) {
                var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
                val aspect = if (previewBitmap != null && previewBitmap.height > 0) {
                    (previewBitmap.width.toFloat() / previewBitmap.height.toFloat()).coerceIn(0.6f, 2.0f)
                } else {
                    1.5f
                }
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Backdrop Focal Point", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { open = false }) { Text("Done") }
                    }
                    Text(
                        "Tap or drag the subject you want kept in frame.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspect)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0A0812))
                            .onSizeChanged { boxSize = it }
                            .pointerInput(Unit) {
                                detectTapGestures { pos ->
                                    if (boxSize.width > 0 && boxSize.height > 0) {
                                        onChange(
                                            NormalizedPoint(
                                                (pos.x / boxSize.width).coerceIn(0f, 1f),
                                                (pos.y / boxSize.height).coerceIn(0f, 1f),
                                            ),
                                        )
                                    }
                                }
                            }
                            .pointerInput(Unit) {
                                detectDragGestures { change, _ ->
                                    change.consume()
                                    if (boxSize.width > 0 && boxSize.height > 0) {
                                        onChange(
                                            NormalizedPoint(
                                                (change.position.x / boxSize.width).coerceIn(0f, 1f),
                                                (change.position.y / boxSize.height).coerceIn(0f, 1f),
                                            ),
                                        )
                                    }
                                }
                            },
                    ) {
                        if (previewBitmap != null && !previewBitmap.isRecycled) {
                            Image(
                                bitmap = previewBitmap.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Canvas(Modifier.fillMaxSize()) {
                            val cx = focus.x.coerceIn(0f, 1f) * size.width
                            val cy = focus.y.coerceIn(0f, 1f) * size.height
                            drawCircle(Color.Black.copy(alpha = 0.45f), radius = 18.dp.toPx(), center = Offset(cx, cy))
                            drawCircle(Pink, radius = 12.dp.toPx(), center = Offset(cx, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx()))
                            drawCircle(Color.White, radius = 4.dp.toPx(), center = Offset(cx, cy))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Focus: $pctX%, $pctY%", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { onChange(NormalizedPoint.CENTER) }) { Text("Reset to center") }
                    }
                }
            }
        }
    }
}
