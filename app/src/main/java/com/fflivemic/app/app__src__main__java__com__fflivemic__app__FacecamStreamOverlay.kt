package com.fflivemic.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import com.pedro.encoder.input.gl.render.filters.`object`.SurfaceFilterRender
import com.pedro.library.view.GlInterface

/**
 * Adds the front camera directly to RootEncoder's outgoing GL stream.
 *
 * The LayoutItem uses normalized values (0f..1f) for x, y, width and height.
 * Call updateLayout() while streaming to resize or reposition the facecam.
 */
class FacecamStreamOverlay(
    private val context: Context,
    private val glInterface: GlInterface,
    initialLayout: LayoutItem
) {
    companion object {
        private const val TAG = "FFLiveMicFacecamStream"
        private const val CAMERA_WIDTH = 640
        private const val CAMERA_HEIGHT = 480
        private const val FORCE_RENDER_FPS = 30
    }

    @Volatile
    private var layout: LayoutItem = initialLayout

    private val cameraManager =
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private val cameraThread = HandlerThread("FFLiveMicFacecamCamera").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)

    @Volatile private var cameraDevice: CameraDevice? = null
    @Volatile private var captureSession: CameraCaptureSession? = null
    @Volatile private var cameraSurface: Surface? = null
    @Volatile private var closed = false

    @Volatile private var started = false
    private var filterAdded = false

    private val surfaceFilter = SurfaceFilterRender { texture: SurfaceTexture ->
        if (closed) return@SurfaceFilterRender

        try {
            texture.setDefaultBufferSize(CAMERA_WIDTH, CAMERA_HEIGHT)
            val surface = Surface(texture)
            cameraSurface = surface
            openFrontCamera(surface)
        } catch (e: Exception) {
            Log.e(TAG, "Could not prepare facecam output surface", e)
        }
    }

    /**
     * Starts the facecam and adds it to the outgoing stream.
     * Safe to call more than once; subsequent calls do not add duplicate filters.
     */
    @Synchronized
    fun start() {
        check(!closed) { "Facecam stream overlay already closed" }
        check(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        ) { "Camera permission not granted" }

        if (started) {
            updateFilterLayout()
            return
        }

        updateFilterLayout()
        try {
            // Keep GL frames flowing while the captured screen is momentarily static.
            glInterface.setForceRender(true, FORCE_RENDER_FPS)
            glInterface.addFilter(surfaceFilter)
            filterAdded = true
            started = true
        } catch (e: Exception) {
            try {
                glInterface.setForceRender(false, FORCE_RENDER_FPS)
            } catch (_: Exception) {
                // Preserve the original startup failure.
            }
            Log.e(TAG, "Could not add facecam filter to stream", e)
            throw e
        }
    }

    /**
     * Updates facecam size and position without restarting the camera.
     * Layout values are clamped to the visible stream area.
     */
    @Synchronized
    fun updateLayout(newLayout: LayoutItem) {
        check(!closed) { "Facecam stream overlay already closed" }
        layout = newLayout
        updateFilterLayout()
    }

    private fun updateFilterLayout() {
        surfaceFilter.setScale(
            (layout.width * 100f).coerceIn(1f, 100f),
            (layout.height * 100f).coerceIn(1f, 100f)
        )
        surfaceFilter.setPosition(
            (layout.x * 100f).coerceIn(0f, 100f),
            (layout.y * 100f).coerceIn(0f, 100f)
        )
    }

    private fun openFrontCamera(output: Surface) {
        if (closed) return

        try {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) ==
                    android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
            } ?: error("Front camera not found")

            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (closed) {
                            camera.close()
                            return
                        }

                        cameraDevice = camera
                        createSession(camera, output)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        try {
                            captureSession?.close()
                        } catch (_: Exception) {
                        }
                        captureSession = null
                        camera.close()
                        if (cameraDevice === camera) cameraDevice = null
                        Log.w(TAG, "Front camera disconnected")
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        try {
                            captureSession?.close()
                        } catch (_: Exception) {
                        }
                        captureSession = null
                        camera.close()
                        if (cameraDevice === camera) cameraDevice = null
                        Log.e(TAG, "Front camera error: $error")
                    }
                },
                cameraHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "Unable to open front camera", e)
        }
    }

    private fun createSession(camera: CameraDevice, output: Surface) {
        if (closed) {
            camera.close()
            return
        }

        try {
            camera.createCaptureSession(
                listOf(output),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (closed || cameraDevice !== camera) {
                            session.close()
                            return
                        }

                        captureSession = session
                        try {
                            val request = camera.createCaptureRequest(
                                CameraDevice.TEMPLATE_RECORD
                            ).apply {
                                addTarget(output)
                                set(
                                    CaptureRequest.CONTROL_MODE,
                                    CaptureRequest.CONTROL_MODE_AUTO
                                )
                                set(
                                    CaptureRequest.CONTROL_AF_MODE,
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                                )
                            }.build()

                            session.setRepeatingRequest(request, null, cameraHandler)
                        } catch (e: Exception) {
                            Log.e(TAG, "Could not start facecam capture", e)
                            try {
                                session.close()
                            } catch (_: Exception) {
                            }
                            if (captureSession === session) captureSession = null
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.e(TAG, "Facecam capture session configuration failed")
                        session.close()
                    }
                },
                cameraHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not create facecam capture session", e)
        }
    }

    /**
     * Releases camera resources and removes the facecam filter.
     * This instance cannot be started again after close().
     */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        started = false

        try {
            captureSession?.stopRepeating()
        } catch (_: Exception) {
        }
        try {
            captureSession?.abortCaptures()
        } catch (_: Exception) {
        }
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null

        try {
            cameraDevice?.close()
        } catch (_: Exception) {
        }
        cameraDevice = null

        try {
            cameraSurface?.release()
        } catch (_: Exception) {
        }
        cameraSurface = null

        if (filterAdded) {
            try {
                glInterface.removeFilter(surfaceFilter)
            } catch (e: Exception) {
                Log.w(TAG, "Could not remove facecam GL filter", e)
            }
            filterAdded = false
        }

        try {
            glInterface.setForceRender(false, FORCE_RENDER_FPS)
        } catch (e: Exception) {
            Log.w(TAG, "Could not disable forced GL rendering", e)
        }

        cameraThread.quitSafely()
    }
}
