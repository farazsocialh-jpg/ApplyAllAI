package com.jobradar.core.contracts

/**
 * Privacy processing contract shared by the Android client and the FastAPI
 * backend. `backend/app/contracts.py` holds the Python half and
 * `backend/tests/test_core_data_contracts.py` compares the wire vocabularies.
 *
 * Rule: processing is on-device by default. Every remote purpose needs an
 * explicit grant; an unknown or missing purpose is denied.
 */
enum class ProcessingMode(val wire: String) {
    ON_DEVICE("ON_DEVICE"),
    REMOTE_TAILORING("REMOTE_TAILORING"),
    REMOTE_CV_EXPORT("REMOTE_CV_EXPORT"),
    REMOTE_COVER_LETTER("REMOTE_COVER_LETTER"),
    REMOTE_RESEARCH("REMOTE_RESEARCH"),
    REMOTE_PREFERENCES("REMOTE_PREFERENCES"),
    ;

    companion object {
        /** Returns null for an unknown value so it can never grant access. */
        fun fromWire(value: String?): ProcessingMode? =
            entries.firstOrNull { it.wire == value?.trim()?.uppercase() }
    }
}

/**
 * Per-purpose remote-processing consent. The default instance denies every
 * remote mode. `ON_DEVICE` is always allowed because no data leaves the device.
 */
data class ProcessingConsent(
    val granted: Set<ProcessingMode> = emptySet(),
) {
    init {
        require(ProcessingMode.ON_DEVICE !in granted) {
            "ON_DEVICE is always allowed and is not a remote grant"
        }
    }

    fun allows(mode: ProcessingMode): Boolean =
        mode == ProcessingMode.ON_DEVICE || mode in granted

    fun grant(mode: ProcessingMode): ProcessingConsent =
        if (mode == ProcessingMode.ON_DEVICE) this else copy(granted = granted + mode)

    fun revoke(mode: ProcessingMode): ProcessingConsent =
        if (mode == ProcessingMode.ON_DEVICE) this else copy(granted = granted - mode)

    fun revokeAll(): ProcessingConsent = DENY_ALL

    companion object {
        val DENY_ALL = ProcessingConsent()

        fun fromWire(values: Iterable<String?>): ProcessingConsent {
            val modes = values.mapNotNull { ProcessingMode.fromWire(it) }
                .filter { it != ProcessingMode.ON_DEVICE }
                .toSet()
            return ProcessingConsent(modes)
        }
    }
}
