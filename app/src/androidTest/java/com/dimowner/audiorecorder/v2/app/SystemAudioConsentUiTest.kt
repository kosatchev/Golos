package com.dimowner.audiorecorder.v2.app

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.home.*
import com.dimowner.audiorecorder.v2.theme.AppTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class SystemAudioConsentUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun unavailableProjectionNeverSubstitutesAMicrophoneRecording() {
        val context = object : ContextWrapper(compose.activity) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.MEDIA_PROJECTION_SERVICE) null else super.getSystemService(name)
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                if (permission == Manifest.permission.RECORD_AUDIO) PackageManager.PERMISSION_GRANTED else super.checkPermission(permission, pid, uid)
            override fun checkSelfPermission(permission: String): Int =
                if (permission == Manifest.permission.RECORD_AUDIO) PackageManager.PERMISSION_GRANTED else super.checkSelfPermission(permission)
        }
        val actions = mutableListOf<HomeScreenAction>()
        val events = MutableSharedFlow<HomeScreenEvent?>()
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AppTheme(darkTheme = false) { HomeScreen({}, {}, {}, {},
                    HomeScreenState(isSystemAudioRecordingSelected = true), events, { actions += it }) }
            }
        }
        compose.onNodeWithText(context.getString(R.string.button_record)).performClick()
        compose.onNodeWithText(context.getString(R.string.msg_permission_system_audio_denied)).assertExists()
        compose.runOnIdle { assertFalse(actions.any { it is HomeScreenAction.OnStartRecordingClick }) }
    }
}
