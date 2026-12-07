package com.iamxz.simplessh.util

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max

/**
 * Draws behind the system bars and pads the root view for the status bar,
 * navigation bar and software keyboard.
 */
fun View.applySystemBarAndImeInsets() {
    fun apply(view: View, insets: WindowInsetsCompat) {
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        val bottom = max(bars.bottom, ime.bottom)
        view.setPadding(bars.left, bars.top, bars.right, bottom)
    }
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        apply(view, insets)
        insets
    }
    // Follow the keyboard animation frame by frame instead of jumping once at
    // the end, so the terminal visibly slides with the IME.
    ViewCompat.setWindowInsetsAnimationCallback(
        this,
        object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
            override fun onProgress(
                insets: WindowInsetsCompat,
                runningAnimations: MutableList<WindowInsetsAnimationCompat>
            ): WindowInsetsCompat {
                apply(this@applySystemBarAndImeInsets, insets)
                return insets
            }
        }
    )
    ViewCompat.requestApplyInsets(this)
}
