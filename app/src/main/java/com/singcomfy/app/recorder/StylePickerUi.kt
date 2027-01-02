package com.singcomfy.app.recorder

import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.singcomfy.app.ui.Pink
import com.singcomfy.app.ui.Surface1
import com.singcomfy.app.ui.Surface2
import kotlin.math.PI
import kotlin.math.sin

private val PREVIEW_BINS = FloatArray(28) { i ->
    (0.32f + 0.42f * kotlin.math.abs(sin(i * 0.42f))).coerceIn(0.12f, 0.92f)
}

@Composable
internal fun ActiveStyleRow(
    label: String,
    valueLabel: String,
    palette: VisualizerPalette,
    vinylStyle: VinylStyle? = null,
    visualizerStyle: VisualizerStyle? = null,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Surface2,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier
                    .size(width = 52.dp, height = 38.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0D0B14)),
            ) {
                StylePreviewCanvas(
                    vinylStyle = vinylStyle,
                    visualizerStyle = visualizerStyle,
                    palette = palette,
                    timeSec = 1.4f,
                    songTitle = "Cover",
                    backdrop = null,
                    backdropFocus = NormalizedPoint.CENTER,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(valueLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("Change", fontSize = 12.sp, color = Pink, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun StylePreviewCanvas(
    vinylStyle: VinylStyle?,
    visualizerStyle: VisualizerStyle?,
    palette: VisualizerPalette,
    timeSec: Float,
    songTitle: String,
    backdrop: Bitmap?,
    backdropFocus: NormalizedPoint,
    modifier: Modifier = Modifier,
) {
    val bins = remember(timeSec) {
        FloatArray(28) { i ->
            val wave = sin(timeSec * 2.6f + i * 0.48f) * 0.25f + 0.52f
            (wave * PREVIEW_BINS[i] * 1.4f).coerceIn(0.08f, 0.96f)
        }
    }
    val bass = (bins[0] + bins[1] + bins[2]) / 3f
    Canvas(modifier = modifier) {
        val nc = drawContext.canvas.nativeCanvas
        val w = size.width
        val h = size.height
        if (vinylStyle != null) {
            VinylStyles.draw(
                canvas = nc,
                style = vinylStyle,
                w = w,
                h = h,
                artwork = backdrop,
                bins = bins,
                bass = bass,
                timeSec = timeSec,
                durationSec = 180f,
                songTitle = songTitle,
                palette = palette,
                backdropFocus = backdropFocus,
            )
        } else {
            nc.drawColor(AColor.rgb(13, 11, 20))
            val st = visualizerStyle ?: VisualizerStyle.BARS
            if (st != VisualizerStyle.OFF) {
                RecorderVisualizers.draw(nc, st, bins, w, h, timeSec, palette, null, bass)
            }
        }
    }
}

@Composable
internal fun VinylStylePickerDialog(
    selected: VinylStyle,
    palette: VisualizerPalette,
    songTitle: String,
    backdrop: Bitmap?,
    backdropFocus: NormalizedPoint,
    onSelect: (VinylStyle) -> Unit,
    onPaletteChange: (VisualizerPalette) -> Unit,
    onDismiss: () -> Unit,
) {
    var timeSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val t0 = withFrameNanos { it }
        while (true) {
            withFrameNanos { now -> timeSec = ((now - t0) / 1_000_000_000.0).toFloat() }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Surface1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp)),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Vinyl Card Style", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF09080F)),
                    contentAlignment = Alignment.Center,
                ) {
                    StylePreviewCanvas(
                        vinylStyle = selected,
                        visualizerStyle = null,
                        palette = palette,
                        timeSec = timeSec,
                        songTitle = songTitle,
                        backdrop = backdrop,
                        backdropFocus = backdropFocus,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VisualizerPalette.entries.forEach { pal ->
                        FilterChip(
                            selected = palette == pal,
                            onClick = { onPaletteChange(pal) },
                            label = { Text(pal.label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pink.copy(alpha = 0.25f)),
                        )
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().height(250.dp),
                ) {
                    items(VinylStyle.entries) { style ->
                        val active = style == selected
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) Pink.copy(alpha = 0.18f) else Surface2)
                                .border(1.dp, if (active) Pink else Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp))
                                .clickable { onSelect(style) }
                                .padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            StylePreviewCanvas(
                                vinylStyle = style,
                                visualizerStyle = null,
                                palette = palette,
                                timeSec = 1.6f,
                                songTitle = songTitle.ifBlank { "Cover" },
                                backdrop = null,
                                backdropFocus = NormalizedPoint.CENTER,
                                modifier = Modifier.fillMaxWidth().aspectRatio(1.45f).clip(RoundedCornerShape(8.dp)),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(style.label, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VisualizerStylePickerDialog(
    selected: VisualizerStyle,
    palette: VisualizerPalette,
    onSelect: (VisualizerStyle) -> Unit,
    onPaletteChange: (VisualizerPalette) -> Unit,
    onDismiss: () -> Unit,
) {
    var timeSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val t0 = withFrameNanos { it }
        while (true) {
            withFrameNanos { now -> timeSec = ((now - t0) / 1_000_000_000.0).toFloat() }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Surface1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp)),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Visualizer Style", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF0D0B14)),
                ) {
                    StylePreviewCanvas(
                        vinylStyle = null,
                        visualizerStyle = selected,
                        palette = palette,
                        timeSec = timeSec,
                        songTitle = "",
                        backdrop = null,
                        backdropFocus = NormalizedPoint.CENTER,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VisualizerPalette.entries.forEach { pal ->
                        FilterChip(
                            selected = palette == pal,
                            onClick = { onPaletteChange(pal) },
                            label = { Text(pal.label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pink.copy(alpha = 0.25f)),
                        )
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().height(250.dp),
                ) {
                    items(VisualizerStyle.entries) { style ->
                        val active = style == selected
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) Pink.copy(alpha = 0.18f) else Surface2)
                                .border(1.dp, if (active) Pink else Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp))
                                .clickable { onSelect(style) }
                                .padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            StylePreviewCanvas(
                                vinylStyle = null,
                                visualizerStyle = style,
                                palette = palette,
                                timeSec = (PI * 0.4).toFloat(),
                                songTitle = "",
                                backdrop = null,
                                backdropFocus = NormalizedPoint.CENTER,
                                modifier = Modifier.fillMaxWidth().aspectRatio(1.9f).clip(RoundedCornerShape(8.dp)),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(style.label, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
