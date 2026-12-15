package com.robin.audiolame

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.robin.audiolame.ui.StudioViewModel
import com.robin.audiolame.ui.screens.EditorScreen
import com.robin.audiolame.ui.screens.ExportSheetContent
import com.robin.audiolame.ui.screens.HomeScreen
import com.robin.audiolame.ui.screens.RecorderScreen
import com.robin.audiolame.ui.theme.AudioLameTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AudioLameTheme {
                AudioLameApp()
            }
        }
    }
}

private enum class StudioTab(val label: String) {
    HOME("工作台"),
    EDITOR("剪辑拼接"),
    RECORDER("录音 MP3"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioLameApp(vm: StudioViewModel = viewModel()) {
    val context = LocalContext.current
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val exportJobState by vm.exportJobState.collectAsStateWithLifecycle()
    val recordingState by vm.recordingState.collectAsStateWithLifecycle()

    var currentTab by remember { mutableStateOf(StudioTab.HOME) }
    var showExportSheet by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.importUris(uris)
            currentTab = StudioTab.EDITOR
        }
    }

    val bgMixPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            vm.importBackgroundMixUri(uri)
        }
    }

    val recordPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            @Suppress("MissingPermission")
            vm.startRecording()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        vm.startExport()
    }

    LaunchedEffect(uiState.statusBanner) {
        val msg = uiState.statusBanner
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("AudioLame") })
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == StudioTab.HOME,
                    onClick = { currentTab = StudioTab.HOME },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text(StudioTab.HOME.label) },
                )
                NavigationBarItem(
                    selected = currentTab == StudioTab.EDITOR,
                    onClick = { currentTab = StudioTab.EDITOR },
                    icon = { Icon(Icons.Default.ContentCut, contentDescription = null) },
                    label = { Text(StudioTab.EDITOR.label) },
                )
                NavigationBarItem(
                    selected = currentTab == StudioTab.RECORDER,
                    onClick = { currentTab = StudioTab.RECORDER },
                    icon = { Icon(Icons.Default.Mic, contentDescription = null) },
                    label = { Text(StudioTab.RECORDER.label) },
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (currentTab) {
                StudioTab.HOME -> HomeScreen(
                    uiState = uiState,
                    onPickAudio = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                    onGenerateDemo = {
                        vm.generateDemoClips()
                        currentTab = StudioTab.EDITOR
                    },
                    onOpenEditor = { currentTab = StudioTab.EDITOR },
                    onPlayExport = { vm.togglePlayExport(it) },
                    onShareExport = { item ->
                        vm.buildShareIntent(item)?.let { shareIntent ->
                            context.startActivity(Intent.createChooser(shareIntent, "分享 MP3"))
                        }
                    },
                    onDeleteExport = { vm.deleteExport(it) },
                    onEditExport = {
                        vm.importExportIntoEditor(it)
                        currentTab = StudioTab.EDITOR
                    },
                )

                StudioTab.EDITOR -> EditorScreen(
                    uiState = uiState,
                    onAddClips = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                    onPickBackgroundMix = { bgMixPickerLauncher.launch(arrayOf("audio/*")) },
                    onClearBackgroundMix = { vm.clearBackgroundMix() },
                    onMixVolumeChange = { vm.updateMixBackgroundVolume(it) },
                    onSelectClip = { vm.selectClip(it) },
                    onTrimChange = { id, start, end -> vm.updateClipTrim(id, start, end) },
                    onEffectsChange = { id, gain, fadeIn, fadeOut -> vm.updateClipEffects(id, gain, fadeIn, fadeOut) },
                    onMoveClip = { id, delta -> vm.moveClip(id, delta) },
                    onRemoveClip = { vm.removeClip(it) },
                    onTogglePreview = { vm.togglePreviewClip(it) },
                    onOpenExport = {
                        vm.resetExportState()
                        showExportSheet = true
                    },
                )

                StudioTab.RECORDER -> RecorderScreen(
                    recordingState = recordingState,
                    onStartRecord = {
                        val hasPerm = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasPerm) {
                            vm.startRecording()
                        } else {
                            recordPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onPauseRecord = { vm.pauseRecording() },
                    onResumeRecord = { vm.resumeRecording() },
                    onStopRecord = { vm.stopRecording(importToEditor = true) },
                )
            }
        }
    }

    if (showExportSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showExportSheet = false },
            sheetState = sheetState,
        ) {
            ExportSheetContent(
                uiState = uiState,
                exportJobState = exportJobState,
                onOutputNameChange = { vm.updateOutputFileName(it) },
                onConfigChange = { vm.updateExportConfig(it) },
                onStartExport = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val hasNotif = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasNotif) {
                            vm.startExport()
                        } else {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    } else {
                        vm.startExport()
                    }
                },
                onCancelExport = { vm.cancelExport() },
                onDismiss = {
                    showExportSheet = false
                    vm.resetExportState()
                },
            )
        }
    }
}
