package com.dimowner.audiorecorder.v2.app.home

import android.app.Application
import android.content.ServiceConnection
import androidx.lifecycle.ViewModelStore
import com.dimowner.audiorecorder.audio.player.PlayerContractNew
import com.dimowner.audiorecorder.util.AudioManagerHelper
import com.dimowner.audiorecorder.util.BluetoothMicState
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.data.model.AudioSource
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HomeServiceBindingTest {
    @Test fun clearingBeforeServiceCallbacksReleasesEveryAcceptedBinding() {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val app = mockk<Application>(relaxed = true)
        val connections = mutableListOf<ServiceConnection>()
        every { app.applicationContext } returns app
        every { app.bindService(any(), capture(connections), any<Int>()) } returns true
        val prefs = mockk<PrefsV2>(relaxed = true)
        every { prefs.recordedRecordId } returns -1
        every { prefs.settingAudioSource } returns AudioSource.MIC
        val audio = mockk<AudioManagerHelper>(relaxed = true)
        every { audio.bluetoothMicState } returns MutableStateFlow(BluetoothMicState())
        val store = ViewModelStore()
        try {
            val vm = HomeViewModel(mockk(relaxed = true), mockk(relaxed = true), prefs,
                com.dimowner.audiorecorder.v2.audio.PlaybackController(mockk<PlayerContractNew.Player>(relaxed = true)), audio, mockk(relaxed = true),
                dispatcher, dispatcher, app)
            store.put("home", vm)
            assertEquals(2, connections.size)
            store.clear()
            connections.forEach { connection -> verify(exactly = 1) { app.unbindService(connection) } }
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }
}
