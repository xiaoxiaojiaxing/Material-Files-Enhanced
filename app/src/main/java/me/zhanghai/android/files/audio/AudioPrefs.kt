/*
 * Copyright (c) 2026.
 * All Rights Reserved.
 */

package me.zhanghai.android.files.audio

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit

/**
 * Persistent player preferences: favorites, playback speed, sleep-timer deadline.
 */
object AudioPrefs {
    private const val PREFS_NAME = "audio_player"
    private const val KEY_FAVORITES = "favorites"
    private const val KEY_SPEED = "playback_speed"
    private const val KEY_SLEEP_DEADLINE = "sleep_deadline"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isFavorite(context: Context, uri: Uri): Boolean =
        prefs(context).getStringSet(KEY_FAVORITES, emptySet())?.contains(uri.toString()) == true

    /** Toggles the favorite flag and returns the new state. */
    fun toggleFavorite(context: Context, uri: Uri): Boolean {
        val p = prefs(context)
        val current = p.getStringSet(KEY_FAVORITES, emptySet())?.toMutableSet() ?: mutableSetOf()
        val nowFavorite = !current.contains(uri.toString())
        if (nowFavorite) current.add(uri.toString()) else current.remove(uri.toString())
        p.edit { putStringSet(KEY_FAVORITES, current) }
        return nowFavorite
    }

    fun getSpeed(context: Context): Float =
        prefs(context).getFloat(KEY_SPEED, 1f).coerceIn(0.5f, 2f)

    fun setSpeed(context: Context, speed: Float) {
        prefs(context).edit { putFloat(KEY_SPEED, speed.coerceIn(0.5f, 2f)) }
    }

    fun getSleepDeadline(context: Context): Long =
        prefs(context).getLong(KEY_SLEEP_DEADLINE, 0L)

    fun setSleepDeadline(context: Context, deadline: Long) {
        prefs(context).edit { putLong(KEY_SLEEP_DEADLINE, deadline) }
    }
}
