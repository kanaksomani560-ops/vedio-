package com.screenshare

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Socket
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private val REQUEST_CODE = 100
    private val PORT = 5020
    private var projectionManager: MediaProjectionManager? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var outputStream: OutputStream? = null
    private var streaming = false
    private var targetIp = ""

    private val WIDTH = 720
    private val HEIGHT = 1280
    private val DPI = 320

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val ipInput = findViewById<EditText>(R.id.ipInput)
        val startBtn = findViewById<Button>(R.id.startBtn)
        val statusText = findViewById<TextView>(R.id.statusText)

        startBtn.setOnClickListener {
            if (!streaming) {
                targetIp = ipInput.text.toString().trim()
                if (targetIp.isEmpty()) {
                    statusText.text = "Enter PC IP first!"
                    return@setOnClickListener
                }
                statusText.text = "Requesting permission..."
                startActivityForResult(
                    projectionManager!!.createScreenCaptureIntent(),
                    REQUEST_CODE
                )
            } else {
                stopStreaming()
                startBtn.text = "Start Streaming"
                statusText.text = "Stopped"
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE && resultCode == Activity.RESULT_OK && data != null) {
            val statusText = findViewById<TextView>(R.id.statusText)
            val startBtn = findViewById<Button>(R.id.startBtn)

            thread {
                try {
                    runOnUiThread { statusText.text = "Connecting to PC..." }
                    val socket = Socket(targetIp, PORT)
                    socket.setTcpNoDelay(true)
                    outputStream = socket.getOutputStream()

                    runOnUiThread {
                        statusText.text = "Connected! Starting stream..."
                        startBtn.text = "Stop"
                    }

                    mediaProjection = projectionManager!!.getMediaProjection(resultCode, data)
                    startCapture()
                    streaming = true
                    runOnUiThread { statusText.text = "Streaming!" }

                } catch (e: Exception) {
                    runOnUiThread {
                        statusText.text = "Error: ${e.message}"
                        startBtn.text = "Start Streaming"
                    }
                }
            }
        }
    }

    private fun startCapture() {
        imageReader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2)

        val handlerThread = HandlerThread("ScreenCapture")
        handlerThread.start()
        val handler = Handler(handlerThread.looper)

        virtualDisplay = mediaProjection!!.createVirtualDisplay(
            "ScreenShare",
            WIDTH, HEIGHT, DPI,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface, null, handler
        )

        imageReader!!.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val planes = image.planes
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * WIDTH

                val bitmap = Bitmap.createBitmap(
                    WIDTH + rowPadding / pixelStride,
                    HEIGHT,
                    Bitmap.Config.ARGB_8888
                )
                bitmap.copyPixelsFromBuffer(buffer)

                val croppedBitmap = Bitmap.createBitmap(bitmap, 0, 0, WIDTH, HEIGHT)

                val baos = ByteArrayOutputStream()
                croppedBitmap.compress(Bitmap.CompressFormat.JPEG, 60, baos)
                val jpegBytes = baos.toByteArray()

                // Send 4-byte size header + JPEG data
                val sizeHeader = ByteArray(4)
                sizeHeader[0] = (jpegBytes.size shr 24).toByte()
                sizeHeader[1] = (jpegBytes.size shr 16).toByte()
                sizeHeader[2] = (jpegBytes.size shr 8).toByte()
                sizeHeader[3] = jpegBytes.size.toByte()

                outputStream?.write(sizeHeader)
                outputStream?.write(jpegBytes)
                outputStream?.flush()

                bitmap.recycle()
                croppedBitmap.recycle()
            } catch (e: Exception) {
                // stream ended
            } finally {
                image.close()
            }
        }, handler)
    }

    private fun stopStreaming() {
        streaming = false
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        outputStream?.close()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopStreaming()
    }
}
