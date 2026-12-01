package com.dimowner.audiorecorder.v2.app.info

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import android.widget.Toast
import com.dimowner.audiorecorder.R
import com.dimowner.audiorecorder.v2.app.isDescriptionFileWriteSupported

@Composable
internal fun RecordInfoRoute(id: Long, onBack: () -> Unit) {
    val recordInfoViewModel: RecordInfoViewModel = hiltViewModel()
    LaunchedEffect(id) { recordInfoViewModel.load(id) }
    com.dimowner.audiorecorder.v2.app.ComposableLifecycle { _, event ->
        if (event == androidx.lifecycle.Lifecycle.Event.ON_START) recordInfoViewModel.load(id)
    }
    val recordInfo = recordInfoViewModel.recordInfo.value
    val resolvedAuthorName = recordInfoViewModel.authorName.value ?: ""
    val resolvedDescription = recordInfoViewModel.description.value ?: recordInfo?.description ?: ""
    val context = LocalContext.current

    RecordInfoScreen(
        onPopBackStack = { onBack() },
        recordInfo = recordInfo?.copy(
            authorName = resolvedAuthorName,
            description = resolvedDescription
        ),
        saveDescriptionToFile = recordInfoViewModel.saveDescriptionToFile,
        isSaving = recordInfoViewModel.isSaving.value,
        onSaveDescription = { description, writeToFile, done ->
            if (recordInfo != null) {
                recordInfoViewModel.saveDescription(
                    recordId = recordInfo.id,
                    description = description,
                    writeToFile = writeToFile,
                    writeToFileSupported = isDescriptionFileWriteSupported(recordInfo.format, recordInfo.location),
                    onDone = { success ->
                        done(success)
                        if (success) {
                            Toast.makeText(context, R.string.msg_saved_successfully, Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, R.string.error_unknown, Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            } else done(false)
        },
    )
}
