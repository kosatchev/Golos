package com.dimowner.audiorecorder.v2.app.components

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
fun RepeatToggleButton(checked: Boolean, onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true, content: @Composable () -> Unit) {
    FilledIconToggleButton(checked = checked, onCheckedChange = onCheckedChange,
        enabled = enabled, shape = CircleShape,
        colors = IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            checkedContainerColor = MaterialTheme.colorScheme.primary,
            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = Color.Transparent), content = content)
}
