package dev.intentapp.android.design

import android.os.Build
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

internal fun HapticFeedback.performSelectionTick() {
    performHapticFeedback(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackType.SegmentTick
        } else {
            HapticFeedbackType.ContextClick
        }
    )
}

internal fun HapticFeedback.performMenuToggle(open: Boolean) {
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        if (open) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff
    } else {
        if (open) HapticFeedbackType.ContextClick else HapticFeedbackType.KeyboardTap
    }
    performHapticFeedback(type)
}
