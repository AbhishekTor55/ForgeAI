package com.androidjarvis.assistant.ui.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.androidjarvis.assistant.service.JarvisController
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

@Composable
fun LiveCameraScreen(controller: JarvisController, onBack: () -> Unit) {
    val palette = LocalJarvisPalette.current
    val context = LocalContext.current
    var sharing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val requestCameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            error = null
            sharing = true
        } else {
            error = "Camera permission was denied. Allow it in Android settings to use live video."
        }
    }

    LaunchedEffect(sharing) {
        if (sharing) controller.startLiveVisionSession()
        else controller.stopLiveVisionSession()
    }
    DisposableEffect(Unit) {
        onDispose { controller.stopLiveVisionSession() }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(palette.background).padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
            TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart)) { Text("back") }
            Text("Live camera", color = palette.primary, style = JarvisTypography.titleLight)
        }
        Text(
            "Ask Forge out loud about what the camera sees. Video is shared only while this screen is open, at up to one frame per second.",
            color = palette.secondary,
            style = JarvisTypography.bodyLight
        )

        if (sharing) {
            CameraPreview(
                onFrame = controller::sendLiveVideoFrame,
                onCameraError = { message -> error = message; sharing = false },
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
            Text("Camera sharing is on", color = palette.primary, style = JarvisTypography.statusMono)
            Button(
                onClick = { sharing = false },
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
            ) { Text("stop camera") }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(palette.divider, RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text("Camera is off", color = palette.secondary, style = JarvisTypography.bodyLight)
            }
            error?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
            Button(
                onClick = { requestCameraPermission.launch(android.Manifest.permission.CAMERA) },
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
            ) { Text("start live camera") }
        }
    }
}

@Composable
private fun CameraPreview(
    onFrame: (ByteArray) -> Unit,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val frameCallback by rememberUpdatedState(onFrame)
    val errorCallback by rememberUpdatedState(onCameraError)
    var previewView by remember { mutableStateOf<PreviewView?>(null) }

    AndroidView(
        factory = { viewContext ->
            PreviewView(viewContext).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                previewView = this
            }
        },
        modifier = modifier.background(LocalJarvisPalette.current.divider, RoundedCornerShape(24.dp))
    )

    DisposableEffect(previewView, lifecycleOwner) {
        val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
        var provider: ProcessCameraProvider? = null
        var disposed = false
        val view = previewView
        if (view != null) {
            val providerFuture = ProcessCameraProvider.getInstance(context.applicationContext)
            providerFuture.addListener({
                if (disposed) return@addListener
                try {
                    provider = providerFuture.get()
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setTargetResolution(android.util.Size(640, 480))
                        .build()
                    var lastSentAt = 0L
                    analysis.setAnalyzer(cameraExecutor) { image ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastSentAt < FRAME_INTERVAL_MS) {
                            image.close()
                            return@setAnalyzer
                        }
                        lastSentAt = now
                        try {
                            frameCallback(imageToJpeg(image))
                        } catch (_: Exception) {
                            // A dropped frame is harmless; the next frame can be analyzed.
                        } finally {
                            image.close()
                        }
                    }
                    provider?.unbindAll()
                    provider?.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (failure: Exception) {
                    errorCallback("Could not start the camera: ${failure.message ?: "camera unavailable"}")
                }
            }, ContextCompat.getMainExecutor(context))
        }
        onDispose {
            disposed = true
            runCatching { provider?.unbindAll() }
            cameraExecutor.shutdownNow()
        }
    }
}

private fun imageToJpeg(image: ImageProxy): ByteArray {
    val width = image.width
    val height = image.height
    val ySize = width * height
    val nv21 = ByteArray(ySize + (width * height / 2))
    val y = image.planes[0]
    val u = image.planes[1]
    val v = image.planes[2]
    val yBuffer = y.buffer.duplicate()
    val uBuffer = u.buffer.duplicate()
    val vBuffer = v.buffer.duplicate()
    var outputIndex = 0
    for (row in 0 until height) {
        val rowStart = row * y.rowStride
        for (column in 0 until width) {
            nv21[outputIndex++] = yBuffer.get(rowStart + column * y.pixelStride)
        }
    }
    for (row in 0 until height / 2) {
        for (column in 0 until width / 2) {
            nv21[outputIndex++] = vBuffer.get(row * v.rowStride + column * v.pixelStride)
            nv21[outputIndex++] = uBuffer.get(row * u.rowStride + column * u.pixelStride)
        }
    }

    val jpegStream = ByteArrayOutputStream()
    YuvImage(nv21, ImageFormat.NV21, width, height, null)
        .compressToJpeg(Rect(0, 0, width, height), 78, jpegStream)
    val raw = jpegStream.toByteArray()
    val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
    val rotation = image.imageInfo.rotationDegrees
    val rotated = if (rotation != 0) {
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
            if (it !== decoded) decoded.recycle()
        }
    } else decoded
    val scale = minOf(1f, 640f / maxOf(rotated.width, rotated.height))
    val scaled = if (scale < 1f) {
        Bitmap.createScaledBitmap(rotated, (rotated.width * scale).toInt(), (rotated.height * scale).toInt(), true)
            .also { if (it !== rotated) rotated.recycle() }
    } else rotated
    return ByteArrayOutputStream().use { output ->
        scaled.compress(Bitmap.CompressFormat.JPEG, 72, output)
        scaled.recycle()
        output.toByteArray()
    }
}

private const val FRAME_INTERVAL_MS = 1_000L
