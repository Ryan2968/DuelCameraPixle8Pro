package com.cixiidae.duelcamera

import android.Manifest
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresPermission
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.cixiidae.duelcamera.ui.theme.DuelCameraTheme
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DuelCameraTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    DualCameraScreen(
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun DualCameraScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val cameraManager = remember { context.getSystemService(Context.CAMERA_SERVICE) as CameraManager }
    val cameraPermissionState = rememberPermissionState(Manifest.permission.CAMERA)

    // State for camera IDs
    var logicalCameraId by remember { mutableStateOf<String?>(null) }
    var wideCameraId by remember { mutableStateOf<String?>(null) }
    var ultraWideCameraId by remember { mutableStateOf<String?>(null) }

    // State for surfaces
    var wideSurface by remember { mutableStateOf<Surface?>(null) }
    var ultraWideSurface by remember { mutableStateOf<Surface?>(null) }

    // Request permission on launch
    LaunchedEffect(Unit) {
        if (!cameraPermissionState.status.isGranted) {
            cameraPermissionState.launchPermissionRequest()
        }
    }

    // Find logical and physical camera IDs
    LaunchedEffect(cameraPermissionState.status) {
        if (cameraPermissionState.status.isGranted) {
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                if (capabilities?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ) {
                    val physicalCameras = chars.physicalCameraIds
                    if (physicalCameras.size >= 2) {
                        logicalCameraId = id
                        val physicalCameraDetails = physicalCameras.map { physId ->
                            val physChars = cameraManager.getCameraCharacteristics(physId)
                            val focalLength = physChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
                            Pair(physId, focalLength)
                        }.sortedBy { it.second }

                        ultraWideCameraId = physicalCameraDetails[0].first
                        wideCameraId = physicalCameraDetails[1].first
                        Log.d("DualCameraScreen", "Found logical camera $id with UW=$ultraWideCameraId and W=$wideCameraId")
                        break
                    }
                }
            }
        }
    }

    // Key to relaunch the effect when all conditions are met
    val allReady = cameraPermissionState.status.isGranted &&
            logicalCameraId != null &&
            wideCameraId != null &&
            ultraWideCameraId != null &&
            wideSurface != null &&
            ultraWideSurface != null

    LaunchedEffect(allReady) {
        if (!allReady) {
            Log.d("DualCameraScreen", "Waiting for all conditions to be met.")
            return@LaunchedEffect
        }

        Log.d("DualCameraScreen", "All conditions met. Opening logical camera and configuring streams.")

        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null

        try {
            // Open the single LOGICAL camera
            device = openCamera(cameraManager, logicalCameraId!!, Handler(Looper.getMainLooper()))

            // Create two output configurations, one for each surface
            val ultraWideOutput = OutputConfiguration(ultraWideSurface!!)
            val wideOutput = OutputConfiguration(wideSurface!!)

            // IMPORTANT: Assign a physical camera ID to each output
            ultraWideOutput.setPhysicalCameraId(ultraWideCameraId)
            wideOutput.setPhysicalCameraId(wideCameraId)

            val outputs = listOf(ultraWideOutput, wideOutput)

            // Create a single session with the two outputs
            session = createCaptureSession(device, outputs)

            // Create a single request that targets BOTH surfaces
            val captureRequestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            captureRequestBuilder.addTarget(ultraWideSurface!!)
            captureRequestBuilder.addTarget(wideSurface!!)

            session.setRepeatingRequest(captureRequestBuilder.build(), null, Handler(Looper.getMainLooper()))

            awaitCancellation()
        } catch (e: Exception) {
            Log.e("DualCameraScreen", "Error in camera session", e)
        } finally {
            Log.d("DualCameraScreen", "Closing camera session.")
            session?.close()
            device?.close()
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CameraView(
                modifier = Modifier.weight(1f),
                label = "Ultra Wide",
                onSurfaceReady = { ultraWideSurface = it }
            )
            CameraView(
                modifier = Modifier.weight(1f),
                label = "Wide (Main)",
                onSurfaceReady = { wideSurface = it }
            )
        }
    }
}

@Composable
fun CameraView(
    modifier: Modifier = Modifier,
    label: String,
    onSurfaceReady: (Surface) -> Unit
) {
    Box(modifier = modifier) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
                            onSurfaceReady(Surface(surface))
                        }
                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {}
                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        Text(
            text = label,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(8.dp),
            color = Color.White,
            fontSize = 16.sp
        )
    }
}

@RequiresPermission(Manifest.permission.CAMERA)
private suspend fun openCamera(
    cameraManager: CameraManager,
    cameraId: String,
    handler: Handler? = null
): CameraDevice = suspendCancellableCoroutine { continuation ->
    try {
        cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (continuation.isActive) continuation.resume(camera)
            }

            override fun onDisconnected(camera: CameraDevice) {
                Log.w("openCamera", "Camera disconnected: ${camera.id}")
                camera.close()
            }

            override fun onError(camera: CameraDevice, error: Int) {
                val errorMessage = "Camera error on device ${camera.id}: $error"
                Log.e("openCamera", errorMessage)
                if (continuation.isActive) {
                    continuation.resumeWithException(RuntimeException(errorMessage))
                }
                camera.close()
            }
        }, handler)
    } catch (e: Exception) {
        if (continuation.isActive) continuation.resumeWithException(e)
    }
}

private suspend fun createCaptureSession(
    device: CameraDevice,
    outputs: List<OutputConfiguration>
): CameraCaptureSession = suspendCancellableCoroutine { continuation ->
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        continuation.resumeWithException(IllegalStateException("This API requires Android P+"))
        return@suspendCancellableCoroutine
    }

    val executor = Executors.newSingleThreadExecutor()
    val sessionConfig = SessionConfiguration(
        SessionConfiguration.SESSION_REGULAR,
        outputs,
        executor,
        object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (continuation.isActive) continuation.resume(session)
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                val errorMessage = "Capture session configuration failed"
                Log.e("createCaptureSession", errorMessage)
                if (continuation.isActive) {
                    continuation.resumeWithException(RuntimeException(errorMessage))
                }
            }
        }
    )

    try {
        device.createCaptureSession(sessionConfig)
    } catch (e: Exception) {
        if (continuation.isActive) continuation.resumeWithException(e)
    }
}

@Preview(showBackground = true)
@Composable
fun DualCameraScreenPreview() {
    DuelCameraTheme {
        DualCameraScreen()
    }
}
