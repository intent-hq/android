package dev.intentapp.android.terminals

import androidx.compose.ui.graphics.Color

/** iOS TerminalAppearance: the terminal page stays dark in both app themes. */
@Suppress("MagicNumber")
object TerminalAppearance {
    val canvas = Color(0xFF111111)
    val foreground = Color(0xFFE0E0E0)
    val accent = Color(0xFF40D49C)
    val muted = Color.White.copy(alpha = 0.52f)
    const val CANVAS_HEX = "#111111"
    const val FOREGROUND_HEX = "#e0e0e0"
    const val ACCENT_HEX = "#40d49c"
}
