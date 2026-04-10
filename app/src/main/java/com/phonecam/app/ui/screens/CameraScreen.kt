package com.phonecam.app.ui.screens

import android.app.Activity
import android.util.Size
import android.view.ViewGroup
import android.view.WindowManager
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.LifecycleOwner
import com.phonecam.app.camera.CameraStreamManager
import com.phonecam.app.server.MjpegServer
import com.phonecam.app.util.NetworkUtils
import com.phonecam.app.util.QrGenerator
import kotlinx.coroutines.delay

private val RESOLUTIONS = listOf(
    "480p" to Size(640, 480),
    "720p" to Size(1280, 720),
    "1080p" to Size(1920, 1080)
)

@Composable
fun CameraScreen(
    cameraManager: CameraStreamManager,
    lifecycleOwner: LifecycleOwner,
    permissionsGranted: Boolean,
    onStartStreaming: () -> Unit,
    onStopStreaming: () -> Unit,
    getClientCount: () -> Int,
    isStreaming: () -> Boolean,
    pairingCode: String = "",
    onPcTokenScanned: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current

    var streaming by remember { mutableStateOf(false) }
    var clientCount by remember { mutableIntStateOf(0) }
    var ipAddress by remember { mutableStateOf<String?>(null) }
    var connectionTab by remember { mutableIntStateOf(0) }
    var flashOn by remember { mutableStateOf(false) }
    var zoomRatio by remember { mutableStateOf(1f) }
    var showZoomLevel by remember { mutableStateOf(false) }
    var selectedRes by remember { mutableIntStateOf(1) }
    var copied by remember { mutableStateOf(false) }
    var qrScanStatus by remember { mutableStateOf("") }

    val port = MjpegServer.DEFAULT_PORT
    val streamUrl = "http://${ipAddress ?: "..."}:$port"
    // USB connection is handled automatically by LensCast Desktop

    val previewView = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }


    // QR scanning — activate when QR tab is selected and streaming
    LaunchedEffect(connectionTab, streaming) {
        if (connectionTab == 2 && streaming) {
            qrScanStatus = "Point your camera at the QR code on your PC"
            cameraManager.onQrDetected = { qrData ->
                // Parse lenscast-qr://TOKEN or lenscast-pc://TOKEN
                val token = qrData
                    .removePrefix("lenscast-qr://")
                    .removePrefix("lenscast-pc://")
                    .trim()
                if (token.isNotEmpty() && qrScanStatus != "QR scanned! PC will connect automatically.") {
                    onPcTokenScanned(token)
                    qrScanStatus = "QR scanned! PC will connect automatically."
                    cameraManager.scanForQr = false
                }
            }
            cameraManager.scanForQr = true
        } else {
            cameraManager.scanForQr = false
            cameraManager.onQrDetected = null
        }
    }

    // Start camera once permissions are granted
    LaunchedEffect(permissionsGranted) {
        if (permissionsGranted) {
            cameraManager.startCamera(lifecycleOwner, previewView)
            ipAddress = NetworkUtils.getWifiIpAddress(context)
        }
    }

    // Keep screen on while streaming
    val window = (context as? Activity)?.window
    val originalBrightness = remember {
        window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
    DisposableEffect(streaming) {
        if (streaming) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // Front camera "flash" = max screen brightness
    DisposableEffect(flashOn, cameraManager.useFrontCamera) {
        if (flashOn && cameraManager.useFrontCamera) {
            window?.attributes = window?.attributes?.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            }
        } else {
            window?.attributes = window?.attributes?.apply {
                screenBrightness = originalBrightness
            }
        }
        onDispose {
            window?.attributes = window?.attributes?.apply {
                screenBrightness = originalBrightness
            }
        }
    }

    // Poll service state + client count
    LaunchedEffect(Unit) {
        while (true) {
            val actual = isStreaming()
            if (streaming && !actual) streaming = false
            if (streaming) clientCount = getClientCount()
            delay(500)
        }
    }

    // Auto-hide zoom indicator
    LaunchedEffect(showZoomLevel) {
        if (showZoomLevel) { delay(1500); showZoomLevel = false }
    }

    // Auto-hide "Copied!" feedback
    LaunchedEffect(copied) {
        if (copied) { delay(2000); copied = false }
    }

    Box(modifier = Modifier.fillMaxSize()) {

        // ── Camera preview with pinch-to-zoom ──
        AndroidView(
            factory = { previewView },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        zoomRatio = (zoomRatio * zoom).coerceIn(1f, cameraManager.maxZoomRatio)
                        cameraManager.setZoom(zoomRatio)
                        showZoomLevel = true
                    }
                }
        )

        // ── Zoom level badge ──
        AnimatedVisibility(
            visible = showZoomLevel,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Text(
                "%.1fx".format(zoomRatio),
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }

        // ── Top bar ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("LensCast", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)

            Row {
                IconButton(
                    onClick = {
                        flashOn = !flashOn
                        // Rear camera: hardware torch. Front camera: screen brightness (handled by DisposableEffect)
                        if (!cameraManager.useFrontCamera) {
                            cameraManager.toggleFlash(flashOn)
                        }
                    },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = if (flashOn) Color(0xFFFFD54F) else Color.Black.copy(alpha = 0.4f),
                        contentColor = if (flashOn) Color.Black else Color.White
                    )
                ) {
                    Icon(
                        if (flashOn) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                        contentDescription = "Flash"
                    )
                }
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = {
                        cameraManager.switchCamera(lifecycleOwner, previewView)
                        flashOn = false
                        zoomRatio = 1f
                    },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.4f),
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Filled.Cameraswitch, contentDescription = "Switch camera")
                }
            }
        }

        // ── Bottom panel ──
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Color.Black.copy(alpha = 0.75f),
                    RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
                )
                .padding(24.dp)
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (streaming) {
                // ── Live indicator ──
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 12.dp)
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF4CAF50)))
                    Spacer(Modifier.width(8.dp))
                    Text("LIVE", color = Color(0xFF4CAF50), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.width(16.dp))
                    Icon(Icons.Filled.Person, null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("$clientCount connected", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
                }

                // ── Connection card ──
                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.1f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Tab row
                        Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.Center) {
                            FilterChip(
                                selected = connectionTab == 0,
                                onClick = { connectionTab = 0 },
                                label = { Text("WiFi") },
                                leadingIcon = { Icon(Icons.Filled.Wifi, null, Modifier.size(16.dp)) }
                            )
                            Spacer(Modifier.width(8.dp))
                            FilterChip(
                                selected = connectionTab == 1,
                                onClick = { connectionTab = 1 },
                                label = { Text("USB") },
                                leadingIcon = { Icon(Icons.Filled.Usb, null, Modifier.size(16.dp)) }
                            )
                            Spacer(Modifier.width(8.dp))
                            FilterChip(
                                selected = connectionTab == 2,
                                onClick = { connectionTab = 2 },
                                label = { Text("QR") }
                            )
                        }

                        when (connectionTab) {
                            // ── WiFi tab ──
                            0 -> {
                                // Pairing code — large, spaced-out digits
                                if (pairingCode.isNotEmpty()) {
                                    val spacedCode = pairingCode.toList().joinToString("  ")
                                    Text(
                                        spacedCode,
                                        color = Color(0xFF4FC3F7),
                                        fontSize = 36.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        letterSpacing = 4.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                clipboardManager.setText(AnnotatedString(pairingCode))
                                                copied = true
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            }
                                            .background(Color.White.copy(alpha = 0.05f))
                                            .padding(horizontal = 16.dp, vertical = 14.dp)
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        "Enter this code in LensCast Desktop to connect",
                                        color = Color.White.copy(alpha = 0.6f),
                                        fontSize = 12.sp,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    // Secondary IP:port for advanced users
                                    Text(
                                        streamUrl,
                                        color = Color.White.copy(alpha = 0.3f),
                                        fontSize = 11.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.clickable {
                                            if (ipAddress != null) {
                                                clipboardManager.setText(AnnotatedString(streamUrl))
                                                copied = true
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            }
                                        }
                                    )
                                } else {
                                    Text(
                                        "Starting...",
                                        color = Color.White.copy(alpha = 0.5f),
                                        fontSize = 13.sp
                                    )
                                }
                            }

                            // ── USB tab ──
                            1 -> {
                                Icon(
                                    Icons.Filled.Usb,
                                    contentDescription = null,
                                    tint = Color(0xFF4FC3F7),
                                    modifier = Modifier.size(36.dp)
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "1. Connect phone to PC via USB cable",
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "2. Open LensCast Desktop on your PC",
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "3. Click \"Connect via USB\"",
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "LensCast Desktop handles everything automatically",
                                    color = Color.White.copy(alpha = 0.4f),
                                    fontSize = 11.sp,
                                    textAlign = TextAlign.Center
                                )
                            }

                            // ── QR tab ──
                            2 -> {
                                Icon(
                                    Icons.Filled.QrCodeScanner,
                                    contentDescription = null,
                                    tint = Color(0xFF4FC3F7),
                                    modifier = Modifier.size(48.dp)
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    if (qrScanStatus.isNotEmpty()) qrScanStatus
                                    else "Point your camera at the QR code\non your PC screen",
                                    color = if (qrScanStatus.contains("Connected"))
                                        Color(0xFF4CAF50) else Color.White.copy(alpha = 0.7f),
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center,
                                    fontWeight = if (qrScanStatus.contains("Connected"))
                                        FontWeight.Bold else FontWeight.Normal
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "Open LensCast Desktop \u2192 QR tab",
                                    color = Color.White.copy(alpha = 0.4f),
                                    fontSize = 11.sp,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            } else {
                // ── Idle state ──
                Text(
                    "Stream your camera to any device",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 14.sp,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                if (ipAddress != null) {
                    Text(
                        "WiFi: $ipAddress",
                        color = Color.White.copy(alpha = 0.4f),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                } else {
                    Spacer(Modifier.height(12.dp))
                }

                // ── Resolution picker ──
                Row(
                    modifier = Modifier.padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    RESOLUTIONS.forEachIndexed { index, (label, _) ->
                        FilterChip(
                            selected = selectedRes == index,
                            onClick = {
                                selectedRes = index
                                val (_, size) = RESOLUTIONS[index]
                                cameraManager.setResolution(
                                    size.width, size.height,
                                    lifecycleOwner, previewView
                                )
                            },
                            label = { Text(label) }
                        )
                        if (index < RESOLUTIONS.lastIndex) Spacer(Modifier.width(8.dp))
                    }
                }
            }

            // ── Start / Stop button ──
            Button(
                onClick = {
                    if (streaming) {
                        onStopStreaming()
                        streaming = false
                    } else {
                        onStartStreaming()
                        streaming = true
                    }
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (streaming) Color(0xFFE53935) else Color(0xFF4FC3F7)
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(
                    if (streaming) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (streaming) "Stop Streaming" else "Start Streaming",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
