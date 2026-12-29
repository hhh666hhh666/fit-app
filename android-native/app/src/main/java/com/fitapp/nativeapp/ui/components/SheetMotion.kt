@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.fitapp.nativeapp

import androidx.compose.material3.SheetState
import androidx.compose.runtime.*
import kotlinx.coroutines.launch

/** Only for unconditional close actions. Forms that can veto dismissal keep their own guard. */
internal class PanelExit(val close: () -> Unit, val dismissed: () -> Unit)

@Composable
internal fun rememberPanelExit(state: SheetState, dismiss: () -> Unit): PanelExit {
    val motion by rememberUpdatedState(LocalMotionEnabled.current)
    val finish by rememberUpdatedState(dismiss)
    val scope = rememberCoroutineScope()
    return remember(state, scope) {
        var pending = false
        var delivered = false
        val once = {
            if (!delivered) {
                delivered = true
                finish()
            }
        }
        PanelExit(close = {
            if (!pending && !delivered) {
                if (!motion) once() else {
                    pending = true
                    scope.launch {
                        try {
                            state.hide()
                            if (!state.isVisible) once()
                        } finally {
                            // Dragging back up can cancel hide(). Allow the next close.
                            pending = false
                        }
                    }
                }
            }
        }, dismissed = once)
    }
}
