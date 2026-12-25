package com.example.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.update.AppUpdateChecker
import com.example.ui.components.AppUpdateDialog
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ProcessingScreen
import com.example.ui.screens.ResultScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.state.AppTab
import com.example.ui.theme.VietDubAccent
import com.example.ui.theme.VietDubBg
import com.example.ui.theme.VietDubBorder
import com.example.ui.theme.VietDubCyan
import com.example.ui.theme.VietDubSelected
import com.example.ui.theme.VietDubSurface
import com.example.ui.theme.VietDubSurface2
import com.example.ui.theme.VietDubTextPrimary
import com.example.ui.theme.VietDubTextSecondary
import com.example.ui.viewmodel.VietDubViewModel

@Composable
fun VietDubApp(
    viewModel: VietDubViewModel,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    val openVerifiedGitHubUrl: (String) -> Unit = remember(context, viewModel) {
        { url ->
            if (!AppUpdateChecker.isTrustedGitHubUrl(url)) {
                viewModel.showTransientMessage("Liên kết tải không hợp lệ. Vui lòng mở trực tiếp kho GitHub chính thức.")
            } else {
                val opened = runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }.isSuccess
                if (!opened) {
                    viewModel.showTransientMessage("Không tìm thấy trình duyệt trên thiết bị để mở liên kết cập nhật.")
                }
            }
        }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    // Quay về Trang chủ khi nhấn nút Back hệ thống từ các tab phụ
    BackHandler(enabled = uiState.currentTab != AppTab.HOME) {
        viewModel.selectTab(AppTab.HOME)
    }

    // SAF mở tệp .srt / .vtt / .txt không cần xin quyền bộ nhớ
    val openSubtitleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importSubtitleFile(uri)
        }
    }

    // SAF chọn vị trí lưu tệp .srt
    val createSrtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/x-subrip")
    ) { uri ->
        if (uri != null) {
            viewModel.exportSrtToSafUri(uri)
        }
    }

    // SAF chọn video MP4 cục bộ trên máy để ghép lồng tiếng
    val openLocalVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.selectLocalVideoUri(uri)
        }
    }

    // SAF chọn vị trí lưu tệp video lồng tiếng .mp4
    val createMp4Launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("video/mp4")
    ) { uri ->
        if (uri != null) {
            viewModel.exportDubbedMp4ToSafUri(uri)
        }
    }

    // SAF chọn tệp từ điển ngoài (.txt / .tsv / .csv / .json) thay mới
    val openDictionaryReplaceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importExternalDictionaryFile(uri, append = false)
        }
    }

    // SAF chọn tệp từ điển ngoài để gộp thêm
    val openDictionaryAppendLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importExternalDictionaryFile(uri, append = true)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(VietDubBg),
    ) {
        val useNavRail = maxWidth >= 720.dp

        if (useNavRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    modifier = Modifier
                        .fillMaxHeight()
                        .statusBarsPadding(),
                    containerColor = VietDubSurface,
                ) {
                    AppTab.entries.forEach { tab ->
                        val selected = uiState.currentTab == tab
                        NavigationRailItem(
                            selected = selected,
                            onClick = { viewModel.selectTab(tab) },
                            modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
                            icon = {
                                NavTabIcon(
                                    tab = tab,
                                    selected = selected,
                                    showRunningDot = tab == AppTab.PROCESSING && uiState.processing.isRunning,
                                    showResultDot = tab == AppTab.RESULT && uiState.result.hasResult,
                                    showUpdateDot = tab == AppTab.SETTINGS && uiState.appUpdate.availableUpdate != null,
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = VietDubAccent,
                                selectedTextColor = VietDubAccent,
                                indicatorColor = VietDubSelected,
                                unselectedIconColor = VietDubTextSecondary,
                                unselectedTextColor = VietDubTextSecondary,
                            ),
                        )
                    }
                }
                VerticalDivider(color = VietDubBorder)
                Scaffold(
                    modifier = Modifier.weight(1f),
                    containerColor = VietDubBg,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { VietDubSnackbarHost(snackbarHostState) },
                ) { innerPadding ->
                    VietDubTabContent(
                        uiState = uiState,
                        viewModel = viewModel,
                        onOpenSubtitlePicker = {
                            openSubtitleLauncher.launch(arrayOf("*/*"))
                        },
                        onLaunchSafSave = { suggestedName ->
                            createSrtLauncher.launch(suggestedName)
                        },
                        onOpenLocalVideoPicker = {
                            openLocalVideoLauncher.launch(arrayOf("video/mp4", "video/*"))
                        },
                        onLaunchMp4SafSave = { suggestedName ->
                            createMp4Launcher.launch(suggestedName)
                        },
                        onPickDictionaryReplace = {
                            openDictionaryReplaceLauncher.launch(arrayOf("*/*"))
                        },
                        onPickDictionaryAppend = {
                            openDictionaryAppendLauncher.launch(arrayOf("*/*"))
                        },
                        modifier = Modifier.padding(innerPadding),
                    )
                }
            }
        } else {
            Scaffold(
                containerColor = VietDubBg,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { VietDubSnackbarHost(snackbarHostState) },
                bottomBar = {
                    Box {
                        HorizontalDivider(color = VietDubBorder)
                        NavigationBar(
                            containerColor = VietDubSurface,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets.navigationBars,
                        ) {
                            AppTab.entries.forEach { tab ->
                                val selected = uiState.currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { viewModel.selectTab(tab) },
                                    modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
                                    icon = {
                                        NavTabIcon(
                                            tab = tab,
                                            selected = selected,
                                            showRunningDot = tab == AppTab.PROCESSING && uiState.processing.isRunning,
                                            showResultDot = tab == AppTab.RESULT && uiState.result.hasResult,
                                            showUpdateDot = tab == AppTab.SETTINGS && uiState.appUpdate.availableUpdate != null,
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = VietDubAccent,
                                        selectedTextColor = VietDubAccent,
                                        indicatorColor = VietDubSelected,
                                        unselectedIconColor = VietDubTextSecondary,
                                        unselectedTextColor = VietDubTextSecondary,
                                    ),
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                VietDubTabContent(
                    uiState = uiState,
                    viewModel = viewModel,
                    onOpenSubtitlePicker = {
                        openSubtitleLauncher.launch(arrayOf("*/*"))
                    },
                    onLaunchSafSave = { suggestedName ->
                        createSrtLauncher.launch(suggestedName)
                    },
                    onOpenLocalVideoPicker = {
                        openLocalVideoLauncher.launch(arrayOf("video/mp4", "video/*"))
                    },
                    onLaunchMp4SafSave = { suggestedName ->
                        createMp4Launcher.launch(suggestedName)
                    },
                    onPickDictionaryReplace = {
                        openDictionaryReplaceLauncher.launch(arrayOf("*/*"))
                    },
                    onPickDictionaryAppend = {
                        openDictionaryAppendLauncher.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier.padding(innerPadding),
                )
            }
        }
    }

    val pendingUpdate = uiState.appUpdate.availableUpdate
    if (uiState.appUpdate.showUpdateDialog && pendingUpdate != null) {
        AppUpdateDialog(
            updateInfo = pendingUpdate,
            currentVersionLabel = uiState.appUpdate.currentVersionLabel,
            onDownloadUpdate = { url ->
                viewModel.dismissUpdateDialog()
                openVerifiedGitHubUrl(url)
            },
            onOpenGitHubRelease = { url ->
                viewModel.dismissUpdateDialog()
                openVerifiedGitHubUrl(url)
            },
            onSkipVersion = viewModel::skipAvailableUpdate,
            onDismiss = viewModel::dismissUpdateDialog,
        )
    }
}

@Composable
private fun VietDubTabContent(
    uiState: com.example.ui.state.VietDubUiState,
    viewModel: VietDubViewModel,
    onOpenSubtitlePicker: () -> Unit,
    onLaunchSafSave: (String) -> Unit,
    onOpenLocalVideoPicker: () -> Unit,
    onLaunchMp4SafSave: (String) -> Unit,
    onPickDictionaryReplace: () -> Unit,
    onPickDictionaryAppend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (uiState.currentTab) {
        AppTab.HOME -> HomeScreen(
            uiState = uiState,
            onInputTabChange = viewModel::selectInputTab,
            onUrlChange = viewModel::onUrlChanged,
            onDismissSharedBanner = viewModel::dismissSharedLinkBanner,
            onManualTranscriptChange = viewModel::onManualTranscriptChanged,
            onPickSubtitleFile = onOpenSubtitlePicker,
            onSelectSourceLang = viewModel::setSourceLang,
            onSelectTargetLang = viewModel::setTargetLang,
            onSelectTranslationMode = viewModel::setTranslationMode,
            onOpenDictionarySettings = { viewModel.selectTab(AppTab.SETTINGS) },
            onSelectVoice = viewModel::selectVoice,
            onTogglePreviewVoice = viewModel::toggleVoicePreview,
            onPreviewVoice = viewModel::previewSpecificVoice,
            onStartTranslate = viewModel::startTranslationJob,
            modifier = modifier,
        )

        AppTab.PROCESSING -> ProcessingScreen(
            processing = uiState.processing,
            hasResult = uiState.result.hasResult,
            onCancelJob = viewModel::cancelActiveJob,
            onRetryJob = viewModel::retryLastJob,
            onSwitchToManualFallback = viewModel::switchToManualFallback,
            onGoToHome = { viewModel.selectTab(AppTab.HOME) },
            onGoToResult = { viewModel.selectTab(AppTab.RESULT) },
            modifier = modifier,
        )

        AppTab.RESULT -> ResultScreen(
            result = uiState.result,
            availableVoices = uiState.availableVoices,
            isPreviewingVoice = uiState.isPreviewingVoice,
            previewingVoiceId = uiState.previewingVoiceId,
            previewErrorMessage = uiState.previewErrorMessage,
            onSearchQueryChange = viewModel::onSearchQueryChanged,
            onDisplayModeChange = viewModel::setResultDisplayMode,
            onExportModeChange = viewModel::setResultExportMode,
            onQuickSaveSrt = {
                viewModel.quickSaveSrtToDownloads(onNeedSafFallback = onLaunchSafSave)
            },
            onSaveSrtWithSaf = {
                onLaunchSafSave(viewModel.getSuggestedExportFileName())
            },
            onAddCharacter = viewModel::addCharacterRole,
            onRemoveCharacter = viewModel::removeCharacterRole,
            onSelectCharacterVoice = viewModel::setCharacterVoice,
            onCycleCueSpeaker = viewModel::cycleCueSpeaker,
            onAutoSplitRoles = viewModel::autoSplitDialogueAlternating,
            onUnifySingleRole = viewModel::unifyToSingleCharacter,
            onPreviewVoice = viewModel::previewSpecificVoice,
            onOriginalVolumeChange = viewModel::setOriginalAudioVolume,
            onDubbedVolumeChange = viewModel::setDubbedAudioVolume,
            onDuckingReleaseMsChange = viewModel::setDuckingReleaseMs,
            onDubbedSpeechSpeedChange = viewModel::setDubbedSpeechSpeed,
            onAutoFitSpeechSpeedChange = viewModel::setAutoFitSpeechSpeed,
            onPickLocalVideo = onOpenLocalVideoPicker,
            onClearLocalVideo = viewModel::clearLocalVideoUri,
            onDubbingOutputModeChange = viewModel::setDubbingOutputMode,
            onStartLiveDub = viewModel::startLiveDubSession,
            onLiveAutoPauseChange = viewModel::setLiveAutoPauseAfterCue,
            onLiveSkipAmbientChange = viewModel::setLiveSkipAmbientCues,
            onCancelLiveDubPrep = viewModel::cancelLiveDubPreparation,
            onCloseLiveDub = viewModel::closeLiveDubPlayer,
            onSwitchLiveToExportMp4 = viewModel::switchLiveToExportMp4,
            onLivePlaybackError = viewModel::onLiveVideoPlaybackError,
            onStartDubbingMp4 = {
                viewModel.startDubbingMp4Export(onNeedSafFallback = onLaunchMp4SafSave)
            },
            onCancelDubbingMp4 = viewModel::cancelDubbingMp4Export,
            onGoToHome = { viewModel.selectTab(AppTab.HOME) },
            modifier = modifier,
        )

        AppTab.SETTINGS -> SettingsScreen(
            uiState = uiState,
            onSetDefaultExportMode = viewModel::setDefaultExportMode,
            onSetDefaultDubbingOutputMode = viewModel::setDefaultDubbingOutputMode,
            onSetPreferYoutubeDlForYouTube = viewModel::setPreferYoutubeDlForYouTube,
            onSetTranslationMode = viewModel::setTranslationMode,
            onToggleTranslationEngine = viewModel::setTranslationEngineEnabled,
            onSetUseDictionaryBeforeApi = viewModel::setUseDictionaryBeforeApi,
            onSaveCustomLibreUrl = viewModel::setCustomLibreTranslateUrl,
            onDownloadOfflineGoogleModels = viewModel::downloadOfflineGoogleModelsForCurrentPair,
            onDeleteOfflineGoogleModel = viewModel::deleteOfflineGoogleModel,
            onDownloadOnlineDictionaryPack = { pack -> viewModel.downloadOnlineDictionaryPack(pack, append = true) },
            onRestoreBuiltinDictionary = viewModel::restoreBuiltinDictionary,
            onPickDictionaryFileReplace = onPickDictionaryReplace,
            onPickDictionaryFileAppend = onPickDictionaryAppend,
            onImportDictionaryText = viewModel::importExternalDictionaryText,
            onClearDictionary = viewModel::clearExternalDictionary,
            onTogglePreviewVoice = viewModel::toggleVoicePreview,
            onSetAutoCheckUpdates = viewModel::setAutoCheckUpdates,
            onCheckForUpdatesNow = { viewModel.checkForUpdates(userInitiated = true) },
            onOpenAvailableUpdate = viewModel::openUpdateDialog,
            modifier = modifier,
        )
    }
}

@Composable
private fun NavTabIcon(
    tab: AppTab,
    selected: Boolean,
    showRunningDot: Boolean,
    showResultDot: Boolean,
    showUpdateDot: Boolean,
) {
    val icon: ImageVector = when (tab) {
        AppTab.HOME -> if (selected) Icons.Filled.Home else Icons.Outlined.Home
        AppTab.PROCESSING -> if (selected) Icons.Filled.HourglassTop else Icons.Outlined.HourglassTop
        AppTab.RESULT -> if (selected) Icons.Filled.Subtitles else Icons.Outlined.Subtitles
        AppTab.SETTINGS -> if (selected) Icons.Filled.Settings else Icons.Outlined.Settings
    }

    if (showRunningDot || showResultDot || showUpdateDot) {
        BadgedBox(
            badge = {
                Badge(
                    containerColor = if (showRunningDot) VietDubCyan else VietDubAccent,
                )
            }
        ) {
            Icon(imageVector = icon, contentDescription = tab.label)
        }
    } else {
        Icon(imageVector = icon, contentDescription = tab.label)
    }
}

@Composable
private fun VietDubSnackbarHost(snackbarHostState: SnackbarHostState) {
    SnackbarHost(hostState = snackbarHostState) { data ->
        Snackbar(
            snackbarData = data,
            containerColor = VietDubSurface2,
            contentColor = VietDubTextPrimary,
            actionColor = VietDubAccent,
        )
    }
}
