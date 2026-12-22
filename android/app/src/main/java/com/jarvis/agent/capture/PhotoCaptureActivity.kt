package com.jarvis.agent.capture

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.jarvis.agent.data.MarcusLogStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Marcus ki apni chhoti capture screen — system Camera app nahi khulta.
 * Chhoti preview + chip dikhta hai, ek photo le kar gallery me save hoti hai
 * aur activity turant band ho jaati hai. Camera privacy indicator system khud
 * dikhata hai jab tak camera stream chalta hai.
 */
class PhotoCaptureActivity : ComponentActivity() {

    companion object {
        const val EXTRA_CAMERA = "camera"
        private const val SHOT_DELAY_MS = 700L
        private const val CAPTURE_TIMEOUT_MS = 10_000L
    }

    private val mainExecutor by lazy { ContextCompat.getMainExecutor(this) }
    private val handler = Handler(Looper.getMainLooper())
    private var finished = false

    private val timeout = Runnable {
        finishWith(
            PhotoCapture.Result(false, "Camera did not respond in time; no photo is confirmed.")
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val facing = if (intent.getStringExtra(EXTRA_CAMERA) == "back") {
            CameraSelector.LENS_FACING_BACK
        } else {
            CameraSelector.LENS_FACING_FRONT
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            finishWith(
                PhotoCapture.Result(false, "Camera permission is not granted. No photo was taken.")
            )
            return
        }

        val previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            layoutParams = FrameLayout.LayoutParams(dp(180), dp(180), Gravity.CENTER).apply {
                topMargin = dp(120)
            }
        }
        val chip = TextView(this).apply {
            text = "  Marcus is taking the photo…"
            setTextColor(Color.WHITE)
            setBackgroundColor(0xDD101014.toInt())
            setPadding(dp(16), dp(10), dp(16), dp(10))
            textSize = 14f
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = dp(48) }
        }
        setContentView(
            FrameLayout(this).apply {
                addView(previewView)
                addView(chip)
            }
        )

        handler.postDelayed(timeout, CAPTURE_TIMEOUT_MS)
        val useGallery = Build.VERSION.SDK_INT >= 29

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (finished || isFinishing) return@addListener
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                val selector = CameraSelector.Builder().requireLensFacing(facing).build()
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, preview, imageCapture)
                // AE ko converge hone ke liye chhota sa waqt
                previewView.postDelayed({ shoot(imageCapture, useGallery) }, SHOT_DELAY_MS)
            } catch (e: Exception) {
                finishWith(
                    PhotoCapture.Result(
                        false,
                        "Camera unavailable (${e.message ?: "unknown error"}); another app may be using it. No photo was taken."
                    )
                )
            }
        }, mainExecutor)
    }

    private fun shoot(imageCapture: ImageCapture, useGallery: Boolean) {
        if (finished || isFinishing) return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val fileName = "marcus_$stamp.jpg"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (useGallery) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Marcus")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val output = if (useGallery) {
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return finishWith(
                    PhotoCapture.Result(false, "The gallery did not accept the photo; nothing was saved.")
                )
            ImageCapture.OutputFileOptions.Builder(contentResolver, uri, values).build()
        } else {
            val dir = File(
                getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: filesDir,
                "Marcus"
            ).apply { mkdirs() }
            ImageCapture.OutputFileOptions.Builder(File(dir, fileName)).build()
        }

        imageCapture.takePicture(output, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                if (useGallery) {
                    val savedUri = result.savedUri
                    if (savedUri != null) {
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        runCatching { contentResolver.update(savedUri, values, null, null) }
                    }
                    MarcusLogStore.append("Photo saved to gallery: Pictures/Marcus/$fileName")
                    finishWith(
                        PhotoCapture.Result(
                            true,
                            "Photo saved to gallery (Pictures/Marcus). Android confirmed the file write; the image content was not reviewed."
                        )
                    )
                } else {
                    MarcusLogStore.append("Photo saved to app storage: $fileName")
                    finishWith(
                        PhotoCapture.Result(
                            true,
                            "Photo saved to the Marcus photos folder (this Android version has no shared-gallery write without extra permission). The image content was not reviewed."
                        )
                    )
                }
            }

            override fun onError(exception: ImageCaptureException) {
                MarcusLogStore.append("Photo capture failed: ${exception.message}")
                finishWith(
                    PhotoCapture.Result(
                        false,
                        "Photo capture failed (${exception.message}); no photo was saved."
                    )
                )
            }
        })
    }

    private fun finishWith(result: PhotoCapture.Result) {
        if (finished) return
        finished = true
        handler.removeCallbacks(timeout)
        PhotoCapture.complete(result)
        Toast.makeText(
            this,
            if (result.ok) "Photo saved to gallery" else result.detail,
            if (result.ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
        ).show()
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
