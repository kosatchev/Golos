package com.dimowner.audiorecorder.v2.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.audio.AudioExportService

/** Retains the submitted IDs while Android 8–9 asks for access to public Downloads. */
class ExportPermissionActivity : ComponentActivity() {
    private var submitted = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) export() else {
            Toast.makeText(this, R.string.error_permission_denied, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        submitted = savedInstanceState?.getBoolean(SUBMITTED) ?: false
        if (submitted || intent.getLongArrayExtra(AudioExportService.IDS)?.isNotEmpty() != true) {
            finish()
        } else if (!requiresPermission(this)) {
            export()
        } else if (savedInstanceState == null) {
            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(SUBMITTED, submitted)
        super.onSaveInstanceState(outState)
    }

    private fun export() {
        if (submitted) return
        submitted = true
        try {
            AudioExportService.request(this, ArrayList((intent.getLongArrayExtra(AudioExportService.IDS) ?: longArrayOf()).toList()))
        } catch (failure: RuntimeException) {
            timber.log.Timber.w(failure, "Export start refused")
            Toast.makeText(this, R.string.library_error, Toast.LENGTH_LONG).show()
        } finally { finish() }
    }

    companion object {
        private const val SUBMITTED = "export.submitted"
        fun requiresPermission(context: Context): Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
    }
}
