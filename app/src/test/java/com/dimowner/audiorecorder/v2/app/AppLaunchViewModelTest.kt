package com.dimowner.audiorecorder.v2.app

import android.app.Application
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.dimowner.audiorecorder.v2.audio.RecordingOwnership
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.PrefsV2Impl
import com.dimowner.audiorecorder.v2.data.model.AudioSource
import com.dimowner.audiorecorder.v2.navigation.Routes
import io.mockk.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AppLaunchViewModelTest {
    private fun prefs(enabled: Boolean = true, firstRun: Boolean = false) = mockk<PrefsV2>(relaxed = true) {
        every { isFirstRun } returns firstRun
        every { startRecordingOnLaunch } returns enabled
        every { settingAudioSource } returns AudioSource.MIC
    }
    private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    @Test fun ordinaryLaunchLeavesRecordingDisabledByDefaultAndPersistsThePreference() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = PrefsV2Impl(app)
        assertFalse(prefs.startRecordingOnLaunch)
        prefs.startRecordingOnLaunch = true
        assertTrue(PrefsV2Impl(app).startRecordingOnLaunch)
        prefs.resetRecordingSettings()
        assertFalse(PrefsV2Impl(app).startRecordingOnLaunch)
    }
    @Test fun enabledLauncherRequestsHomeAndOneRecording() {
        val vm = AppLaunchViewModel(SavedStateHandle(), prefs(), RecordingOwnership())
        vm.accept(launcher())
        val request = vm.state.value
        assertEquals(Routes.HOME_SCREEN, request.destination)
        assertTrue(request.record)
        assertFalse(request.navigationHandled)
        vm.navigationHandled(request.id)
        vm.recordingHandled(request.id)
        assertTrue(vm.state.value.navigationHandled)
        assertFalse(vm.state.value.record)
    }
    @Test fun disabledPreferenceAndFirstRunDoNotRequestRecording() {
        for (prefs in listOf(prefs(enabled = false), prefs(firstRun = true))) {
            val vm = AppLaunchViewModel(SavedStateHandle(), prefs, RecordingOwnership())
            vm.accept(launcher())
            assertEquals(0L, vm.state.value.id)
        }
    }
    @Test fun notificationsAndIncomingSharesNeverAutoRecord() {
        for (action in listOf(AppLaunchViewModel.SHOW_QUEUE, AppLaunchViewModel.SHOW_PLAYER,
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            val vm = AppLaunchViewModel(SavedStateHandle(), prefs(), RecordingOwnership())
            vm.accept(Intent(action))
            assertFalse(vm.state.value.record)
            if (action == AppLaunchViewModel.SHOW_QUEUE) assertEquals(Routes.RECORDS_SCREEN, vm.state.value.destination)
        }
    }
    @Test fun recreationRetainsConsumptionAndLateAcknowledgmentsCannotConsumeANewLaunch() {
        val saved = SavedStateHandle()
        val prefs = prefs()
        val vm = AppLaunchViewModel(saved, prefs, RecordingOwnership())
        vm.accept(launcher())
        val first = vm.state.value.id
        vm.navigationHandled(first); vm.recordingHandled(first)
        val restored = AppLaunchViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }), prefs, RecordingOwnership())
        assertFalse(restored.state.value.record)
        assertTrue(restored.state.value.navigationHandled)
        restored.accept(launcher())
        restored.recordingHandled(first); restored.navigationHandled(first)
        assertTrue(restored.state.value.record)
        assertFalse(restored.state.value.navigationHandled)
    }
    @Test fun anExistingRecordingDoesNotReceiveAnotherStartRequest() {
        val ownership = RecordingOwnership()
        val owner = Any(); ownership.begin(owner)
        val vm = AppLaunchViewModel(SavedStateHandle(), prefs(), ownership)
        vm.accept(launcher())
        assertFalse(vm.state.value.record)
        ownership.end(owner)
    }
    @Test fun launchCapturesTheSelectedSystemAudioSourceForThePermissionFlow() {
        val prefs = prefs()
        every { prefs.settingAudioSource } returns AudioSource.SYSTEM_AUDIO
        val vm = AppLaunchViewModel(SavedStateHandle(), prefs, RecordingOwnership())
        vm.accept(launcher())
        assertTrue(vm.state.value.systemAudio)
    }
}
