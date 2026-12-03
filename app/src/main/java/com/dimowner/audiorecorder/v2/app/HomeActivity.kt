/*
 * Copyright 2024 Dmytro Ponomarenko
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

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.dimowner.audiorecorder.v2.app.home.HomeViewModel
import com.dimowner.audiorecorder.v2.data.PrefsV2
import com.dimowner.audiorecorder.v2.navigation.RecorderNavigationGraph
import com.dimowner.audiorecorder.v2.theme.AppTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class HomeActivity: ComponentActivity() {

    private val viewModel: HomeViewModel by viewModels()
    private val launchRequests: AppLaunchViewModel by viewModels()

    @Inject
    lateinit var prefs: PrefsV2

    @Inject lateinit var library: com.dimowner.audiorecorder.v2.library.LibraryRepository
    @Inject lateinit var transcription: com.dimowner.audiorecorder.v2.transcription.TranscriptionRepository

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Permission result handled — no action needed */ }

    // The permission dialog is requested only once per activity instance. Re-entering the home
    // destination (back navigation) re-triggers the check, and launching a second request while
    // the first dialog is up makes the system fail to start the dialog activity.
    private var notificationPermissionRequested = false

    // Set when the check happens while the activity is not resumed, so it can be retried later.
    private var notificationPermissionCheckPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        installSplashScreen()
        if (savedInstanceState == null) {
            receiveAudio(intent)
            launchRequests.accept(intent)
        }
        setContent {
            val isDark by prefs.isDarkThemeFlow.collectAsStateWithLifecycle()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val isDynamic by prefs.isDynamicThemeFlow.collectAsStateWithLifecycle()
                AppTheme(
                    dynamicColors = isDynamic,
                    darkTheme = isDark
                ) { RecorderApp(lifecycleScope) }
            } else {
                AppTheme(darkTheme = isDark) { RecorderApp(lifecycleScope) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveAudio(intent)
        launchRequests.accept(intent)
    }

    @Suppress("DEPRECATION")
    private fun receiveAudio(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE)
            intent.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM).orEmpty()
        else listOfNotNull(intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
        val uris = streams.ifEmpty {
            val clips = intent.clipData
            (0 until (clips?.itemCount ?: 0)).mapNotNull { clips?.getItemAt(it)?.uri }
        }.filter { it.scheme == "content" }.distinct()
        if (uris.isEmpty()) return
        try {
            com.dimowner.audiorecorder.v2.library.AudioImportService.request(this, ArrayList(uris))
        } catch (error: RuntimeException) {
            timber.log.Timber.w(error)
            android.widget.Toast.makeText(this, com.dimowner.audiorecorder.R.string.import_failed, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    @Composable
    fun RecorderApp(
        coroutineScope: CoroutineScope
    ) {
        RecorderNavigationGraph(
            coroutineScope,
            viewModel,
            isFirstRun = prefs.isFirstRun,
            onCheckNotificationPermission = { checkNotificationPermission() },
            launchRequests = launchRequests
        )
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch(Dispatchers.IO) {
            library.recoverEdits()
            if (transcription.hasPending()) com.dimowner.audiorecorder.v2.transcription.TranscriptionService.request(this@HomeActivity)
        }
        if (library.hasRoots) com.dimowner.audiorecorder.v2.library.LibraryService.request(this)
        if (notificationPermissionCheckPending) {
            notificationPermissionCheckPending = false
            checkNotificationPermission()
        }
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (notificationPermissionRequested) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (isFinishing || isDestroyed) return
        // The check is triggered from a composition, which may run before the activity is resumed
        // or after it went to the background. Starting the permission dialog from a non-resumed
        // activity is rejected by the system, so postpone it until the next onResume().
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            notificationPermissionCheckPending = true
            return
        }
        notificationPermissionRequested = true
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)

    }
}
