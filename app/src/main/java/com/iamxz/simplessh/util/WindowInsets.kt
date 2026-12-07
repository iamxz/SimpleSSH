package com.iamxz.simplessh.util

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max

/**
 * Draws behind the system bars and pads the root view for the status bar,
 * navigation bar and software keyboard.
 */
fun View.applySystemBarAndImeInsets() {
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        view.setPadding(
            bars.left,
            bars.top,
            bars.right,
            max(bars.bottom, ime.bottom)
        )
        insets
    }
    ViewCompat.requestApplyInsets(this)
}
