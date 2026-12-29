package com.example.data.security

import android.content.Context
import androidx.core.content.edit
import com.example.data.model.RoutingStrategy

/**
 * Lightweight local preference store for Guest sessions (non-secret state only).
 * Allows users to enter the app immediately via Guest mode even offline or if
 * Firebase Anonymous Auth is disabled, and connect a Google account later.
 */
class GuestSessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isLocalGuestActive: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_GUEST, false)
        set(value) {
            prefs.edit { putBoolean(KEY_LOCAL_GUEST, value) }
        }

    var localRoutingStrategy: RoutingStrategy
        get() = RoutingStrategy.fromRaw(prefs.getString(KEY_GUEST_STRATEGY, RoutingStrategy.AUTOMATIC.name))
        set(value) {
            prefs.edit { putString(KEY_GUEST_STRATEGY, value.name) }
        }

    fun clearGuestSession() {
        prefs.edit { putBoolean(KEY_LOCAL_GUEST, false) }
    }

    companion object {
        const val LOCAL_GUEST_UID = "guest_local"
        private const val PREFS_NAME = "nine_lives_guest_prefs"
        private const val KEY_LOCAL_GUEST = "is_local_guest_active"
        private const val KEY_GUEST_STRATEGY = "guest_routing_strategy"
    }
}
