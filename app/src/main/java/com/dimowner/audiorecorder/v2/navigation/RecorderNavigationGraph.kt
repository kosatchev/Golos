package com.dimowner.audiorecorder.v2.navigation

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.dimowner.audiorecorder.v2.app.deleted.DeletedRecordsScreen
import com.dimowner.audiorecorder.v2.app.deleted.DeletedRecordsViewModel
import com.dimowner.audiorecorder.v2.app.home.HomeRoute
import com.dimowner.audiorecorder.v2.app.home.toPlayerUiState
import com.dimowner.audiorecorder.v2.app.home.HomePresentation
import com.dimowner.audiorecorder.v2.app.isDescriptionFileWriteSupported
import com.dimowner.audiorecorder.v2.app.info.RecordInfoState
import com.dimowner.audiorecorder.v2.app.info.RecordInfoScreen
import com.dimowner.audiorecorder.v2.app.info.RecordInfoViewModel
import com.dimowner.audiorecorder.v2.app.lostrecords.LostRecordsScreen
import com.dimowner.audiorecorder.v2.app.nameformat.NameFormatConstructorAction
import com.dimowner.audiorecorder.v2.app.nameformat.NameFormatConstructorScreen
import com.dimowner.audiorecorder.v2.app.nameformat.NameFormatConstructorViewModel
import com.dimowner.audiorecorder.v2.app.lostrecords.LostRecordsViewModel
import com.dimowner.audiorecorder.v2.app.records.RecordsRoute
import com.dimowner.audiorecorder.v2.app.records.RecordsViewModel
import com.dimowner.audiorecorder.v2.app.settings.SettingsScreen
import com.dimowner.audiorecorder.v2.app.settings.SettingsScreenAction
import com.dimowner.audiorecorder.v2.app.settings.SettingsViewModel
import com.dimowner.audiorecorder.v2.app.settings.WelcomeSetupSettingsScreen
import com.dimowner.audiorecorder.v2.app.welcome.WelcomeScreen
import com.dimowner.audiorecorder.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import androidx.lifecycle.withResumed
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dimowner.audiorecorder.v2.app.AppLaunchViewModel
import com.dimowner.audiorecorder.v2.app.AppLaunchRequest
import com.dimowner.audiorecorder.v2.app.home.HomeScreenAction

private const val ANIMATION_DURATION = 120

/**
 * A screen is only allowed to drive navigation while its own entry is RESUMED.
 *
 * An entry drops below RESUMED as soon as it starts animating away — including the moment a
 * predictive back gesture grabs it. Gating on that state stops a screen from popping or
 * navigating twice, and stops a tap on the toolbar back arrow from tearing down an entry that a
 * back gesture is already transitioning, which leaves NavHost holding an entry that is no longer
 * in the back stack ("Cannot transition entry that is not in the back stack").
 */
private fun NavBackStackEntry.isResumed() = lifecycle.currentState == Lifecycle.State.RESUMED

private fun NavController.navigateFrom(
    from: NavBackStackEntry,
    route: String,
    builder: NavOptionsBuilder.() -> Unit = {},
) {
    if (from.isResumed()) navigate(route, builder)
}

private fun NavController.popBackStackFrom(from: NavBackStackEntry) {
    if (from.isResumed()) popBackStack()
}

@Composable
fun RecorderNavigationGraph(
    coroutineScope: CoroutineScope,
    homeViewModel: HomePresentation,
    isFirstRun: Boolean,
    onCheckNotificationPermission: () -> Unit = {},
    screens: RecorderScreens = androidx.compose.runtime.remember { RecorderScreens() },
    launchRequests: AppLaunchViewModel? = null,
) {
    val navController = rememberNavController()
    val launch = launchRequests?.state?.collectAsStateWithLifecycle()?.value ?: AppLaunchRequest()
    LaunchedEffect(launch.id, launch.navigationHandled) {
        if (launch.id == 0L || launch.navigationHandled) return@LaunchedEffect
        val origin = navController.currentBackStackEntryFlow.first()
        origin.lifecycle.withResumed {
            if (origin.destination.route != launch.destination) navController.navigateFrom(origin, launch.destination) {
                launchSingleTop = true
            }
            launchRequests?.navigationHandled(launch.id)
        }
    }
    val playerTranscript = androidx.compose.runtime.saveable.rememberSaveable {
        androidx.compose.runtime.mutableStateOf<android.os.Bundle?>(null)
    }
    NavHost(
        navController = navController,
        startDestination = if (isFirstRun) Routes.WELCOME_SCREEN else Routes.HOME_SCREEN,
        enterTransition = { enterTransition(this) },
        exitTransition = { exitTransition(this) },
        popEnterTransition = { popEnterTransition(this) },
        popExitTransition = { popExitTransition(this) }
    ) {
        composable(Routes.HOME_SCREEN) { entry ->
            LaunchedEffect(Unit) {
                onCheckNotificationPermission()
            }
            screens.Home(
                initialTranscriptInteraction = com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot.fromBundle(
                    playerTranscript.value?.takeIf { it.getLong("recordId", -1) == homeViewModel.state.value.recordId }),
                onTranscriptState = { id, text -> playerTranscript.value = text.toBundle().apply { putLong("recordId", id) } },
                showRecordsScreen = { navController.navigateFrom(entry, Routes.RECORDS_SCREEN) },
                showSettingsScreen = { navController.navigateFrom(entry, Routes.SETTINGS_SCREEN) },
                showRecordInfoScreen = { id ->
                    navController.navigateFrom(entry, Routes.info(id))
                },
                showLostRecordsScreen = { lostRecord ->
                    navController.navigateFrom(entry, Routes.lost(listOf(lostRecord.id)))
                },
                uiState = homeViewModel.state.value.copy(launchRecordingRequest = launch.takeIf { it.record }),
                event = homeViewModel.event,
                onAction = { action ->
                    when (action) {
                        is HomeScreenAction.ConsumeLaunchRecording -> launchRequests?.recordingHandled(action.requestId)
                        HomeScreenAction.OnStartHomeScreen -> {
                            if (launch.navigationHandled || launch.destination != Routes.RECORDS_SCREEN)
                                homeViewModel.onAction(HomeScreenAction.EnterSinglePlayback)
                            homeViewModel.onAction(action)
                        }
                        else -> homeViewModel.onAction(action)
                    }
                },
                showAudioEditorScreen = { session ->
                    if (entry.isResumed()) {
                        homeViewModel.onAction(com.dimowner.audiorecorder.v2.app.home.HomeScreenAction.OnStopClick)
                        navController.navigateFrom(entry,
                            Routes.editor(session))
                        navController.currentBackStackEntry?.savedStateHandle?.set(
                            com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession.KEY, session.toBundle())
                    }
                },
            )
        }
        composable("${Routes.AUDIO_EDITOR_SCREEN}?path={path}&position={position}&recordId={recordId}", arguments = listOf(
            navArgument("path") { type = NavType.StringType },
            navArgument("position") { type = NavType.LongType; defaultValue = 0L },
            navArgument("recordId") { type = NavType.LongType; defaultValue = -1L },
        )) { entry ->
            screens.Editor(
                onSettings = { navController.navigateFrom(entry, Routes.SETTINGS_SCREEN) },
                initialSession = com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession.fromBundle(
                    entry.savedStateHandle.get<android.os.Bundle>(com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession.KEY)),
                onBack = { position ->
                    if (entry.isResumed()) {
                        if (navController.previousBackStackEntry?.destination?.route == Routes.HOME_SCREEN ||
                            homeViewModel.state.value.recordPath == entry.arguments?.getString("path")) {
                            homeViewModel.onAction(com.dimowner.audiorecorder.v2.app.home.HomeScreenAction.SeekToTime(position))
                        }
                        navController.popBackStackFrom(entry)
                    }
                },
                onSaved = {
                    if (entry.isResumed()) {
                        homeViewModel.onAction(com.dimowner.audiorecorder.v2.app.home.HomeScreenAction.ReloadEditedRecord)
                        navController.popBackStackFrom(entry)
                    }
                },
            )
        }
        composable(Routes.RECORDS_SCREEN) { entry ->
            screens.Records(
                onPopBackStack = {
                    navController.popBackStackFrom(entry)
                },
                showRecordInfoScreen = { id ->
                    navController.navigateFrom(entry, Routes.info(id))
                }, showDeletedRecordsScreen = {
                    navController.navigateFrom(entry, Routes.DELETED_RECORDS_SCREEN)
                }, showLostRecordsScreen = { lostRecords ->
                    navController.navigateFrom(entry, Routes.lost(lostRecords.map { it.id }))
                },
                playerState = homeViewModel.state.value.toPlayerUiState(),
                onPlayerAction = { homeViewModel.onPlaybackAction(it) },
                showAudioEditorScreen = { recordId, path, position, duration ->
                    if (entry.isResumed()) {
                        val player = homeViewModel.state.value
                        val sameRecord = player.recordId == recordId
                        val bounds = player.playbackInterval?.takeIf { sameRecord }
                        val text = com.dimowner.audiorecorder.v2.transcription.TranscriptInteractionSnapshot.fromBundle(
                            playerTranscript.value?.takeIf { sameRecord && it.getLong("recordId", -1) == recordId })
                        val session = com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession(recordId, path, duration, position,
                            bounds?.a, bounds?.b, bounds?.repeat == true, if (sameRecord) player.playbackZoom else 0f,
                            if (sameRecord) player.playbackSpeed else com.dimowner.audiorecorder.v2.data.model.PlaybackSpeed.NORMAL, text)
                        homeViewModel.onAction(com.dimowner.audiorecorder.v2.app.home.HomeScreenAction.OnStopClick)
                        navController.navigateFrom(entry,
                            Routes.editor(session))
                        navController.currentBackStackEntry?.savedStateHandle?.set(
                            com.dimowner.audiorecorder.v2.app.editor.PlayerEditorSession.KEY, session.toBundle())
                    }
                },
            )
        }
        composable(Routes.DELETED_RECORDS_SCREEN) { entry ->
            val deletedViewModel: DeletedRecordsViewModel = hiltViewModel()
            DeletedRecordsScreen(onPopBackStack = {
                    navController.popBackStackFrom(entry)
                },
                showRecordInfoScreen = { id ->
                    navController.navigateFrom(entry, Routes.info(id))
                }, uiState = deletedViewModel.state.value,
                event = deletedViewModel.event,
                onAction = { deletedViewModel.onAction(it) }
            )
        }
        composable(
            "${Routes.LOST_RECORDS_SCREEN}/{${Routes.LOST_RECORD_IDS}}",
            arguments = listOf(
                navArgument(Routes.LOST_RECORD_IDS) {
                    type = NavType.StringType
                }
            )
        ) { backStackEntry ->
            val lostRecordsViewModel: LostRecordsViewModel = hiltViewModel()
            val idsString = backStackEntry.arguments?.getString(Routes.LOST_RECORD_IDS) ?: ""
            LaunchedEffect(idsString) { lostRecordsViewModel.loadRecordsByIds(idsString) }
            LostRecordsScreen(
                onPopBackStack = {
                    navController.popBackStackFrom(backStackEntry)
                },
                showRecordInfoScreen = { id ->
                    navController.navigateFrom(backStackEntry, Routes.info(id))
                },
                uiState = lostRecordsViewModel.state.value,
                event = lostRecordsViewModel.event.collectAsStateWithLifecycle(null).value,
                onAction = { lostRecordsViewModel.onAction(it) }
            )
        }
        composable(Routes.SETTINGS_SCREEN) { entry ->
            val settingsViewModel: SettingsViewModel = hiltViewModel()
            SettingsScreen(onPopBackStack = {
                    navController.popBackStackFrom(entry)
                }, showDeletedRecordsScreen = {
                    navController.navigateFrom(entry, Routes.DELETED_RECORDS_SCREEN)
                }, showNameFormatConstructorScreen = {
                    navController.navigateFrom(entry, Routes.NAME_FORMAT_CONSTRUCTOR_SCREEN)
                }, storageSettings = { com.dimowner.audiorecorder.v2.library.LibraryStorageSettings() },
                uiState = settingsViewModel.state.value,
                onAction = {
                    settingsViewModel.onAction(it)
                }
            )
        }
        composable(Routes.NAME_FORMAT_CONSTRUCTOR_SCREEN) { entry ->
            val nameFormatViewModel: NameFormatConstructorViewModel = hiltViewModel()
            LaunchedEffect(Unit) {
                nameFormatViewModel.onAction(NameFormatConstructorAction.InitScreen)
            }
            NameFormatConstructorScreen(
                onPopBackStack = { navController.popBackStackFrom(entry) },
                uiState = nameFormatViewModel.state.value,
                onAction = { nameFormatViewModel.onAction(it) },
            )
        }
        composable(Routes.WELCOME_SCREEN) { entry ->
            WelcomeScreen(onGetStarted = {
                navController.navigateFrom(entry, Routes.WELCOME_SETUP_SETTINGS_SCREEN)
            })
        }
        composable(Routes.WELCOME_SETUP_SETTINGS_SCREEN) { entry ->
            val settingsViewModel: SettingsViewModel = hiltViewModel()
            WelcomeSetupSettingsScreen(onPopBackStack = {
                    navController.popBackStackFrom(entry)
                }, onApplySettings = {
                    navController.navigateFrom(entry, Routes.HOME_SCREEN) {
                        popUpTo(0)
                    }
                }, showNameFormatConstructorScreen = {
                    navController.navigateFrom(entry, Routes.NAME_FORMAT_CONSTRUCTOR_SCREEN)
                }, storageSettings = { com.dimowner.audiorecorder.v2.library.LibraryStorageSettings() },
                uiState = settingsViewModel.state.value,
                    onAction = { settingsViewModel.onAction(it) }
            )
        }
        composable(
            "${Routes.RECORD_INFO_SCREEN}/{${Routes.RECORD_ID}}",
            arguments = listOf(
                navArgument(Routes.RECORD_ID) {
                    type = NavType.LongType
                }
            ),
        ) { entry ->
            com.dimowner.audiorecorder.v2.app.info.RecordInfoRoute(
                entry.arguments?.getLong(Routes.RECORD_ID) ?: -1L,
                onBack = { navController.popBackStackFrom(entry) })
        }
    }
}

private fun enterTransition(scope: AnimatedContentTransitionScope<NavBackStackEntry>): EnterTransition {
    return scope.slideIntoContainer(
        animationSpec = tween(ANIMATION_DURATION, easing = EaseIn),
        towards = AnimatedContentTransitionScope.SlideDirection.Start
    )
}

private fun exitTransition(scope: AnimatedContentTransitionScope<NavBackStackEntry>): ExitTransition {
    return scope.slideOutOfContainer(
        animationSpec = tween(ANIMATION_DURATION, easing = EaseIn),
        towards = AnimatedContentTransitionScope.SlideDirection.Start
    )
}

private fun popEnterTransition(scope: AnimatedContentTransitionScope<NavBackStackEntry>): EnterTransition {
    return scope.slideIntoContainer(
        animationSpec = tween(ANIMATION_DURATION, easing = EaseOut),
        towards = AnimatedContentTransitionScope.SlideDirection.End
    )
}

private fun popExitTransition(scope: AnimatedContentTransitionScope<NavBackStackEntry>): ExitTransition {
    return scope.slideOutOfContainer(
        animationSpec = tween(ANIMATION_DURATION, easing = EaseOut),
        towards = AnimatedContentTransitionScope.SlideDirection.End
    )
}
