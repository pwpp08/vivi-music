/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.music.vivi.ui.screens.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.music.innertube.models.WatchEndpoint
import com.music.vivi.LocalPlayerConnection
import com.music.vivi.R
import com.music.vivi.models.toMediaMetadata
import com.music.vivi.playback.queues.YouTubeQueue
import com.music.vivi.scanner.CodeReader
import com.music.vivi.scanner.ScannedCode
import com.music.vivi.ui.component.IconButton
import com.music.vivi.ui.utils.backToMain
import com.music.vivi.utils.reportException
import com.music.vivi.viewmodels.ScanState
import com.music.vivi.viewmodels.SpotifyImportViewModel
import com.music.vivi.viewmodels.SpotifyScanViewModel
import kotlinx.coroutines.CancellationException
import java.util.concurrent.Executors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyScanScreen(
    navController: NavController,
    viewModel: SpotifyScanViewModel = viewModel(),
    importViewModel: SpotifyImportViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val playerConnection = LocalPlayerConnection.current
    val state by viewModel.state.collectAsStateWithLifecycle()

    fun cameraAllowed() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    var hasCamera by remember { mutableStateOf(cameraAllowed()) }
    var denied by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasCamera = it
        denied = !it
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.onImage(uri)
    }

    LaunchedEffect(Unit) {
        if (!hasCamera) permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    // Permission may have been granted in the system settings meanwhile
    LifecycleResumeEffect(Unit) {
        hasCamera = cameraAllowed()
        onPauseOrDispose { }
    }

    LaunchedEffect(state) {
        when (val current = state) {
            is ScanState.PlaySong -> {
                playerConnection?.playQueue(
                    YouTubeQueue(WatchEndpoint(videoId = current.song.id), current.song.toMediaMetadata()),
                )
                navController.navigateUp()
            }
            is ScanState.Open -> navController.navigate(current.route) {
                popUpTo("spotify_scan") { inclusive = true }
            }
            else -> Unit
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.scan_spotify_code)) },
                navigationIcon = {
                    IconButton(
                        onClick = { navController.navigateUp() },
                        onLongClick = { navController.backToMain() },
                    ) {
                        Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                    ) {
                        Icon(painterResource(R.drawable.image), stringResource(R.string.scan_from_image))
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.Center,
        ) {
            if (hasCamera && !cameraFailed) {
                CameraScanner(
                    active = state == ScanState.Scanning,
                    onCode = viewModel::onCode,
                    onFailed = { cameraFailed = true },
                )
                Box(
                    Modifier
                        .fillMaxWidth(0.88f)
                        .aspectRatio(1.6f)
                        .border(3.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(24.dp)),
                )
            }

            when (val current = state) {
                ScanState.Scanning -> when {
                    !hasCamera -> Message(stringResource(R.string.scan_camera_needed)) {
                        Button(
                            onClick = {
                                // Once refused for good, Android no longer shows the question
                                if (denied) {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null),
                                        ),
                                    )
                                } else {
                                    permissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                        ) { Text(stringResource(R.string.scan_allow_camera)) }
                    }
                    cameraFailed -> Message(stringResource(R.string.scan_camera_failed))
                    else -> Text(
                        text = stringResource(R.string.scan_hint),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(24.dp)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                is ScanState.Failed -> Message(stringResource(current.message, current.detail)) {
                    Button(onClick = viewModel::scanAgain) { Text(stringResource(R.string.scan_again)) }
                }
                is ScanState.PlaylistFound -> Message(stringResource(R.string.scan_import_playlist, current.name)) {
                    Button(
                        onClick = {
                            importViewModel.importPlaylistByUrl(current.url)
                            // That screen shows the progress
                            navController.navigate("settings/spotify") {
                                popUpTo("spotify_scan") { inclusive = true }
                            }
                        },
                    ) { Text(stringResource(R.string.scan_import)) }
                    TextButton(onClick = viewModel::scanAgain) { Text(stringResource(R.string.scan_again)) }
                }
                else -> Message(stringResource(R.string.scan_opening)) { CircularProgressIndicator() }
            }
        }
    }
}

@Composable
private fun Message(text: String, content: @Composable () -> Unit = {}) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.padding(32.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            content()
        }
    }
}

@Composable
private fun CameraScanner(active: Boolean, onCode: (ScannedCode) -> Unit, onFailed: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentActive by rememberUpdatedState(active)
    val currentOnCode by rememberUpdatedState(onCode)
    val currentOnFailed by rememberUpdatedState(onFailed)
    val executor = remember { Executors.newSingleThreadExecutor() }
    val previewView = remember { PreviewView(context) }
    val preview = remember { Preview.Builder().build() }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    )
                    .build(),
            )
            .build()
    }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    LaunchedEffect(lifecycleOwner) {
        try {
            val cameras = ProcessCameraProvider.awaitInstance(context)
            provider = cameras
            preview.surfaceProvider = previewView.surfaceProvider
            analysis.setAnalyzer(executor) { image ->
                image.use { frame -> if (currentActive) CodeReader.read(frame) else null }?.let { currentOnCode(it) }
            }
            val selector = if (cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                CameraSelector.DEFAULT_BACK_CAMERA
            } else {
                CameraSelector.DEFAULT_FRONT_CAMERA
            }
            cameras.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportException(e)
            currentOnFailed()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            executor.shutdown()
        }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}
