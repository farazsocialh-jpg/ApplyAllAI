package com.jobradar.app.data

import android.content.SharedPreferences
import com.jobradar.core.contracts.ProcessingConsent
import com.jobradar.core.contracts.ProcessingMode

/**
 * Local, default-deny store for [ProcessingConsent].
 *
 * No remote grant is recorded until the user enables it for that purpose.
 * Clearing app preferences (for example through Delete Everything) removes all
 * grants as well.
 */
object ProcessingConsentStore {

    const val KEY = "processing_consent_modes"

    fun load(preferences: SharedPreferences): ProcessingConsent {
        val stored = preferences.getStringSet(KEY, emptySet()).orEmpty().toSet()
        return ProcessingConsent.fromWire(stored)
    }

    fun save(preferences: SharedPreferences, consent: ProcessingConsent) {
        preferences.edit()
            .putStringSet(KEY, consent.granted.map { it.wire }.toSet())
            .apply()
    }

    fun grant(preferences: SharedPreferences, mode: ProcessingMode): ProcessingConsent {
        val updated = load(preferences).grant(mode)
        save(preferences, updated)
        return updated
    }

    fun revoke(preferences: SharedPreferences, mode: ProcessingMode): ProcessingConsent {
        val updated = load(preferences).revoke(mode)
        save(preferences, updated)
        return updated
    }

    fun revokeAll(preferences: SharedPreferences): ProcessingConsent {
        preferences.edit().remove(KEY).apply()
        return ProcessingConsent.DENY_ALL
    }

    /** One switch for every remote purpose; off removes all grants. */
    fun setRemoteProcessing(
        preferences: SharedPreferences,
        enabled: Boolean,
    ): ProcessingConsent {
        if (!enabled) return revokeAll(preferences)
        val allRemote = ProcessingMode.entries
            .filter { it != ProcessingMode.ON_DEVICE }
            .toSet()
        val consent = ProcessingConsent(granted = allRemote)
        save(preferences, consent)
        return consent
    }
}
