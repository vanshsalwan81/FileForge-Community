package com.fileforge.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.content.Context
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import com.fileforge.app.engine.ImageEngine
import com.fileforge.app.engine.ImageFormat
import com.fileforge.app.engine.MediaEngine
import com.fileforge.app.engine.WavEngine
import com.fileforge.app.engine.ZipEngine
import com.fileforge.app.engine.PdfEngine
import com.fileforge.app.security.SecureLocalStore
import com.fileforge.app.security.RootDetector

private val Bg = Color(0xFF0B0D14)
private val Panel = Color(0xFF151927)
private val PanelRaised = Color(0xFF1D2335)
private val Purple = Color(0xFF9B7BFF)
private val PurpleLight = Color(0xFFC4B2FF)
private val Muted = Color(0xFFA4ABC0)
private val Green = Color(0xFF65E6BD)
private val White = Color(0xFFF5F3FF)
private val Border = Color(0xFF30374D)

private enum class ToolTab { IMAGE, AUDIO, VIDEO, ZIP, PDF, IMAGE_TOOLKIT, PDF_TOOLKIT }
private enum class AudioMode { VIDEO_TO_MP3, AUDIO_TO_WAV }

private const val FREE_DAILY_LIMIT = 5

private class LocalQuota(context: Context) {
    private val prefs = context.getSharedPreferences("fileforge_secure_quota", Context.MODE_PRIVATE)
    private val secureStore = SecureLocalStore(prefs, "fileforge_quota_aes_key")

    private data class State(val windowStart: Long, val used: Int)

    private fun readState(): State? {
        val raw = secureStore.readString("quota_state") ?: return null
        val parts = raw.split("|")
        if (parts.size != 2) return null
        val start = parts[0].toLongOrNull() ?: return null
        val used = parts[1].toIntOrNull()?.coerceIn(0, FREE_DAILY_LIMIT) ?: return null
        return State(start, used)
    }

    private fun writeState(state: State) {
        secureStore.writeString("quota_state", "${state.windowStart}|${state.used}")
    }

    fun remaining(): Int {
        val now = System.currentTimeMillis()
        val state = readState()
        if (state == null || now < state.windowStart ||
            now - state.windowStart >= TimeUnit.HOURS.toMillis(24)
        ) {
            writeState(State(now, 0))
            return FREE_DAILY_LIMIT
        }
        return (FREE_DAILY_LIMIT - state.used).coerceAtLeast(0)
    }

    fun recordSuccessfulConversion() {
        remaining() // initializes or rolls over the encrypted 24-hour window
        val state = readState() ?: State(System.currentTimeMillis(), 0)
        writeState(state.copy(used = (state.used + 1).coerceAtMost(FREE_DAILY_LIMIT)))
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val rootedEnvironment = RootDetector.isRooted()
        setContent {
            if (rootedEnvironment) {
                RootBlockedScreen(onClose = { finishAffinity() })
            } else {
                FileForgeApp()
            }
        }
    }

    @Composable
    private fun FileForgeApp() {
        val context = LocalContext.current
        var tab by remember { mutableStateOf(ToolTab.IMAGE) }
        var showMoreTools by remember { mutableStateOf(false) }
        var input by remember { mutableStateOf<Uri?>(null) }
        var filename by remember { mutableStateOf("No file selected yet") }
        var imageFormat by remember { mutableStateOf(ImageFormat.PNG) }
        var imageOperation by remember { mutableStateOf("convert") }
        var imageQuality by remember { mutableIntStateOf(85) }
        var imageWidth by remember { mutableStateOf("1920") }
        var imageHeight by remember { mutableStateOf("1080") }
        var imageRotation by remember { mutableIntStateOf(90) }
        var mp3Bitrate by remember { mutableIntStateOf(128) }
        var audioMode by remember { mutableStateOf(AudioMode.VIDEO_TO_MP3) }
        var zipInputs by remember { mutableStateOf<List<Uri>>(emptyList()) }
        var pdfInputs by remember { mutableStateOf<List<Uri>>(emptyList()) }
        var pdfPageNumbers by remember { mutableStateOf("1") }
        var pdfPageOrder by remember { mutableStateOf("1,2") }
        var pdfWatermark by remember { mutableStateOf("FILEFORGE COMMUNITY") }
        var pdfRotation by remember { mutableIntStateOf(90) }
        var pendingPdfAction by remember { mutableStateOf("") }
        // Batch UI state is scoped to the active tool tab so image results never
        // appear in the audio or video converters.
        var batchInputs by remember(tab) { mutableStateOf<List<Uri>>(emptyList()) }
        var batchProgress by remember(tab) { mutableIntStateOf(0) }
        var batchTotal by remember(tab) { mutableIntStateOf(0) }
        var batchStatus by remember(tab) { mutableStateOf("") }
        var status by remember { mutableStateOf("Choose a file and configure your output.") }
        var busy by remember { mutableStateOf(false) }
        var lastSuccess by remember { mutableStateOf(false) }
        var remaining by remember { mutableIntStateOf(LocalQuota(this).remaining()) }
        var showLimitDialog by remember { mutableStateOf(false) }
        var showProDialog by remember { mutableStateOf(false) }
        val quota = remember { LocalQuota(this) }
        val scope = rememberCoroutineScope()

        fun choose(uri: Uri?) {
            input = uri
            filename = uri?.lastPathSegment?.substringAfterLast('/') ?: "No file selected yet"
            status = if (uri == null) "Choose a file and configure your output." else "File ready for conversion."
            lastSuccess = false
        }

        fun queryDisplayName(uri: Uri): String? =
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }

        // Android Photo Picker opens the gallery directly and grants access only to the selected image.
        val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { choose(it) }
        val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { choose(it) }
        val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { choose(it) }
        val batchPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val limits = when (tab) {
                ToolTab.IMAGE -> Triple(50, 25L, 250L)
                ToolTab.AUDIO -> Triple(15, 100L, 500L)
                ToolTab.VIDEO -> Triple(5, 500L, 1024L)
                else -> Triple(0, 0L, 0L)
            }
            val maxCount = limits.first
            val maxEach = limits.second * 1024L * 1024L
            val maxTotal = limits.third * 1024L * 1024L
            var totalBytes = 0L
            val accepted = mutableListOf<Uri>()
            var rejected = 0
            for (uri in uris) {
                val size = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getLong(0).takeIf { it >= 0 } else null
                }
                if (size == null || size > maxEach || accepted.size >= maxCount || totalBytes + size > maxTotal) {
                    rejected++
                } else {
                    accepted.add(uri)
                    totalBytes += size
                }
            }
            batchInputs = accepted
            batchProgress = 0
            batchTotal = 0
            batchStatus = "${accepted.size} selected · ${"%.1f".format(totalBytes / 1048576.0)} MB" +
                if (rejected > 0) " · $rejected rejected by limits/unknown size" else ""
            status = batchStatus
        }
        val batchFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null && batchInputs.isNotEmpty()) {
                val files = batchInputs.toList()
                val selectedTab = tab
                val selectedFormat = imageFormat
                val selectedAudioMode = audioMode
                val selectedBitrate = mp3Bitrate
                scope.launch {
                    busy = true
                    batchProgress = 0
                    batchTotal = files.size
                    var succeeded = 0
                    var failed = 0
                    try {
                        val folder = DocumentFile.fromTreeUri(this@MainActivity, tree)
                            ?: throw IllegalStateException("Cannot access the selected output folder.")
                        for ((index, uri) in files.withIndex()) {
                            try {
                                val rawName = queryDisplayName(uri) ?: "File_${index + 1}"
                                val baseName = rawName.substringBeforeLast('.', rawName).replace(Regex("[^A-Za-z0-9._-]"), "_").take(70)
                                val (mime, extension) = when (selectedTab) {
                                    ToolTab.IMAGE -> selectedFormat.mimeType to selectedFormat.extension
                                    ToolTab.AUDIO -> if (selectedAudioMode == AudioMode.VIDEO_TO_MP3) "audio/mpeg" to "mp3" else "audio/wav" to "wav"
                                    ToolTab.VIDEO -> "video/mp4" to "mp4"
                                    else -> throw IllegalStateException("Batch conversion is available for image, audio and video.")
                                }
                                val output = folder.createFile(mime, "${baseName}_converted.$extension")
                                    ?: throw IllegalStateException("Could not create output file.")
                                when (selectedTab) {
                                    ToolTab.IMAGE -> withContext(Dispatchers.IO) { ImageEngine.convert(this@MainActivity, uri, output.uri, selectedFormat) }
                                    ToolTab.AUDIO -> withContext(Dispatchers.IO) {
                                        if (selectedAudioMode == AudioMode.VIDEO_TO_MP3) MediaEngine.extractAudioToMp3(this@MainActivity, uri, output.uri, selectedBitrate)
                                        else WavEngine.convertToWav(this@MainActivity, uri, output.uri)
                                    }
                                    ToolTab.VIDEO -> MediaEngine.convertVideoToMp4(this@MainActivity, uri, output.uri)
                                    else -> Unit
                                }
                                succeeded++
                            } catch (_: Exception) {
                                failed++
                            }
                            batchProgress = index + 1
                            batchStatus = "Processed ${index + 1}/${files.size} · $succeeded succeeded · $failed failed"
                        }
                        status = "Batch finished: $succeeded succeeded, $failed failed."
                        batchInputs = emptyList()
                    } catch (e: Exception) {
                        status = "Batch stopped: ${e.localizedMessage ?: e.javaClass.simpleName}"
                    } finally {
                        busy = false
                    }
                }
            }
        }
        val zipFilesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            zipInputs = uris
            status = if (uris.isEmpty()) "No files selected for ZIP." else "${uris.size} files selected for archive."
            lastSuccess = false
        }
        val zipArchivePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) { input = uri; filename = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected ZIP archive"; status = "ZIP archive selected. Choose an extraction folder." }
        }
        val zipOutputPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { destination ->
            if (destination != null && zipInputs.isNotEmpty()) scope.launch {
                busy = true; lastSuccess = false; status = "Creating ZIP locally…"
                try { withContext(Dispatchers.IO) { ZipEngine.createZip(this@MainActivity, zipInputs, destination) }; status = "ZIP archive created successfully."; lastSuccess = true; zipInputs = emptyList() }
                catch (e: Exception) { status = "ZIP creation failed: ${e.localizedMessage ?: e.javaClass.simpleName}" }
                finally { busy = false }
            }
        }
        val zipTreePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            val archive = input
            if (tree != null && archive != null) scope.launch {
                busy = true; lastSuccess = false; status = "Extracting ZIP locally…"
                try { withContext(Dispatchers.IO) { ZipEngine.extractZip(this@MainActivity, archive, tree) }; status = "ZIP archive extracted successfully."; lastSuccess = true }
                catch (e: Exception) { status = "ZIP extraction failed: ${e.localizedMessage ?: e.javaClass.simpleName}" }
                finally { busy = false }
            }
        }

        val pdfImagesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            pdfInputs = uris
            status = if (uris.isEmpty()) "No images selected." else "${uris.size} images selected for PDF."
        }
        val pdfMergePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            pdfInputs = uris
            status = if (uris.isEmpty()) "No PDFs selected." else "${uris.size} PDFs selected for merging."
        }
        val pdfSinglePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) { input = uri; filename = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected PDF"; status = "PDF selected." }
        }
        val pdfOutputPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destination ->
            if (destination != null) {
                val selected = pdfInputs.toList()
                scope.launch {
                    busy = true; lastSuccess = false
                    try {
                        withContext(Dispatchers.IO) { PdfEngine.imagesToPdf(this@MainActivity, selected, destination) }
                        status = "PDF created successfully."; lastSuccess = true; pdfInputs = emptyList()
                    } catch (e: Exception) { status = "PDF creation failed: ${e.localizedMessage ?: e.javaClass.simpleName}" }
                    finally { busy = false }
                }
            }
        }
        val pdfMergeOutputPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destination ->
            if (destination != null) {
                val selected = pdfInputs.toList()
                scope.launch {
                    busy = true; lastSuccess = false
                    try {
                        withContext(Dispatchers.IO) { PdfEngine.merge(this@MainActivity, selected, destination) }
                        status = "PDFs merged successfully."; lastSuccess = true; pdfInputs = emptyList()
                    } catch (e: Exception) { status = "PDF merge failed: ${e.localizedMessage ?: e.javaClass.simpleName}" }
                    finally { busy = false }
                }
            }
        }
        val pdfFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            val source = input
            if (tree != null && source != null) scope.launch {
                busy = true; lastSuccess = false
                try { withContext(Dispatchers.IO) { PdfEngine.splitIntoPages(this@MainActivity, source, tree) }; status = "PDF pages extracted into separate files."; lastSuccess = true }
                catch (e: Exception) { status = "PDF split failed: ${e.localizedMessage ?: e.javaClass.simpleName}" }
                finally { busy = false }
            }
        }
        val pdfTransformOutputPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destination ->
            val source = input
            if (destination != null && source != null) scope.launch {
                busy = true; lastSuccess = false
                try {
                    withContext(Dispatchers.IO) { PdfEngine.rotateAllPages(this@MainActivity, source, destination) }
                    status = "PDF pages rotated successfully."; lastSuccess = true
                } catch (e: Exception) { status = "PDF operation failed: ${e.localizedMessage ?: e.javaClass.simpleName}" }
                finally { busy = false }
            }
        }
        val pdfOptimizeOutputPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destination ->
            val source = input
            if (destination != null && source != null) scope.launch {
                busy = true; lastSuccess = false
                try {
                    withContext(Dispatchers.IO) { PdfEngine.optimize(this@MainActivity, source, destination) }
                    status = "PDF re-saved successfully. File size may vary."; lastSuccess = true
                } catch (e: Exception) { status = "PDF optimization failed: ${e.localizedMessage ?: e.javaClass.simpleName}" }
                finally { busy = false }
            }
        }

        val pdfAdvancedOutputPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destination ->
            val source = input
            val action = pendingPdfAction
            if (destination != null && source != null) scope.launch {
                busy = true; lastSuccess = false
                try {
                    withContext(Dispatchers.IO) {
                        when (action) {
                            "delete" -> PdfEngine.deletePages(this@MainActivity, source, destination, pdfPageNumbers)
                            "reorder" -> PdfEngine.reorderPages(this@MainActivity, source, destination, pdfPageOrder)
                            "rotate" -> PdfEngine.rotateSelectedPages(this@MainActivity, source, destination, pdfPageNumbers, pdfRotation)
                            "watermark" -> PdfEngine.addWatermark(this@MainActivity, source, destination, pdfWatermark)
                        }
                    }
                    status = when (action) {
                        "delete" -> "Selected pages deleted in the new PDF."
                        "reorder" -> "PDF pages reordered successfully."
                        "rotate" -> "Selected pages rotated in the new PDF."
                        "watermark" -> "Watermark added to the new PDF."
                        else -> "PDF saved successfully."
                    }
                    lastSuccess = true
                } catch (e: Exception) { status = "PDF operation failed: ${e.localizedMessage ?: e.javaClass.simpleName}" }
                finally { busy = false; pendingPdfAction = "" }
            }
        }

        val savePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val source = input
            val destination = result.data?.data
            if (result.resultCode == RESULT_OK && source != null && destination != null) {
                scope.launch {
                    busy = true
                    lastSuccess = false
                    status = "Working locally… please keep FileForge open."
                    try {
                        when (tab) {
                            ToolTab.IMAGE, ToolTab.IMAGE_TOOLKIT -> withContext(Dispatchers.IO) {
                                if (imageOperation == "convert") ImageEngine.convert(this@MainActivity, source, destination, imageFormat)
                                else ImageEngine.process(this@MainActivity, source, destination, imageFormat, imageOperation, imageQuality,
                                    imageWidth.toIntOrNull() ?: 1920, imageHeight.toIntOrNull() ?: 1080, imageRotation)
                            }
                            ToolTab.AUDIO -> withContext(Dispatchers.IO) {
                                if (audioMode == AudioMode.VIDEO_TO_MP3) MediaEngine.extractAudioToMp3(this@MainActivity, source, destination, mp3Bitrate)
                                else WavEngine.convertToWav(this@MainActivity, source, destination)
                            }
                            ToolTab.VIDEO -> MediaEngine.convertVideoToMp4(this@MainActivity, source, destination)
                            ToolTab.ZIP -> throw IllegalStateException("Use the ZIP tools above.")
                            ToolTab.PDF, ToolTab.PDF_TOOLKIT -> throw IllegalStateException("Use the PDF tools above.")
                        }
                        if (!BuildConfig.IS_COMMUNITY) {
                            quota.recordSuccessfulConversion()
                            remaining = quota.remaining()
                        }
                        status = "Your converted file has been saved successfully."
                        lastSuccess = true
                    } catch (e: Exception) {
                        status = "Conversion failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
                        lastSuccess = false
                    } finally {
                        busy = false
                    }
                }
            }
        }

        fun save() {
            if (!BuildConfig.IS_COMMUNITY) {
                remaining = quota.remaining()
                if (remaining <= 0) {
                    showLimitDialog = true
                    return
                }
            }
            val (mime, name) = when (tab) {
                ToolTab.IMAGE, ToolTab.IMAGE_TOOLKIT -> imageFormat.mimeType to "FileForge_${imageOperation}.${imageFormat.extension}"
                ToolTab.AUDIO -> if (audioMode == AudioMode.VIDEO_TO_MP3) "audio/mpeg" to "FileForge_Audio.mp3" else "audio/wav" to "FileForge_Audio.wav"
                ToolTab.VIDEO -> "video/mp4" to "FileForge_Video.mp4"
                ToolTab.ZIP -> "application/zip" to "FileForge_Archive.zip"
                ToolTab.PDF, ToolTab.PDF_TOOLKIT -> "application/pdf" to "FileForge_Output.pdf"
            }
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mime
                putExtra(Intent.EXTRA_TITLE, name)
            }
            savePicker.launch(intent)
        }

        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = Purple,
                onPrimary = Color(0xFF160D32),
                secondary = Green,
                background = Bg,
                surface = Panel,
                onSurface = White
            )
        ) {
            Surface(Modifier.fillMaxSize(), color = Bg) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    // Brand header
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(id = R.drawable.fileforge_brand_icon),
                                contentDescription = "FileForge app icon",
                                modifier = Modifier.size(58.dp).clip(RoundedCornerShape(17.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Column(
                                modifier = Modifier
                                    .padding(start = 12.dp)
                                    .weight(1f)
                            ) {
                                Text("FileForge", color = White, fontSize = 25.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.7).sp)
                                Text(
                                    "COMMUNITY EDITION",
                                    color = Muted,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.1.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Surface(color = Color(0xFF12352F), shape = CircleShape) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(Green))
                                Text(
                                    "OFFLINE · FILES STAY ON THIS DEVICE",
                                    color = Green,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.45.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    // Hero panel
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(Brush.linearGradient(listOf(Color(0xFF272044), Color(0xFF171B2B), Color(0xFF151927))))
                            .border(1.dp, Color(0xFF38304F), RoundedCornerShape(24.dp))
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Text("YOUR FILES. YOUR DEVICE.", color = Green, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.7.sp)
                        Text("Convert anything.", color = White, fontSize = 29.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp)
                        Text(
                            "Fast, private and processed right on your device.",
                            color = Muted,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 5.dp)) {
                            FeaturePill("PRIVATE")
                            FeaturePill("NO UPLOADS")
                            FeaturePill("ON-DEVICE")
                        }
                    }

                    // Swipeable primary tools; ZIP and PDF are in the trailing arrow menu.
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text("CHOOSE A TOOL", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        Row(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(Panel).padding(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                listOf(ToolTab.IMAGE, ToolTab.AUDIO, ToolTab.VIDEO).forEach { item ->
                                    val selected = tab == item
                                    val label = when (item) {
                                        ToolTab.IMAGE -> "▧  Image"
                                        ToolTab.AUDIO -> "♫  Audio"
                                        ToolTab.VIDEO -> "▶  Video"
                                        else -> ""
                                    }
                                    Box(
                                        modifier = Modifier.widthIn(min = 112.dp)
                                            .clip(RoundedCornerShape(13.dp))
                                            .background(if (selected) Purple else Color.Transparent)
                                            .clickable { tab = item; choose(null) }
                                            .padding(horizontal = 17.dp, vertical = 16.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(label, color = if (selected) Color(0xFF160D32) else Muted,
                                            fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                            maxLines = 1)
                                    }
                                }
                            }
                            Box {
                                Box(
                                    modifier = Modifier.padding(start = 5.dp).size(48.dp)
                                        .clip(RoundedCornerShape(13.dp)).background(Color(0xFF252B3D))
                                        .clickable { showMoreTools = true },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("→", color = PurpleLight, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                                }
                                DropdownMenu(expanded = showMoreTools, onDismissRequest = { showMoreTools = false },
                                    containerColor = PanelRaised) {
                                    DropdownMenuItem(
                                        text = { Text("ZIP tools", color = White, fontWeight = FontWeight.SemiBold) },
                                        onClick = { showMoreTools = false; tab = ToolTab.ZIP; choose(null) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("PDF tools · Create / Merge / Split", color = White, fontWeight = FontWeight.SemiBold) },
                                        onClick = { showMoreTools = false; tab = ToolTab.PDF; choose(null) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("PDF Toolkit 2.0 · Edit pages", color = PurpleLight, fontWeight = FontWeight.Bold) },
                                        onClick = { showMoreTools = false; tab = ToolTab.PDF_TOOLKIT; choose(null) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Image Toolkit 2.0 · Edit images", color = PurpleLight, fontWeight = FontWeight.Bold) },
                                        onClick = { showMoreTools = false; tab = ToolTab.IMAGE_TOOLKIT; choose(null) }
                                    )
                                }
                            }
                        }
                    }

                    // Main tool card
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = Panel),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Border)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(19.dp),
                            verticalArrangement = Arrangement.spacedBy(15.dp)
                        ) {
                            when (tab) {
                                ToolTab.IMAGE -> {
                                    ToolHeading("IMAGE STUDIO", "PNG  ·  JPG  ·  WEBP", "Turn images into the format you need.")
                                    Text("Choose an image", color = White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                    FilePickerButton("Open gallery", "▧") {
                                        imagePicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    }
                                    SelectedFile(filename, input != null)
                                    SectionLabel("OUTPUT FORMAT")
                                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                        ImageFormat.values().forEach { format ->
                                            FilterChip(
                                                selected = imageFormat == format,
                                                onClick = { imageFormat = format },
                                                label = { Text(format.extension.uppercase(), fontWeight = FontWeight.SemiBold) },
                                                colors = FilterChipDefaults.filterChipColors(
                                                    selectedContainerColor = Color(0xFF3B315C),
                                                    selectedLabelColor = PurpleLight
                                                )
                                            )
                                        }
                                    }
                                    BatchControls(batchInputs.size, batchStatus, batchProgress, batchTotal, busy,
                                        onSelect = { batchPicker.launch(arrayOf("image/*")) },
                                        onRun = { batchFolderPicker.launch(null) })
                                }

                                ToolTab.IMAGE_TOOLKIT -> {
                                    ToolHeading("IMAGE TOOLKIT 2.0", "COMPRESS · RESIZE · EDIT", "Optimize and edit image copies locally on your device.")
                                    Text("Choose an image", color = White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                    FilePickerButton("Open gallery", "▧") {
                                        imagePicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    }
                                    SelectedFile(filename, input != null)
                                    SectionLabel("IMAGE TOOLKIT 2.0")
                                    Text("Choose an operation", color = White, fontWeight = FontWeight.SemiBold)
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf("compress" to "Compress / optimize", "resize" to "Resize", "rotate" to "Rotate", "grayscale" to "Grayscale", "metadata" to "Remove EXIF metadata").chunked(2).forEach { rowItems ->
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                rowItems.forEach { (key, label) ->
                                                    FilterChip(selected = imageOperation == key, onClick = { imageOperation = key }, label = { Text(label) })
                                                }
                                            }
                                        }
                                    }
                                    if (imageOperation == "compress") {
                                        SectionLabel("OUTPUT QUALITY · ${imageQuality}%")
                                        Slider(value = imageQuality.toFloat(), onValueChange = { imageQuality = it.toInt() }, valueRange = 10f..100f)
                                    }
                                    if (imageOperation == "resize") {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedTextField(value = imageWidth, onValueChange = { imageWidth = it.filter(Char::isDigit).take(5) }, label = { Text("Width px") }, modifier = Modifier.weight(1f), singleLine = true)
                                            OutlinedTextField(value = imageHeight, onValueChange = { imageHeight = it.filter(Char::isDigit).take(5) }, label = { Text("Height px") }, modifier = Modifier.weight(1f), singleLine = true)
                                        }
                                        Text("Dimensions are limited to 12,000 × 12,000 pixels. Aspect ratio is not automatically preserved.", color = Muted, fontSize = 12.sp)
                                    }
                                    if (imageOperation == "rotate") {
                                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) { listOf(90, 180, 270).forEach { angle -> FilterChip(selected = imageRotation == angle, onClick = { imageRotation = angle }, label = { Text("${angle}°") }) } }
                                    }
                                    if (imageOperation == "metadata") InfoNote("The exported copy is re-encoded without source EXIF metadata. The original file is unchanged.")
                                    if (imageOperation == "compress") InfoNote("Compression is best-effort. Some images may not become smaller, especially PNG files.")
                                    InfoNote("Advanced image tools are available here. Original files are never overwritten.")
                                }
                                ToolTab.AUDIO -> {
                                    ToolHeading("AUDIO CONVERTER", "MP3  ·  WAV", "Convert audio files locally on your device.")
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilterChip(selected = audioMode == AudioMode.VIDEO_TO_MP3, onClick = { audioMode = AudioMode.VIDEO_TO_MP3; choose(null) }, label = { Text("Video → MP3") })
                                        FilterChip(selected = audioMode == AudioMode.AUDIO_TO_WAV, onClick = { audioMode = AudioMode.AUDIO_TO_WAV; choose(null) }, label = { Text("Audio → WAV") })
                                    }
                                    if (audioMode == AudioMode.VIDEO_TO_MP3) {
                                        Text("Extract audio as MP3", color = White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                        Text("Choose a video file with an audio track.", color = Muted, fontSize = 13.sp)
                                        FilePickerButton("Choose video", "♫") { videoPicker.launch(arrayOf("video/*")) }
                                        SelectedFile(filename, input != null)
                                        SectionLabel("MP3 BITRATE")
                                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                            listOf(128, 192, 256, 320).forEach { rate -> FilterChip(selected = mp3Bitrate == rate, onClick = { mp3Bitrate = rate }, label = { Text("$rate", fontWeight = FontWeight.SemiBold) }) }
                                        }
                                        OutputTag("MP3  ·  MPEG AUDIO LAYER III")
                                    } else {
                                        Text("Convert MP3 or supported audio to WAV", color = White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                        Text("Decodes to standard 16-bit PCM WAV. Sample rate and channels follow the decoded source.", color = Muted, fontSize = 13.sp)
                                        FilePickerButton("Choose audio file", "♫") { audioPicker.launch(arrayOf("audio/*")) }
                                        SelectedFile(filename, input != null)
                                        OutputTag("WAV  ·  PCM 16-BIT")
                                    }
                                    BatchControls(batchInputs.size, batchStatus, batchProgress, batchTotal, busy,
                                        onSelect = { batchPicker.launch(if (audioMode == AudioMode.VIDEO_TO_MP3) arrayOf("video/*") else arrayOf("audio/*")) },
                                        onRun = { batchFolderPicker.launch(null) })
                                    InfoNote("Audio processing is local. Supported input formats depend on Android codec support.")
                                }
                                ToolTab.VIDEO -> {
                                    ToolHeading("VIDEO CONVERTER", "VIDEO  →  MP4", "Convert video into a widely compatible format.")
                                    Text("Convert video to MP4", color = White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                    FilePickerButton("Choose video", "▶") { videoPicker.launch(arrayOf("video/*")) }
                                    SelectedFile(filename, input != null)
                                    OutputTag("MP4  ·  H.264 VIDEO + AAC AUDIO")
                                    BatchControls(batchInputs.size, batchStatus, batchProgress, batchTotal, busy,
                                        onSelect = { batchPicker.launch(arrayOf("video/*")) },
                                        onRun = { batchFolderPicker.launch(null) })
                                    InfoNote("Re-encodes locally using Android media codecs. Supported input formats depend on your device.")
                                }
                                ToolTab.ZIP -> {
                                    ToolHeading("ZIP ARCHIVE TOOLS", "CREATE  ·  EXTRACT", "Create and unpack ZIP archives entirely on your device.")
                                    Text("Create a ZIP archive", color = White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                    Text(if (zipInputs.isEmpty()) "Select multiple files to bundle together." else "${zipInputs.size} files selected.", color = Muted, fontSize = 13.sp)
                                    OutlinedButton(onClick = { zipFilesPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Select files for ZIP") }
                                    Button(onClick = { if (zipInputs.isNotEmpty()) zipOutputPicker.launch("FileForge_Archive.zip") }, modifier = Modifier.fillMaxWidth(), enabled = zipInputs.isNotEmpty() && !busy) { Text("Create ZIP archive") }
                                    HorizontalDivider(color = Border)
                                    Text("Extract a ZIP archive", color = White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                    OutlinedButton(onClick = { zipArchivePicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Choose ZIP archive") }
                                    SelectedFile(filename, input != null)
                                    Button(onClick = { if (input != null) zipTreePicker.launch(null) }, modifier = Modifier.fillMaxWidth(), enabled = input != null && !busy) { Text("Choose folder & extract") }
                                    InfoNote("ZIP operations are local. Unsafe paths are blocked and extraction is limited to 1 GB of expanded data.")
                                }
                                ToolTab.PDF -> {
                                    ToolHeading("PDF TOOLKIT", "CREATE  ·  MERGE  ·  SPLIT", "Manage PDF files locally without uploading them.")
                                    Text("Images to PDF", color = White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                    Text(if (pdfInputs.isEmpty()) "Select multiple images to create a PDF." else "${pdfInputs.size} items selected.", color = Muted, fontSize = 13.sp)
                                    OutlinedButton(onClick = { pdfImagesPicker.launch(arrayOf("image/*")) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Select images") }
                                    Button(onClick = { if (pdfInputs.isNotEmpty()) pdfOutputPicker.launch("FileForge_Images.pdf") }, modifier = Modifier.fillMaxWidth(), enabled = pdfInputs.isNotEmpty() && !busy) { Text("Create PDF from images") }
                                    HorizontalDivider(color = Border)
                                    Text("Merge PDF files", color = White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                    OutlinedButton(onClick = { pdfMergePicker.launch(arrayOf("application/pdf")) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Select PDFs to merge") }
                                    Button(onClick = { if (pdfInputs.size >= 2) pdfMergeOutputPicker.launch("FileForge_Merged.pdf") }, modifier = Modifier.fillMaxWidth(), enabled = pdfInputs.size >= 2 && !busy) { Text("Merge selected PDFs") }
                                    HorizontalDivider(color = Border)
                                    Text("Split PDF into pages", color = White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                    OutlinedButton(onClick = { pdfSinglePicker.launch(arrayOf("application/pdf")) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Choose PDF to split / rotate") }
                                    SelectedFile(filename, input != null)
                                    Button(onClick = { if (input != null) pdfFolderPicker.launch(null) }, modifier = Modifier.fillMaxWidth(), enabled = input != null && !busy) { Text("Split into separate page PDFs") }
                                    Button(onClick = { if (input != null) pdfTransformOutputPicker.launch("FileForge_Rotated.pdf") }, modifier = Modifier.fillMaxWidth(), enabled = input != null && !busy) { Text("Rotate all pages 90°") }
                                    Button(onClick = { if (input != null) pdfOptimizeOutputPicker.launch("FileForge_Optimized.pdf") }, modifier = Modifier.fillMaxWidth(), enabled = input != null && !busy) { Text("Re-save / optimize PDF") }

                                }
                                ToolTab.PDF_TOOLKIT -> {
                                    ToolHeading("PDF TOOLKIT 2.0", "EDIT · REORDER · WATERMARK", "Advanced PDF page editing. The original file stays untouched.")
                                    Text("Choose a PDF to edit", color = White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                    OutlinedButton(onClick = { pdfSinglePicker.launch(arrayOf("application/pdf")) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Choose PDF") }
                                    SelectedFile(filename, input != null)
                                    HorizontalDivider(color = Border)
                                    Text("PDF TOOLKIT 2.0", color = PurpleLight, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    Text("Selected page numbers (comma-separated)", color = Muted, fontSize = 12.sp)
                                    OutlinedTextField(value = pdfPageNumbers, onValueChange = { pdfPageNumbers = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Example: 1,3,5") }, enabled = !busy)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                        listOf(90, 180, 270).forEach { degrees ->
                                            FilterChip(selected = pdfRotation == degrees, onClick = { pdfRotation = degrees }, label = { Text("${degrees}°") }, enabled = !busy)
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                        Button(onClick = { pendingPdfAction = "delete"; pdfAdvancedOutputPicker.launch("FileForge_Pages_Deleted.pdf") }, modifier = Modifier.weight(1f), enabled = input != null && !busy) { Text("Delete pages") }
                                        Button(onClick = { pendingPdfAction = "rotate"; pdfAdvancedOutputPicker.launch("FileForge_Pages_Rotated.pdf") }, modifier = Modifier.weight(1f), enabled = input != null && !busy) { Text("Rotate selected") }
                                    }
                                    OutlinedTextField(value = pdfPageOrder, onValueChange = { pdfPageOrder = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("New page order, e.g. 3,1,2") }, enabled = !busy)
                                    Button(onClick = { pendingPdfAction = "reorder"; pdfAdvancedOutputPicker.launch("FileForge_Reordered.pdf") }, modifier = Modifier.fillMaxWidth(), enabled = input != null && !busy) { Text("Reorder pages") }
                                    OutlinedTextField(value = pdfWatermark, onValueChange = { pdfWatermark = it.take(60) }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Watermark text (up to 60 characters)") }, enabled = !busy)
                                    Button(onClick = { pendingPdfAction = "watermark"; pdfAdvancedOutputPicker.launch("FileForge_Watermarked.pdf") }, modifier = Modifier.fillMaxWidth(), enabled = input != null && pdfWatermark.isNotBlank() && !busy) { Text("Add watermark to all pages") }
                                    InfoNote("All operations create a separate output and leave the original untouched. Re-saving may reduce structural overhead, but smaller files are not guaranteed. Page editing supports PDFs up to 300 pages. Watermarks currently support basic English characters.")
                                }
                            }

                            if (tab != ToolTab.ZIP && tab != ToolTab.PDF && tab != ToolTab.PDF_TOOLKIT) {
                            HorizontalDivider(color = Border)
                            Button(
                                onClick = { save() },
                                enabled = input != null && !busy,
                                modifier = Modifier.fillMaxWidth().height(56.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Purple,
                                    contentColor = Color(0xFF160D32),
                                    disabledContainerColor = Color(0xFF343447),
                                    disabledContentColor = Color(0xFF88899A)
                                )
                            ) {
                                if (busy) {
                                    CircularProgressIndicator(Modifier.size(19.dp), color = Color.White, strokeWidth = 2.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text("Converting…", fontWeight = FontWeight.Bold)
                                } else {
                                    Text("Convert & save  →", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                                }
                            }

                            }
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                Box(
                                    Modifier
                                        .padding(top = 3.dp)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (lastSuccess) Green else if (busy) Purple else Muted)
                                )
                                Text(
                                    status,
                                    color = if (lastSuccess) Green else if (status.startsWith("Conversion failed")) Color(0xFFFF929B) else Muted,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp
                                )
                            }
                        }
                    }

                    // Voluntary community support section; opens the public Razorpay.me page in the browser.
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = Panel),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Border)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "SUPPORT US",
                                color = PurpleLight,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.4.sp
                            )
                            Text(
                                "Enjoying FileForge Community?",
                                color = White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "FileForge is free to use. Your voluntary support will help us maintain the app and build more useful offline tools.",
                                color = Muted,
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            )
                            Button(
                                onClick = {
                                    val supportUri = Uri.parse("https://razorpay.me/@vanshsalwan")
                                    val intent = Intent(Intent.ACTION_VIEW, supportUri)
                                    runCatching { context.startActivity(intent) }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Purple)
                            ) {
                                Text("Support us", color = White, fontWeight = FontWeight.Bold)
                            }
                            Text(
                                "Secure payment is handled by Razorpay. Supporting is completely optional.",
                                color = Green,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    // Footer trust strip
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("✦", color = Purple, fontSize = 13.sp)
                        Text("  YOUR FILES STAY YOURS  •  FILEFORGE", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        Text("  ✦", color = Purple, fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (showLimitDialog) {
                    AlertDialog(
                        onDismissRequest = { showLimitDialog = false },
                        title = { Text("Daily free limit reached") },
                        text = { Text("You've used all 5 free conversions in this 24-hour period. Upgrade to Lifetime Pro for unlimited conversions, or come back after your limit resets.") },
                        confirmButton = {
                            TextButton(onClick = { showLimitDialog = false; showProDialog = true }) {
                                Text("View Lifetime Pro")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showLimitDialog = false }) { Text("Maybe later") }
                        },
                        containerColor = Panel,
                        titleContentColor = White,
                        textContentColor = Muted
                    )
                }
                if (showProDialog) {
                    AlertDialog(
                        onDismissRequest = { showProDialog = false },
                        title = { Text("FileForge Lifetime Pro") },
                        text = { Text("₹149 one-time purchase for unlimited conversions, all MP3 bitrates and full conversion history. Google Play Billing still needs to be connected and configured before purchases can be accepted.") },
                        confirmButton = {
                            TextButton(onClick = { showProDialog = false }) { Text("Got it") }
                        },
                        containerColor = Panel,
                        titleContentColor = White,
                        textContentColor = Muted
                    )
                }
            }
        }
    }

    @Composable
    private fun RootBlockedScreen(onClose: () -> Unit) {
        MaterialTheme(colorScheme = darkColorScheme(
            primary = Purple,
            background = Bg,
            surface = Panel,
            onSurface = White
        )) {
            Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(28.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("⚠", color = Color(0xFFFFB86B), fontSize = 52.sp)
                    Spacer(Modifier.height(18.dp))
                    Text(
                        "Rooted device detected",
                        color = White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "For security reasons, FileForge cannot run on rooted devices. Please disable root access or restore your device to its original, unrooted state, then open FileForge again.",
                        color = Muted,
                        fontSize = 15.sp,
                        lineHeight = 23.sp
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(
                        onClick = onClose,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(15.dp)
                    ) {
                        Text("Close FileForge", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    @Composable
    private fun FeaturePill(text: String) {
        Surface(color = Color(0xFF30294A), shape = RoundedCornerShape(50)) {
            Text(text, modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp), color = PurpleLight, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        }
    }

    @Composable
    private fun ToolHeading(kicker: String, format: String, description: String) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(kicker, color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
            Text(format, color = Green, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
            Text(description, color = White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }

    @Composable
    private fun FilePickerButton(label: String, symbol: String, onClick: () -> Unit) {
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().height(53.dp),
            shape = RoundedCornerShape(15.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Purple.copy(alpha = 0.7f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = PurpleLight)
        ) {
            Text(symbol, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Text(label, fontWeight = FontWeight.Bold)
        }
    }

    @Composable
    private fun SelectedFile(name: String, selected: Boolean) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(13.dp))
                .background(PanelRaised)
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (selected) "✓" else "＋", color = if (selected) Green else Muted, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(if (selected) "SELECTED FILE" else "NO FILE SELECTED", color = Muted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text(name, color = if (selected) White else Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (selected) {
                Surface(color = Color(0xFF12352F), shape = CircleShape) {
                    Text("READY", color = Green, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp), fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    @Composable
    private fun SectionLabel(text: String) {
        Text(text, color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
    }

    @Composable
    private fun OutputTag(text: String) {
        Surface(color = Color(0xFF12352F), shape = RoundedCornerShape(10.dp)) {
            Text(text, modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp), color = Green, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
        }
    }

    @Composable
    private fun InfoNote(text: String) {
        Text(text, color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
    }
}


@Composable
private fun BatchControls(
    selectedCount: Int,
    batchStatus: String,
    progress: Int,
    total: Int,
    busy: Boolean,
    onSelect: () -> Unit,
    onRun: () -> Unit
) {
    HorizontalDivider(color = Border)
    Text("BATCH CONVERSION", color = White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    Text("Select multiple files. Limits: images 50 / 25 MB each / 250 MB total; audio 15 / 100 MB each / 500 MB total; video 5 / 500 MB each / 1 GB total.", color = Muted, fontSize = 12.sp)
    OutlinedButton(onClick = onSelect, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
        Text(if (selectedCount > 0) "Choose files again ($selectedCount selected)" else "Select multiple files")
    }
    if (batchStatus.isNotBlank()) Text(batchStatus, color = Muted, fontSize = 12.sp)
    if (total > 0) {
        LinearProgressIndicator(progress = { (progress.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        Text("$progress / $total files processed", color = Muted, fontSize = 12.sp)
    }
    Button(onClick = onRun, modifier = Modifier.fillMaxWidth(), enabled = selectedCount > 0 && !busy) {
        Text(if (busy) "Processing batch…" else "Choose output folder & convert all")
    }
}
