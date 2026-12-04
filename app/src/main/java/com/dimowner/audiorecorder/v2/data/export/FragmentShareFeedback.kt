package com.dimowner.audiorecorder.v2.data.export

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.*
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.audio.AudioExportService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class FragmentShareViewModel @Inject constructor(application: Application, val sharing: FragmentSharing) : AndroidViewModel(application)

@Composable
fun FragmentShareFeedback() {
    if (LocalInspectionMode.current) return
    val vm: FragmentShareViewModel = hiltViewModel()
    val state by vm.sharing.state.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val chooserTitle = stringResource(R.string.share)
    LaunchedEffect(state.token, state.intent, lifecycle, chooserTitle) {
        val token = state.token
        if (lifecycle == Lifecycle.State.RESUMED && state.intent != null) {
            vm.sharing.take(token)?.intent?.let {
                try {
                    context.startActivity(Intent.createChooser(it, chooserTitle))
                    vm.sharing.delivered(token)
                } catch (failure: Exception) { vm.sharing.deliveryFailed(token) }
            }
        }
    }
    if (state.busy) AlertDialog(onDismissRequest = {},
        text = { Text(stringResource(R.string.fragment_preparing)) },
        confirmButton = { TextButton(onClick = { vm.sharing.cancelPending() }) {
            Text(stringResource(R.string.btn_cancel))
        } })
    if (state.error.isNotEmpty()) AlertDialog(onDismissRequest = { vm.sharing.take(state.token) },
        text = { Text(state.error) }, confirmButton = { TextButton(onClick = { vm.sharing.take(state.token) }) {
            Text(stringResource(R.string.library_done))
        } })
}
