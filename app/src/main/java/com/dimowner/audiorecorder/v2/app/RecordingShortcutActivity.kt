/*
 * Copyright 2021 Dmytro Ponomarenko
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.dimowner.audiorecorder.v2.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.exception.CantCreateFileException
import com.dimowner.audiorecorder.exception.ErrorParser
import com.dimowner.audiorecorder.util.AndroidUtils
import com.dimowner.audiorecorder.v2.audio.AudioRecordingService
import com.dimowner.audiorecorder.v2.data.model.isSystemAudioCaptureSupported
import com.dimowner.audiorecorder.v2.di.RecordingSettingsEntryPoint
import dagger.hilt.android.EntryPointAccessors
import timber.log.Timber

const val REQ_CODE_RECORD_AUDIO = 303
const val REQ_CODE_WRITE_EXTERNAL_STORAGE = 404
private const val REQ_CODE_MEDIA_PROJECTION = 505

@dagger.hilt.android.AndroidEntryPoint
class RecordingShortcutActivity : androidx.activity.ComponentActivity() {

    @javax.inject.Inject lateinit var prefs: com.dimowner.audiorecorder.v2.data.PrefsV2

    private var recordingRequested = false

    // Consent for capturing system audio, collected here because only an Activity can raise the
    // dialog and this is the widget/shortcut entry point into recording.
    private var projectionRequested = false
    private var projectionDenied = false
    private var projectionResultCode = RESULT_CANCELED
    private var projectionData: Intent? = null

    /**
     * The service is started here and not in [onCreate] on purpose. While the activity is being
     * created the process may still be in a background state, and starting a service then fails
     * with BackgroundServiceStartNotAllowedException. By the time the activity is resumed the
     * process is in the foreground and the start is allowed.
     */
    override fun onResume() {
        super.onResume()
        if (recordingRequested) return
        if (!checkRecordPermission2()) return
        if (projectionDenied) {
            finishWithProjectionDenied()
            return
        }
        // The consent dialog returns through onActivityResult, which runs before this method is
        // called again; the recording starts on that second pass.
        if (projectionData == null && needsSystemAudioConsent()) {
            if (!projectionRequested) {
                projectionRequested = true
                requestMediaProjectionConsent()
            }
            return
        }
        recordingRequested = true
        startRecordingService()
        finish()
    }

    /** Whether the next V2 recording captures system audio and therefore needs consent. */
    private fun needsSystemAudioConsent(): Boolean {
        return prefs.settingAudioSource.isSystemAudio && isSystemAudioCaptureSupported()
    }

    /**
     * Raises the system-audio consent dialog. A failure here is treated as a denial rather than
     * silently recording the microphone, which is not what the user selected. It is handled on
     * the spot: no dialog was shown, so no further onResume() would come to pick up the flag and
     * the transparent activity would stay open.
     */
    private fun requestMediaProjectionConsent() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (manager == null) {
            Timber.e("MediaProjectionManager is unavailable")
            finishWithProjectionDenied()
            return
        }
        try {
            startActivityForResult(manager.createScreenCaptureIntent(), REQ_CODE_MEDIA_PROJECTION)
        } catch (e: ActivityNotFoundException) {
            Timber.e(e, "No activity handles the screen capture request")
            finishWithProjectionDenied()
        }
    }

    private fun finishWithProjectionDenied() {
        projectionDenied = true
        Toast.makeText(
            applicationContext, R.string.msg_permission_system_audio_denied, Toast.LENGTH_LONG
        ).show()
        finish()
    }

    @Deprecated("Kept because this Activity is not a ComponentActivity and has no result registry")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CODE_MEDIA_PROJECTION) return
        // Recording is started from onResume(), which runs right after this callback.
        if (resultCode == RESULT_OK && data != null) {
            projectionResultCode = resultCode
            projectionData = data
        } else {
            projectionDenied = true
        }
    }

    private fun startRecordingService() {
        try {
            startRecordingServiceV2()
        } catch (e: IllegalStateException) {
            //BackgroundServiceStartNotAllowedException and ForegroundServiceStartNotAllowedException.
            Timber.e(e)
            Toast.makeText(
                applicationContext, R.string.error_failed_to_start_recording, Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun startRecordingServiceV2() {
        AudioRecordingService.startServiceForeground(
            applicationContext, projectionResultCode, projectionData
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        //Recording itself is started from onResume(), which runs right after this callback.
        if (grantResults.isEmpty()) {
            //The request was cancelled, otherwise onResume() would ask for the permission again.
            finish()
            return
        }
        when (requestCode) {
            //Without the record permission there is nothing to continue with.
            REQ_CODE_RECORD_AUDIO -> {
                if (grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                    finish()
                }
            }

        }
    }

    private fun checkRecordPermission2(): Boolean {
        run {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                    arrayOf(Manifest.permission.RECORD_AUDIO),
                    REQ_CODE_RECORD_AUDIO
                )
                return false
            }
        }
        return true
    }

}
