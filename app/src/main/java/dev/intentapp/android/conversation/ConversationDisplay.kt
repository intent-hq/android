package dev.intentapp.android.conversation

import android.content.Context
import android.content.SharedPreferences

/** How conversations are drawn on this device, for every agent. */
internal fun Context.conversationDisplay(): SharedPreferences =
    getSharedPreferences("conversation-display", Context.MODE_PRIVATE)

internal var SharedPreferences.condensedView: Boolean
    get() = getBoolean(CONDENSED_VIEW, true)
    set(value) = edit().putBoolean(CONDENSED_VIEW, value).apply()

private const val CONDENSED_VIEW = "condensed-view"
