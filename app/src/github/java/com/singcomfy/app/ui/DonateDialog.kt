package com.singcomfy.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.singcomfy.app.UpdateChecker
import com.singcomfy.app.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

private const val DONATE_BASE_URL = "https://winthiha.github.io/singcomfy/donate/"
private const val DONATE_WEB_URL = "https://winthiha.github.io/singcomfy/#donate"

private data class DonateMethod(
    val id: String,
    val label: String,
    val accountName: String,
    val accountNumber: String,
    val qrImage: String,
)

private data class DonateConfig(
    val message: String,
    val methods: List<DonateMethod>,
)

private data class DonateLoadState(
    val config: DonateConfig? = null,
    val qrBytes: Map<String, ByteArray> = emptyMap(),
    val loading: Boolean = true,
    val offlineError: Boolean = false,
)

private object DonateStore {
    private fun cacheDir(context: Context): File = File(context.cacheDir, "donate").apply { mkdirs() }
    private fun configFile(context: Context): File = File(cacheDir(context), "config.json")
    private fun qrFile(context: Context, method: DonateMethod): File {
        val key = "${method.id}\u0000${method.qrImage}\u0000${method.accountName}\u0000${method.accountNumber}"
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = digest.take(12).joinToString("") { "%02x".format(it) }
        return File(cacheDir(context), "qr_$hex.png")
    }

    fun readCached(context: Context): Pair<DonateConfig, Map<String, ByteArray>>? {
        val raw = runCatching { configFile(context).takeIf { it.exists() }?.readText() }.getOrNull() ?: return null
        val cfg = parseConfig(raw) ?: return null
        val bytes = buildMap {
            for (m in cfg.methods) {
                val f = qrFile(context, m)
                if (f.exists()) {
                    runCatching { f.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { put(m.id, it) }
                }
            }
        }
        return cfg to bytes
    }

    suspend fun fetchFresh(context: Context): Pair<DonateConfig, Map<String, ByteArray>>? = withContext(Dispatchers.IO) {
        val configReq = Request.Builder()
            .url("${DONATE_BASE_URL}config.json")
            .header("User-Agent", Http.USER_AGENT)
            .header("Cache-Control", "no-cache")
            .build()

        val rawJson = runCatching {
            Http.client.newCall(configReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull() ?: return@withContext null

        val cfg = parseConfig(rawJson) ?: return@withContext null

        val qrMap = mutableMapOf<String, ByteArray>()
        for (m in cfg.methods) {
            val targetFile = qrFile(context, m)
            val safeRel = sanitizeRelativePath(m.qrImage)
            val downloaded = if (safeRel != null) {
                val imgReq = Request.Builder()
                    .url("$DONATE_BASE_URL$safeRel")
                    .header("User-Agent", Http.USER_AGENT)
                    .header("Cache-Control", "no-cache")
                    .build()
                runCatching {
                    Http.client.newCall(imgReq).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        resp.body?.bytes()
                    }
                }.getOrNull()
            } else {
                null
            }

            if (downloaded != null && downloaded.isNotEmpty()) {
                qrMap[m.id] = downloaded
                runCatching { targetFile.writeBytes(downloaded) }
            } else {
                // Only matches if an identical (id, qrImage, accountName, accountNumber) PNG was already cached
                val cached = runCatching { targetFile.takeIf { it.exists() }?.readBytes() }.getOrNull()
                if (cached != null && cached.isNotEmpty()) qrMap[m.id] = cached
            }
        }

        // Persist config.json only after QR downloads finish so an interrupted fetch cannot publish an unmatched config
        runCatching { configFile(context).writeText(rawJson) }

        val activeFiles = cfg.methods.map { qrFile(context, it).name }.toSet()
        runCatching {
            cacheDir(context).listFiles()?.forEach { file ->
                if (file.name.endsWith(".png") && file.name !in activeFiles) {
                    file.delete()
                }
            }
        }

        cfg to qrMap
    }

    private fun sanitizeRelativePath(path: String): String? {
        val trimmed = path.trim().trimStart('/')
        if (trimmed.isEmpty() || trimmed.contains("..") || trimmed.contains("://")) return null
        return trimmed
    }

    private fun parseConfig(raw: String): DonateConfig? = runCatching {
        val obj = JSONObject(raw)
        val message = obj.optString(
            "message",
            "SingComfy is 100% free and open source with no ads. Support development via KBZPay or AYA Pay.",
        )
        val arr = obj.optJSONArray("methods") ?: return@runCatching null
        val methods = buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (!item.optBoolean("enabled", true)) continue
                val id = item.optString("id").trim()
                val label = item.optString("label").trim()
                val qrImage = item.optString("qrImage").trim()
                if (id.isEmpty() || label.isEmpty() || qrImage.isEmpty()) continue
                add(
                    DonateMethod(
                        id = id,
                        label = label,
                        accountName = item.optString("accountName").trim(),
                        accountNumber = item.optString("accountNumber").trim(),
                        qrImage = qrImage,
                    )
                )
            }
        }
        DonateConfig(message = message, methods = methods)
    }.getOrNull()

    suspend fun saveQrToGallery(context: Context, method: DonateMethod, pngBytes: ByteArray): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val safeName = method.label.replace(Regex("[^a-zA-Z0-9]+"), "_").trim('_').ifEmpty { method.id }
                val fileName = "SingComfy_${safeName}_QR.png"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SingComfy")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(pngBytes)
                    } ?: return@runCatching false
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    true
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    false
                }
            }.getOrDefault(false)
        }
}

@Composable
fun DonateDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(DonateLoadState()) }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(reloadNonce) {
        val cached = withContext(Dispatchers.IO) { DonateStore.readCached(ctx) }
        if (cached != null) {
            state = DonateLoadState(
                config = cached.first,
                qrBytes = cached.second,
                loading = false,
                offlineError = false,
            )
        } else {
            state = DonateLoadState(loading = true, offlineError = false)
        }
        val fresh = DonateStore.fetchFresh(ctx)
        if (fresh != null) {
            state = DonateLoadState(
                config = fresh.first,
                qrBytes = fresh.second,
                loading = false,
                offlineError = false,
            )
        } else {
            state = state.copy(loading = false, offlineError = true)
        }
    }

    val methods = state.config?.methods.orEmpty()
    val safeIndex = selectedIdx.coerceIn(0, (methods.size - 1).coerceAtLeast(0))
    val activeMethod = methods.getOrNull(safeIndex)
    val activeBytes = activeMethod?.let { state.qrBytes[it.id] }
    val activeBitmap: ImageBitmap? = remember(activeBytes) {
        activeBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Favorite, contentDescription = null, tint = Pink, modifier = Modifier.size(20.dp))
                Text("Support SingComfy")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = state.config?.message
                        ?: "SingComfy is 100% free and open source with no ads. Support development via KBZPay or AYA Pay.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))

                when {
                    state.loading && state.config == null -> {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(180.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = Pink, modifier = Modifier.size(28.dp))
                        }
                    }

                    state.config != null && methods.isEmpty() -> {
                        Text(
                            text = "Donations are currently paused. Thank you for using SingComfy!",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }

                    activeMethod == null -> {
                        Text(
                            text = "Couldn't load donation QR codes right now. Check your internet connection or open the website.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { reloadNonce++ }) { Text("Try again") }
                            TextButton(onClick = {
                                UpdateChecker.openExternalUrl(ctx, DONATE_WEB_URL)
                            }) { Text("Open website") }
                        }
                    }

                    else -> {
                        if (methods.size > 1) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                methods.forEachIndexed { idx, method ->
                                    FilterChip(
                                        selected = idx == safeIndex,
                                        onClick = { selectedIdx = idx },
                                        label = { Text(method.label) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = Pink.copy(alpha = 0.22f),
                                            selectedLabelColor = Color.White,
                                        ),
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.White)
                                .padding(12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (activeBitmap != null) {
                                Image(
                                    bitmap = activeBitmap,
                                    contentDescription = "${activeMethod.label} QR code",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(196.dp),
                                )
                            } else {
                                Box(
                                    modifier = Modifier.size(196.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (state.offlineError) "QR unavailable offline" else "QR unavailable right now",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.DarkGray,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        if (activeMethod.accountName.isNotEmpty()) {
                            Text(
                                text = activeMethod.accountName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                        }

                        if (activeMethod.accountNumber.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = activeMethod.accountNumber,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(4.dp))
                                TextButton(onClick = {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText(activeMethod.label, activeMethod.accountNumber))
                                    Toast.makeText(ctx, "Copied ${activeMethod.label} number", Toast.LENGTH_SHORT).show()
                                }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Copy")
                                }
                            }
                        }

                        if (activeBytes != null) {
                            Spacer(Modifier.height(6.dp))
                            FilledTonalButton(
                                enabled = !saving,
                                onClick = {
                                    saving = true
                                    scope.launch {
                                        val ok = DonateStore.saveQrToGallery(ctx, activeMethod, activeBytes)
                                        saving = false
                                        val msg = if (ok) {
                                            "Saved ${activeMethod.label} QR to Pictures/SingComfy"
                                        } else {
                                            "Couldn't save QR image"
                                        }
                                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (saving) "Saving…" else "Save QR to Gallery")
                            }
                        }

                        if (state.offlineError) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Showing cached QR (offline)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
