package com.paperscanner.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.paperscanner.app.data.ScanFilter
import com.paperscanner.app.data.ScanFormat
import com.paperscanner.app.data.ScanRepository
import com.paperscanner.app.ocr.NumberOcr
import kotlinx.coroutines.launch
import java.io.File

private sealed interface ScanUiState {
    data object Ready : ScanUiState
    data object Reading : ScanUiState
    data class Result(
        val bitmap: Bitmap,
        val detectedNumber: String?,
        val ocrFailed: Boolean
    ) : ScanUiState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScannerScreen(
    repository: ScanRepository,
    onBack: () -> Unit,
    onScanSaved: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    var uiState by remember { mutableStateOf<ScanUiState>(ScanUiState.Ready) }
    var serialInput by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(ScanFilter.ORIGINAL) }
    var selectedFormat by remember { mutableStateOf(ScanFormat.JPG) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }

    fun resetForScanAgain() {
        (uiState as? ScanUiState.Result)?.bitmap?.recycle()
        serialInput = ""
        errorMessage = null
        uiState = ScanUiState.Ready
    }

    fun processGalleryImage(uri: Uri) {
        errorMessage = null
        uiState = ScanUiState.Reading
        scope.launch {
            try {
                val result = NumberOcr.processGalleryUri(context, uri)
                serialInput = result.detectedNumber.orEmpty()
                uiState = ScanUiState.Result(
                    bitmap = result.orientedBitmap,
                    detectedNumber = result.detectedNumber,
                    ocrFailed = result.detectedNumber == null
                )
            } catch (_: Exception) {
                errorMessage = "Could not read selected image. Please try again."
                uiState = ScanUiState.Ready
            }
        }
    }

    // GetContent("image/*") reads from Gallery, Photos, Downloads, and phone memory reliably
    // across API 24-34 while preserving original EXIF orientation metadata.
    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            processGalleryImage(uri)
        }
    }

    fun capturePhoto() {
        val capture = imageCapture ?: return
        errorMessage = null
        val tempFile = File.createTempFile("capture_", ".jpg", context.cacheDir)
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
        uiState = ScanUiState.Reading

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    scope.launch {
                        try {
                            val result = NumberOcr.processCameraFile(tempFile)
                            serialInput = result.detectedNumber.orEmpty()
                            uiState = ScanUiState.Result(
                                bitmap = result.orientedBitmap,
                                detectedNumber = result.detectedNumber,
                                ocrFailed = result.detectedNumber == null
                            )
                        } catch (_: Exception) {
                            errorMessage = "Camera capture could not be processed. Please try again."
                            uiState = ScanUiState.Ready
                        } finally {
                            tempFile.delete()
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    tempFile.delete()
                    errorMessage = "Failed to take photo. Please try again."
                    uiState = ScanUiState.Ready
                }
            }
        )
    }

    Scaffold(
        containerColor = Color.White,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.White,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                title = { Text(text = "Scan Paper", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when {
                uiState is ScanUiState.Reading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.White),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Reading number...",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }

                uiState is ScanUiState.Result -> {
                    val resultState = uiState as ScanUiState.Result
                    OcrResultReviewView(
                        bitmap = resultState.bitmap,
                        ocrFailed = resultState.ocrFailed,
                        serialInput = serialInput,
                        selectedFilter = selectedFilter,
                        selectedFormat = selectedFormat,
                        onSerialChange = { serialInput = it.filter { ch -> ch.isDigit() } },
                        onFilterChange = { selectedFilter = it },
                        onFormatChange = { selectedFormat = it },
                        onSave = {
                            val cleaned = serialInput.trim()
                            if (cleaned.isEmpty()) {
                                errorMessage = "Please enter a serial number before saving."
                                return@OcrResultReviewView
                            }
                            scope.launch {
                                try {
                                    repository.saveScan(
                                        serialNumber = cleaned,
                                        bitmap = resultState.bitmap,
                                        format = selectedFormat,
                                        filter = selectedFilter
                                    )
                                    Toast.makeText(
                                        context,
                                        "Saved: $cleaned",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    onScanSaved()
                                } catch (_: Exception) {
                                    errorMessage = "Could not save scan to storage."
                                }
                            }
                        },
                        onScanAgain = { resetForScanAgain() },
                        errorMessage = errorMessage
                    )
                }

                !hasCameraPermission -> {
                    CameraPermissionPrompt(
                        onGrantClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        onChooseGalleryClick = { galleryPickerLauncher.launch("image/*") }
                    )
                }

                else -> {
                    Box(modifier = Modifier.fillMaxSize()) {
                        CameraPreviewSurface(
                            lifecycleOwner = lifecycleOwner,
                            onImageCaptureReady = { imageCapture = it },
                            onCameraError = { errorMessage = it }
                        )

                        FilledTonalButton(
                            onClick = { galleryPickerLauncher.launch("image/*") },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 16.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhotoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(text = "Choose from Gallery")
                        }

                        if (errorMessage != null) {
                            Text(
                                text = errorMessage.orEmpty(),
                                color = Color.White,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 72.dp, start = 20.dp, end = 20.dp)
                                    .background(Color(0xCC991B1B))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        IconButton(
                            onClick = { capturePhoto() },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 32.dp)
                                .size(76.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .border(4.dp, MaterialTheme.colorScheme.primary, CircleShape)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CameraAlt,
                                contentDescription = "Capture photo",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraPermissionPrompt(
    onGrantClick: () -> Unit,
    onChooseGalleryClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Outlined.CameraAlt,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Camera permission required",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Camera is needed to take a picture of the paper",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(onClick = onGrantClick) {
            Text(text = "Grant Permission")
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(onClick = onChooseGalleryClick) {
            Icon(
                imageVector = Icons.Outlined.PhotoLibrary,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.size(8.dp))
            Text(text = "Choose from Gallery")
        }
    }
}

@Composable
private fun CameraPreviewSurface(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onImageCaptureReady: (ImageCapture) -> Unit,
    onCameraError: (String) -> Unit
) {
    val context = LocalContext.current
    val previewView = remember { PreviewView(context) }

    DisposableEffect(lifecycleOwner) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val executor = ContextCompat.getMainExecutor(context)

        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()

                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    capture
                )
                onImageCaptureReady(capture)
            } catch (_: Exception) {
                onCameraError("Unable to start camera preview.")
            }
        }, executor)

        onDispose {
            runCatching { cameraProviderFuture.get().unbindAll() }
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun OcrResultReviewView(
    bitmap: Bitmap,
    ocrFailed: Boolean,
    serialInput: String,
    selectedFilter: ScanFilter,
    selectedFormat: ScanFormat,
    onSerialChange: (String) -> Unit,
    onFilterChange: (ScanFilter) -> Unit,
    onFormatChange: (ScanFormat) -> Unit,
    onSave: () -> Unit,
    onScanAgain: () -> Unit,
    errorMessage: String?
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "Captured paper preview",
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFFF4F4F2)),
            contentScale = ContentScale.Fit
        )

        Text(
            text = if (ocrFailed) {
                "The app could not read the number — type it manually below"
            } else {
                "Detected number:"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (ocrFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        )

        OutlinedTextField(
            value = serialInput,
            onValueChange = onSerialChange,
            label = { Text("Serial Number") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ScanFilter.entries.forEach { filter ->
                FilterChip(
                    selected = filter == selectedFilter,
                    onClick = { onFilterChange(filter) },
                    label = { Text(filter.label) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ScanFormat.entries.forEach { format ->
                FilterChip(
                    selected = format == selectedFormat,
                    onClick = { onFormatChange(format) },
                    label = { Text(format.label) }
                )
            }
        }

        if (errorMessage != null) {
            Text(
                text = errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onScanAgain,
                modifier = Modifier.weight(1f)
            ) {
                Text(text = "Scan Again")
            }
            Button(
                onClick = onSave,
                enabled = serialInput.isNotBlank(),
                modifier = Modifier.weight(1f)
            ) {
                Text(text = "Save")
            }
        }
    }
}
