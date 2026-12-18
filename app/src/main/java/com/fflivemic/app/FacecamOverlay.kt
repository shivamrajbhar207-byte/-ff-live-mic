
package com.fflivemic.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Floating front-camera preview for FF Live Mic. */
class FacecamOverlay(private val context: Context) {

    companion object {
        private const val TAG = "FFLiveMicFacecam"
        private const val WIDTH_DP = 150
        private const val HEIGHT_DP = 210
    }

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val cameraManager =
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var root: FrameLayout? = null
    private var textureView: TextureView? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var visible = false

    fun show() {
        if (visible) return

        if (!Settings.canDrawOverlays(context)) {
            Toast.makeText(
                context,
                "पहले Floating Window अनुमति दें",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        if (context.checkSelfPermission(Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(
                context,
                "पहले Camera permission दें",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        startCameraThread()

        val preview = TextureView(context)
        textureView = preview

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xDD171717.toInt())

            addView(
                TextView(context).apply {
                    text = "● FACE CAM"
                    textSize = 11f
                    setTextColor(0xFFFF8A50.toInt())
                    setPadding(dp(8), dp(7), dp(4), dp(7))
                },
                LinearLayout.LayoutParams(0, -2, 1f)
            )

            addView(Button(context).apply {
                text = "×"
                textSize = 16f
                minWidth = dp(36)
                minimumWidth = dp(36)
                minHeight = dp(32)
                minimumHeight = dp(32)
                setPadding(0, 0, 0, 0)
                setOnClickListener { hide() }
            })
        }

        val container = FrameLayout(context).apply {
            setBackgroundColor(0xFF101010.toInt())

            addView(
                preview,
                FrameLayout.LayoutParams(-1, -1)
            )

            addView(
                header,
                FrameLayout.LayoutParams(
                    -1,
                    dp(36),
                    Gravity.TOP
                )
            )

            // Bottom-right resize handle: drag it to change the floating camera size.
            addView(
                TextView(context).apply {
                    text = "◢"
                    textSize = 20f
                    gravity = Gravity.CENTER
                    setTextColor(0xFFFFFFFF.toInt())
                    setBackgroundColor(0xAA171717.toInt())
                    setPadding(dp(5), dp(2), dp(5), dp(2))
                    setOnTouchListener(ResizeTouchListener())
                },
                FrameLayout.LayoutParams(
                    dp(30),
                    dp(30),
                    Gravity.BOTTOM or Gravity.END
                )
            )
        }

        root = container

        val params = WindowManager.LayoutParams(
            dp(WIDTH_DP),
            dp(HEIGHT_DP),
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(120)
        }

        windowParams = params
        header.setOnTouchListener(DragTouchListener(params))

        try {
            windowManager.addView(container, params)
            visible = true

            if (preview.isAvailable) {
                preview.surfaceTexture?.let { surface ->
                    openCamera(surface, preview.width, preview.height)
                }
            } else {
                preview.surfaceTextureListener =
                    object : TextureView.SurfaceTextureListener {

                        override fun onSurfaceTextureAvailable(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int
                        ) {
                            openCamera(surface, width, height)
                        }

                        override fun onSurfaceTextureSizeChanged(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int
                        ) {
                        }

                        override fun onSurfaceTextureDestroyed(
                            surface: SurfaceTexture
                        ): Boolean {
                            return true
                        }

                        override fun onSurfaceTextureUpdated(
                            surface: SurfaceTexture
                        ) {
                        }
                    }
            }

        } catch (e: Exception) {
            Log.e(TAG, "Could not add facecam window", e)
            visible = false

            Toast.makeText(
                context,
                "Facecam window नहीं खुली: ${e.message}",
                Toast.LENGTH_LONG
            ).show()

            closeCamera()
        }
    }

    fun hide() {
        val view = root

        if (view != null) {
            try {
                windowManager.removeView(view)
            } catch (e: Exception) {
                Log.e(TAG, "Could not remove facecam window", e)
            }
        }

        root = null
        textureView = null
        windowParams = null
        visible = false

        closeCamera()
    }

    fun close() {
        hide()
    }

    private fun openCamera(
        surfaceTexture: SurfaceTexture,
        width: Int,
        height: Int
    ) {
        val handler = cameraHandler ?: return

        if (!visible) return

        if (context.checkSelfPermission(Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        try {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id).get(
                    android.hardware.camera2.CameraCharacteristics.LENS_FACING
                ) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
            } ?: cameraManager.cameraIdList.firstOrNull()
                ?: throw IllegalStateException("इस फोन में कैमरा नहीं मिला")

            surfaceTexture.setDefaultBufferSize(
                width.coerceAtLeast(1),
                height.coerceAtLeast(1)
            )

            val surface = Surface(surfaceTexture)
            previewSurface = surface

            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {

                    override fun onOpened(camera: CameraDevice) {
                        if (!visible) {
                            camera.close()
                            return
                        }

                        cameraDevice = camera

                        try {
                            val request = camera.createCaptureRequest(
                                CameraDevice.TEMPLATE_PREVIEW
                            ).apply {
                                addTarget(surface)

                                set(
                                    CaptureRequest.CONTROL_AF_MODE,
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                )
                            }

                            camera.createCaptureSession(
                                listOf(surface),
                                object : CameraCaptureSession.StateCallback() {

                                    override fun onConfigured(
                                        session: CameraCaptureSession
                                    ) {
                                        if (!visible) {
                                            session.close()
                                            return
                                        }

                                        captureSession = session

                                        try {
                                            session.setRepeatingRequest(
                                                request.build(),
                                                null,
                                                handler
                                            )
                                        } catch (e: Exception) {
                                            Log.e(
                                                TAG,
                                                "Preview request failed",
                                                e
                                            )
                                        }
                                    }

                                    override fun onConfigureFailed(
                                        session: CameraCaptureSession
                                    ) {
                                        Log.e(
                                            TAG,
                                            "Camera preview configuration failed"
                                        )
                                        session.close()
                                    }
                                },
                                handler
                            )

                        } catch (e: Exception) {
                            Log.e(
                                TAG,
                                "Could not start camera preview",
                                e
                            )
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()

                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                    }

                    override fun onError(
                        camera: CameraDevice,
                        error: Int
                    ) {
                        camera.close()

                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }

                        Log.e(TAG, "Camera error: $error")
                    }
                },
                handler
            )

        } catch (e: SecurityException) {
            Log.e(TAG, "Camera permission missing", e)

        } catch (e: Exception) {
            Log.e(TAG, "Could not open camera", e)

            Toast.makeText(
                context,
                "कैमरा शुरू नहीं हुआ: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun closeCamera() {
        try {
            captureSession?.stopRepeating()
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
            previewSurface?.release()
        } catch (_: Exception) {
        }

        previewSurface = null

        cameraThread?.quitSafely()

        try {
            cameraThread?.join(400)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        cameraThread = null
        cameraHandler = null
    }

    private fun startCameraThread() {
        if (cameraThread != null) return

        cameraThread = HandlerThread(
            "FFLiveMicCamera"
        ).also {
            it.start()
            cameraHandler = Handler(it.looper)
        }
    }

    @Suppress("DEPRECATION")
    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(value: Int): Int {
        return (
            value * context.resources.displayMetrics.density
        ).toInt()
    }


    private inner class ResizeTouchListener : View.OnTouchListener {
        private var startWidth = 0
        private var startHeight = 0
        private var touchX = 0f
        private var touchY = 0f

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val params = windowParams ?: return false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startWidth = params.width
                    startHeight = params.height
                    touchX = event.rawX
                    touchY = event.rawY
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val density = context.resources.displayMetrics.density
                    val minWidth = dp(110)
                    val minHeight = dp(150)
                    val maxWidth = (context.resources.displayMetrics.widthPixels * 0.8f).toInt()
                    val maxHeight = (context.resources.displayMetrics.heightPixels * 0.8f).toInt()

                    params.width = (startWidth + (event.rawX - touchX).toInt())
                        .coerceIn(minWidth, maxWidth)
                    params.height = (startHeight + (event.rawY - touchY).toInt())
                        .coerceIn(minHeight, maxHeight)

                    try {
                        root?.let { windowManager.updateViewLayout(it, params) }
                    } catch (e: Exception) {
                        Log.e(TAG, "Facecam resize failed", e)
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
            }
            return true
        }
    }

    private inner class DragTouchListener(
        private val params: WindowManager.LayoutParams
    ) : View.OnTouchListener {

        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f

        override fun onTouch(
            view: View,
            event: MotionEvent
        ): Boolean {

            when (event.action) {

                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    params.x = startX +
                        (event.rawX - touchX).toInt()

                    params.y = startY +
                        (event.rawY - touchY).toInt()

                    try {
                        root?.let {
                            windowManager.updateViewLayout(it, params)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Facecam move failed", e)
                    }

                    return true
                }
            }

            return true
        }
    }
}
