package com.example.pagecounter

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.pagecounter.ui.theme.CursorAccent
import com.example.pagecounter.ui.theme.CursorAccentDim
import com.example.pagecounter.ui.theme.CursorBg
import com.example.pagecounter.ui.theme.CursorBorder
import com.example.pagecounter.ui.theme.CursorError
import com.example.pagecounter.ui.theme.CursorSuccess
import com.example.pagecounter.ui.theme.CursorSurface
import com.example.pagecounter.ui.theme.CursorText
import com.example.pagecounter.ui.theme.CursorTextDim
import com.example.pagecounter.ui.theme.PageCounterTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.opencv.android.OpenCVLoader
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import androidx.exifinterface.media.ExifInterface

private const val TAG = "PageCounter"
private const val VIEWFINDER_RATIO = 2.5f
private const val MAX_PROCESSING_DIM = 1920
private const val DEBUG_PREFS = "pagecounter_debug"
private const val DEBUG_TRACE_KEY = "trace"
private const val DEBUG_FATAL_KEY = "fatal"

/** 错误码，便于用户反馈与日志排查 */
object CaptureError {
    const val NONE = ""
    const val CAPTURE = "E01"      // 拍摄失败
    const val OPENCV = "E02"       // OpenCV 未加载
    const val DECODE = "E03"       // 图像解码失败
    const val PROCESS = "E04"      // 识别处理异常
    const val OOM = "E05"          // 内存不足
    const val UNKNOWN = "E99"      // 未知错误

    fun message(code: String): String = when (code) {
        CAPTURE -> "E01: 拍摄失败"
        OPENCV -> "E02: OpenCV 未加载"
        DECODE -> "E03: 图像解码失败"
        PROCESS -> "E04: 识别处理异常"
        OOM -> "E05: 内存不足"
        UNKNOWN -> "E99: 未知错误"
        else -> code
    }
}

private fun debugPrefs(context: Context) =
    context.getSharedPreferences(DEBUG_PREFS, Context.MODE_PRIVATE)

private fun appendDebugTrace(context: Context, line: String) {
    val prefs = debugPrefs(context)
    val current = prefs.getString(DEBUG_TRACE_KEY, "").orEmpty()
    val next = (current + line + "\n").takeLast(4000)
    prefs.edit().putString(DEBUG_TRACE_KEY, next).apply()
    Log.d(TAG, "DBG_UI $line")
}

private fun setFatalDebugTrace(context: Context, line: String) {
    debugPrefs(context).edit().putString(DEBUG_FATAL_KEY, line).apply()
    Log.e(TAG, "DBG_FATAL_UI $line")
}

private fun clearDebugTrace(context: Context) {
    debugPrefs(context).edit().remove(DEBUG_TRACE_KEY).remove(DEBUG_FATAL_KEY).apply()
}

private fun readDebugTrace(context: Context): String {
    val prefs = debugPrefs(context)
    val fatal = prefs.getString(DEBUG_FATAL_KEY, "").orEmpty()
    val trace = prefs.getString(DEBUG_TRACE_KEY, "").orEmpty()
    return listOf(fatal, trace).filter { it.isNotBlank() }.joinToString("\n")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // #region agent log
            setFatalDebugTrace(
                this,
                "fatal thread=${thread.name} type=${throwable::class.java.simpleName} message=${throwable.message}"
            )
            Log.e(
                TAG,
                "DBG_FATAL thread=${thread.name} throwable=${throwable::class.java.name} message=${throwable.message}",
                throwable
            )
            // #endregion
            previousHandler?.uncaughtException(thread, throwable)
        }

        if (!OpenCVLoader.initDebug()) {
            Log.e(TAG, "OpenCV initialization failed")
        }

        setContent {
            PageCounterTheme { PageCounterApp() }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// Root – permission gate
// ═══════════════════════════════════════════════════════════════════════════

@Composable
fun PageCounterApp() {
    val ctx = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted = it }

    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }

    if (granted) MainScreen() else PermissionDenied { launcher.launch(Manifest.permission.CAMERA) }
}

// ═══════════════════════════════════════════════════════════════════════════
// Main screen
// ═══════════════════════════════════════════════════════════════════════════

@Composable
fun MainScreen() {
    val context = LocalContext.current
    var pageCount by remember { mutableIntStateOf(0) }
    var isProcessing by remember { mutableStateOf(false) }
    var lastError by remember { mutableStateOf<String?>(null) }
    var debugTrace by remember { mutableStateOf(readDebugTrace(context)) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scope = rememberCoroutineScope()

    var mode by remember { mutableStateOf(RecognitionMode.FANNED) }
    var sensitivity by remember { mutableFloatStateOf(0.5f) }
    var cannyLow by remember { mutableFloatStateOf(50f) }
    var cannyHigh by remember { mutableFloatStateOf(150f) }

    DisposableEffect(Unit) { onDispose { executor.shutdown() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CursorBg)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(12.dp))

        // ── title ────────────────────────────────────────────────────────
        Text(
            "PageCounter",
            color = CursorText,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold
        )

        Spacer(Modifier.height(16.dp))

        // ── camera viewfinder ────────────────────────────────────────────
        ViewfinderBox(onImageCaptureReady = { imageCapture = it })

        Text(
            mode.hint,
            color = CursorTextDim,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp)
        )

        Spacer(Modifier.height(16.dp))

        // ── result ───────────────────────────────────────────────────────
        AnimatedVisibility(visible = pageCount > 0, enter = fadeIn(), exit = fadeOut()) {
            ResultCard(pageCount)
        }

        if (pageCount > 0) Spacer(Modifier.height(12.dp))

        // ── settings card ────────────────────────────────────────────────
        SettingsCard(
            mode = mode, onModeChange = { mode = it },
            sensitivity = sensitivity, onSensitivityChange = { sensitivity = it },
            cannyLow = cannyLow, onCannyLowChange = { cannyLow = it },
            cannyHigh = cannyHigh, onCannyHighChange = { cannyHigh = it }
        )

        Spacer(Modifier.height(24.dp))

        // ── capture button ───────────────────────────────────────────────
        Button(
            onClick = {
                val cap = imageCapture ?: return@Button
                isProcessing = true
                lastError = null
                clearDebugTrace(context)
                debugTrace = ""
                val params = ProcessingParams(mode, sensitivity, cannyLow, cannyHigh)
                // #region agent log
                appendDebugTrace(
                    context,
                    "capture_requested mode=${mode.name} sensitivity=$sensitivity cannyLow=$cannyLow cannyHigh=$cannyHigh"
                )
                Log.d(
                    TAG,
                    "DBG stage=capture_requested mode=${mode.name} sensitivity=$sensitivity cannyLow=$cannyLow cannyHigh=$cannyHigh"
                )
                // #endregion
                captureAndCount(context, cap, executor, params, scope) { count, errorCode ->
                    pageCount = count
                    lastError = errorCode?.let { CaptureError.message(it) }
                    debugTrace = readDebugTrace(context)
                    isProcessing = false
                }
            },
            enabled = !isProcessing && imageCapture != null,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = CursorAccent,
                contentColor = Color.White,
                disabledContainerColor = CursorAccentDim.copy(alpha = 0.4f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            if (isProcessing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
            } else {
                Text("拍摄并识别", fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }

        if (lastError != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = lastError!!,
                color = CursorError,
                fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (debugTrace.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = debugTrace,
                color = CursorTextDim,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// Camera viewfinder – small ROI strip, privacy-focused
// ═══════════════════════════════════════════════════════════════════════════

@Composable
fun ViewfinderBox(onImageCaptureReady: (ImageCapture) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(VIEWFINDER_RATIO)
            .clip(RoundedCornerShape(14.dp))
            .border(1.5.dp, CursorAccent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
    ) {
        CameraPreview(
            modifier = Modifier.fillMaxSize(),
            onImageCaptureReady = onImageCaptureReady
        )
        // bottom guide overlay
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("将纸张边缘对准此区域", color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// Result card
// ═══════════════════════════════════════════════════════════════════════════

@Composable
fun ResultCard(count: Int) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CursorSurface)
            .border(1.dp, CursorBorder, RoundedCornerShape(12.dp))
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                "$count",
                color = CursorSuccess,
                fontSize = 40.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 40.sp
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "页",
                color = CursorTextDim,
                fontSize = 16.sp,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// Settings panel
// ═══════════════════════════════════════════════════════════════════════════

@Composable
fun SettingsCard(
    mode: RecognitionMode, onModeChange: (RecognitionMode) -> Unit,
    sensitivity: Float, onSensitivityChange: (Float) -> Unit,
    cannyLow: Float, onCannyLowChange: (Float) -> Unit,
    cannyHigh: Float, onCannyHighChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CursorSurface)
            .border(1.dp, CursorBorder, RoundedCornerShape(12.dp))
            .padding(16.dp)
    ) {
        SectionLabel("识别模式")
        Spacer(Modifier.height(8.dp))
        ModeSelector(selected = mode, onSelect = onModeChange)

        Spacer(Modifier.height(18.dp))
        ParamSlider("灵敏度", sensitivity, onSensitivityChange, 0f..1f) {
            "%.0f%%".format(it * 100)
        }

        Spacer(Modifier.height(14.dp))
        SectionLabel("高级参数")
        Spacer(Modifier.height(6.dp))
        ParamSlider("边缘阈值 (低)", cannyLow, onCannyLowChange, 10f..200f) {
            "%.0f".format(it)
        }
        Spacer(Modifier.height(2.dp))
        ParamSlider("边缘阈值 (高)", cannyHigh, onCannyHighChange, 50f..300f) {
            "%.0f".format(it)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = CursorTextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
}

// ── Mode segmented toggle ────────────────────────────────────────────────

@Composable
fun ModeSelector(selected: RecognitionMode, onSelect: (RecognitionMode) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(CursorBg)
            .border(1.dp, CursorBorder, RoundedCornerShape(8.dp))
    ) {
        RecognitionMode.entries.forEach { m ->
            val active = m == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) CursorAccent else Color.Transparent)
                    .clickable { onSelect(m) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    m.label,
                    color = if (active) Color.White else CursorTextDim,
                    fontSize = 14.sp,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal
                )
            }
        }
    }
}

// ── Reusable parameter slider ────────────────────────────────────────────

@Composable
fun ParamSlider(
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    display: (Float) -> String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, color = CursorTextDim, fontSize = 13.sp)
            Text(display(value), color = CursorText, fontSize = 13.sp)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = CursorAccent,
                activeTrackColor = CursorAccent,
                inactiveTrackColor = CursorBorder
            )
        )
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// Permission denied fallback
// ═══════════════════════════════════════════════════════════════════════════

@Composable
fun PermissionDenied(onRequest: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CursorBg),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("需要相机权限才能使用", color = CursorText, fontSize = 16.sp)
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onRequest,
                colors = ButtonDefaults.buttonColors(containerColor = CursorAccent)
            ) { Text("授予权限") }
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// Capture → process → result（文件式拍照保证 JPEG，避免 YUV 导致闪退）
// ═══════════════════════════════════════════════════════════════════════════

private fun captureAndCount(
    context: android.content.Context,
    imageCapture: ImageCapture,
    executor: ExecutorService,
    params: ProcessingParams,
    scope: kotlinx.coroutines.CoroutineScope,
    onResult: (Int, String?) -> Unit
) {
    val photoFile = File(context.cacheDir, "pagecounter_capture_${System.currentTimeMillis()}.jpg")
    val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()
    // #region agent log
    appendDebugTrace(context, "take_picture_started file=${photoFile.name}")
    Log.d(TAG, "DBG stage=take_picture_started file=${photoFile.name}")
    // #endregion

    imageCapture.takePicture(
        outputOptions,
        executor,
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                var errorCode: String? = null
                val count = try {
                    // #region agent log
                    appendDebugTrace(
                        context,
                        "image_saved exists=${photoFile.exists()} size=${photoFile.length()}"
                    )
                    Log.d(
                        TAG,
                        "DBG stage=image_saved exists=${photoFile.exists()} size=${photoFile.length()}"
                    )
                    // #endregion
                    if (!OpenCVLoader.initDebug()) {
                        errorCode = CaptureError.OPENCV
                        appendDebugTrace(context, "opencv_init_failed")
                        Log.e(TAG, "OpenCV not loaded")
                        // #region agent log
                        Log.e(TAG, "DBG stage=opencv_init_failed")
                        // #endregion
                        0
                    } else {
                        val bitmap = decodeCapturedFile(photoFile)
                        if (bitmap == null) {
                            errorCode = CaptureError.DECODE
                            appendDebugTrace(context, "decode_returned_null size=${photoFile.length()}")
                            // #region agent log
                            Log.e(TAG, "DBG stage=decode_returned_null size=${photoFile.length()}")
                            // #endregion
                            0
                        } else {
                            val cropped = cropToViewfinder(bitmap, VIEWFINDER_RATIO)
                            try {
                                // #region agent log
                                appendDebugTrace(
                                    context,
                                    "bitmap_ready bitmap=${bitmap.width}x${bitmap.height} cropped=${cropped.width}x${cropped.height} mode=${params.mode.name}"
                                )
                                Log.d(
                                    TAG,
                                    "DBG stage=bitmap_ready bitmap=${bitmap.width}x${bitmap.height} cropped=${cropped.width}x${cropped.height} mode=${params.mode.name}"
                                )
                                // #endregion
                                val result = PageCounterProcessor.countPages(cropped, params)
                                // #region agent log
                                appendDebugTrace(context, "processing_completed count=$result")
                                Log.d(TAG, "DBG stage=processing_completed count=$result")
                                // #endregion
                                result
                            } finally {
                                if (cropped !== bitmap && !cropped.isRecycled) cropped.recycle()
                                if (!bitmap.isRecycled) bitmap.recycle()
                            }
                        }
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "Processing failed", t)
                    errorCode = when (t) {
                        is OutOfMemoryError -> CaptureError.OOM
                        is UnsatisfiedLinkError -> CaptureError.OPENCV
                        else -> CaptureError.PROCESS
                    }
                    // #region agent log
                    appendDebugTrace(
                        context,
                        "processing_throwable type=${t::class.java.simpleName} message=${t.message}"
                    )
                    Log.e(
                        TAG,
                        "DBG stage=processing_throwable throwable=${t::class.java.name} message=${t.message}",
                        t
                    )
                    // #endregion
                    0
                } finally {
                    try { if (photoFile.exists()) photoFile.delete() } catch (_: Throwable) {}
                }
                scope.launch(Dispatchers.Main) { onResult(count, errorCode) }
            }

            override fun onError(exc: ImageCaptureException) {
                Log.e(TAG, "Capture failed: ${exc.message}", exc)
                try { if (photoFile.exists()) photoFile.delete() } catch (_: Throwable) {}
                // #region agent log
                appendDebugTrace(
                    context,
                    "capture_error code=${exc.imageCaptureError} message=${exc.message}"
                )
                Log.e(
                    TAG,
                    "DBG stage=capture_error code=${exc.imageCaptureError} message=${exc.message}",
                    exc
                )
                // #endregion
                scope.launch(Dispatchers.Main) { onResult(0, CaptureError.CAPTURE) }
            }
        }
    )
}

/** 从保存的 JPEG 文件解码并应用 EXIF 旋转，带降采样防止 OOM */
private fun decodeCapturedFile(file: File): Bitmap? {
    return try {
        val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, probe)
        if (probe.outWidth <= 0 || probe.outHeight <= 0) return null

        var sample = 1
        while (probe.outWidth / sample > MAX_PROCESSING_DIM
            || probe.outHeight / sample > MAX_PROCESSING_DIM
        ) sample *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null

        val exif = ExifInterface(file.absolutePath)
        val orientation = exif.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
        val deg = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
        if (deg == 0) return bmp
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (rotated != bmp) bmp.recycle()
        rotated
    } catch (t: Throwable) {
        Log.e(TAG, "decodeCapturedFile failed", t)
        null
    }
}

/**
 * Center-crop the bitmap to match the viewfinder's aspect ratio so that
 * we process only the region the user actually sees.
 */
private fun cropToViewfinder(src: Bitmap, ratio: Float): Bitmap {
    val srcRatio = src.width.toFloat() / src.height
    return try {
        if (srcRatio > ratio) {
            val w = (src.height * ratio).toInt().coerceIn(1, src.width)
            val x = ((src.width - w) / 2).coerceAtLeast(0)
            Bitmap.createBitmap(src, x, 0, w, src.height)
        } else {
            val h = (src.width / ratio).toInt().coerceIn(1, src.height)
            val y = ((src.height - h) / 2).coerceAtLeast(0)
            Bitmap.createBitmap(src, 0, y, src.width, h)
        }
    } catch (e: Exception) {
        src
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// Camera preview (AndroidView wrapper)
// ═══════════════════════════════════════════════════════════════════════════

@Suppress("DEPRECATION")
@Composable
fun CameraPreview(
    modifier: Modifier = Modifier,
    onImageCaptureReady: (ImageCapture) -> Unit
) {
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current

    AndroidView(
        factory = { c ->
            val pv = PreviewView(c).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val future = ProcessCameraProvider.getInstance(c)
            future.addListener({
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(pv.surfaceProvider)
                }
                @Suppress("DEPRECATION")
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setTargetResolution(android.util.Size(1920, 1080))
                    .build()
                onImageCaptureReady(capture)

                try {
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Camera binding failed", e)
                }
            }, ContextCompat.getMainExecutor(c))
            pv
        },
        modifier = modifier
    )
}
