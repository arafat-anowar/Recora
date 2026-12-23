package com.veylco.record.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.util.AttributeSet
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import androidx.core.content.ContextCompat
import kotlin.math.abs

class CameraBubbleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : TextureView(context, attrs, defStyleAttr) {

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var previewSize: Size = Size(640, 480)
    private var isStopped = false

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        clipToOutline = true

        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                isStopped = false
                startCamera(surface, width, height)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                configureTransform(width, height)
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                stopCamera()
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCamera(texture: SurfaceTexture, viewWidth: Int, viewHeight: Int) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        val frontCameraId = try {
            manager.cameraIdList.firstOrNull { id ->
                val chars = manager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            }
        } catch (_: Exception) {
            null
        } ?: return

        try {
            val chars = manager.getCameraCharacteristics(frontCameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val choices = map?.getOutputSizes(SurfaceTexture::class.java)
            if (!choices.isNullOrEmpty()) {
                // Pick a compact size near 480-720px so the bubble stays sharp without heavy load
                previewSize = choices
                    .filter { it.width in 320..1280 && it.height in 240..1280 }
                    .minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
                    ?: choices.first()
            }

            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            configureTransform(viewWidth, viewHeight)

            manager.openCamera(frontCameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (isStopped || !isAvailable) {
                        camera.close()
                        return
                    }
                    cameraDevice = camera
                    val st = surfaceTexture ?: return
                    val surface = Surface(st)
                    previewSurface = surface

                    try {
                        val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surface)
                        }
                        val sessionConfig = SessionConfiguration(
                            SessionConfiguration.SESSION_REGULAR,
                            listOf(OutputConfiguration(surface)),
                            context.mainExecutor,
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    if (isStopped) {
                                        session.close()
                                        return
                                    }
                                    captureSession = session
                                    try {
                                        session.setRepeatingRequest(builder.build(), null, null)
                                    } catch (e: Exception) {
                                        Log.w(TAG, "setRepeatingRequest failed: ${e.message}")
                                    }
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    Log.w(TAG, "Camera capture session configure failed")
                                }
                            }
                        )
                        camera.createCaptureSession(sessionConfig)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to create camera session: ${e.message}")
                        stopCamera()
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (cameraDevice == camera) cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (cameraDevice == camera) cameraDevice = null
                }
            }, null)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open front camera: ${e.message}")
        }
    }

    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        if (viewWidth == 0 || viewHeight == 0) return

        val matrix = Matrix()
        val centerX = viewWidth / 2f
        val centerY = viewHeight / 2f

        // Center-crop scale for portrait sensor output mapped into square bubble
        val bufferWidth = previewSize.height.toFloat()
        val bufferHeight = previewSize.width.toFloat()
        val scale = maxOf(viewWidth / bufferWidth, viewHeight / bufferHeight)
        val scaleX = (bufferWidth * scale) / viewWidth
        val scaleY = (bufferHeight * scale) / viewHeight

        matrix.setScale(scaleX, scaleY, centerX, centerY)
        setTransform(matrix)
    }

    fun stopCamera() {
        isStopped = true
        try { captureSession?.close() } catch (_: Exception) {}
        captureSession = null
        try { cameraDevice?.close() } catch (_: Exception) {}
        cameraDevice = null
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
    }

    companion object {
        private const val TAG = "CameraBubbleView"
    }
}
