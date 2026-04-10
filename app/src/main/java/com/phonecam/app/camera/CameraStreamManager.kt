package com.phonecam.app.camera

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CameraStreamManager(private val context: Context) {

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private val analyzerExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    // Reusable buffers to avoid GC pressure on every frame
    private var cachedNv21: ByteArray? = null
    private var cachedNv21Size = 0
    private val jpegOutputStream = ByteArrayOutputStream(256 * 1024)

    @Volatile
    var onFrameAvailable: ((ByteArray) -> Unit)? = null
    @Volatile
    var scanForQr = false
    var onQrDetected: ((String) -> Unit)? = null

    var useFrontCamera = false
    var jpegQuality = 80
    var targetResolution = Size(1280, 720)

    val maxZoomRatio: Float
        get() = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8f

    val hasTorch: Boolean
        get() = camera?.cameraInfo?.hasFlashUnit() == true

    private val cameraSelector: CameraSelector
        get() = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
                else CameraSelector.DEFAULT_BACK_CAMERA

    fun startCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider

            val preview = Preview.Builder()
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(targetResolution)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
                .also { analyzer ->
                    var qrFrameCount = 0
                    analyzer.setAnalyzer(analyzerExecutor) { imageProxy ->
                        val jpeg = yuvToJpeg(imageProxy)
                        if (jpeg != null) {
                            onFrameAvailable?.invoke(jpeg)
                        }
                        // Scan for QR every 3rd frame for responsive detection
                        if (scanForQr && cachedNv21 != null) {
                            if (++qrFrameCount % 3 == 0) {
                                tryDecodeQr(imageProxy.width, imageProxy.height)
                            }
                        }
                        imageProxy.close()
                    }
                }

            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, analysis)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun switchCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        useFrontCamera = !useFrontCamera
        startCamera(lifecycleOwner, previewView)
    }

    fun toggleFlash(enabled: Boolean) {
        camera?.cameraControl?.enableTorch(enabled)
    }

    fun setZoom(ratio: Float) {
        camera?.cameraControl?.setZoomRatio(ratio.coerceIn(1f, maxZoomRatio))
    }

    fun setResolution(width: Int, height: Int, lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        targetResolution = Size(width, height)
        jpegQuality = when {
            width <= 640 -> 85
            width <= 1280 -> 80
            else -> 70
        }
        startCamera(lifecycleOwner, previewView)
    }

    fun stop() {
        cameraProvider?.unbindAll()
        camera = null
        analyzerExecutor.shutdown()
    }

    private fun yuvToJpeg(image: ImageProxy): ByteArray? {
        val width = image.width
        val height = image.height
        val planes = image.planes

        val yRowStride = planes[0].rowStride
        val uvRowStride = planes[1].rowStride
        val uvPixelStride = planes[1].pixelStride

        // Reuse NV21 buffer if same resolution
        val neededSize = width * height * 3 / 2
        val nv21 = if (cachedNv21Size == neededSize && cachedNv21 != null) {
            cachedNv21!!
        } else {
            ByteArray(neededSize).also {
                cachedNv21 = it
                cachedNv21Size = neededSize
            }
        }

        // Y plane
        val yBuffer = planes[0].buffer
        if (yRowStride == width) {
            yBuffer.get(nv21, 0, width * height)
        } else {
            for (row in 0 until height) {
                yBuffer.position(row * yRowStride)
                yBuffer.get(nv21, row * width, width)
            }
        }

        // VU interleaved (NV21)
        val vBuffer = planes[2].buffer
        val uBuffer = planes[1].buffer
        var uvPos = width * height

        if (uvPixelStride == 2) {
            // Fast path: planes[2] buffer is VU-interleaved (NV21 order)
            // Clamp reads to buffer capacity to avoid underflow on last row
            val vCapacity = vBuffer.capacity()
            for (row in 0 until height / 2) {
                val srcPos = row * uvRowStride
                val available = vCapacity - srcPos
                val bytesToRead = minOf(width, available)
                if (bytesToRead <= 0) break
                vBuffer.position(srcPos)
                vBuffer.get(nv21, uvPos, bytesToRead)
                uvPos += width
            }
        } else {
            // Fallback: pixel-by-pixel copy for rare devices where uvPixelStride == 1
            for (row in 0 until height / 2) {
                for (col in 0 until width / 2) {
                    val offset = row * uvRowStride + col * uvPixelStride
                    nv21[uvPos++] = vBuffer.get(offset)
                    nv21[uvPos++] = uBuffer.get(offset)
                }
            }
        }

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        jpegOutputStream.reset()
        yuvImage.compressToJpeg(Rect(0, 0, width, height), jpegQuality, jpegOutputStream)
        return jpegOutputStream.toByteArray()
    }

    private val qrReader = MultiFormatReader().apply {
        setHints(mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true
        ))
    }

    private fun tryDecodeQr(width: Int, height: Int) {
        try {
            // Scan center 60% of frame where QR is most likely aimed
            val cropW = (width * 0.6).toInt()
            val cropH = (height * 0.6).toInt()
            val left = (width - cropW) / 2
            val top = (height - cropH) / 2
            val source = PlanarYUVLuminanceSource(
                cachedNv21, width, height, left, top, cropW, cropH, false
            )
            val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
            val result = qrReader.decode(binaryBitmap)
            if (result.text.startsWith("lenscast-qr://") || result.text.startsWith("lenscast-pc://")) {
                onQrDetected?.invoke(result.text)
                // Don't stop scanning — let the UI layer decide when to stop
            }
        } catch (_: Exception) {
            // No QR found in this frame — normal
        }
    }
}
