package org.mcrf.client

import android.os.SystemClock
import android.util.Log

/** Fixed, secret-free markers for timing isolated owned-fixture connections across processes. */
internal enum class BsStartupTimeline {
    RUN_START,
    CAPABILITY_CHECK_START,
    CAPABILITY_CHECK_DONE,
    TRANSPORT_CREATED,
    CALL_REQUEST,
    BROWSER_BIND,
    BROWSER_BOUND,
    BROWSER_WARMED,
    BROWSER_LOAD,
    BROWSER_TURN_REPLY,
    NATIVE_TURN_QUEUED,
    QUOTA_BUDGET_ENABLED,
    QUOTA_BUDGET_DISABLED,
    QUOTA_NATIVE_DENIAL,
    QUOTA_ROTATION_ACCEPTED,
    QUOTA_REUSE_ACCEPTED,
    QUOTA_REUSE_WITHOUT_ROTATION,
    QUOTA_BUDGET_RESET,
    QUOTA_BUDGET_SCOPE_MISMATCH,
    QUOTA_BUDGET_EXHAUSTED,
    CARRIER_CONFIG,
    TRANSPORT_READY,
    TUN_ADOPTED,
    VPN_READY;

    fun mark() {
        if (BuildConfig.ISOLATED_UI_FIXTURE) {
            Log.i("McrfBsStartup", "${name} elapsedMs=${SystemClock.elapsedRealtime()}")
        }
    }
}
