package org.mcrf.client

import android.content.Context

internal object InviteRussianApps {
    /** One-time onboarding action. Refresh must never re-add apps the user later removed. */
    fun apply(context:Context) {
        val country=RussianDirectRoutes.countryList(context)
        val store=RoutingStore(context).apply {load()}
        store.editInGeneration(store.generation()) {state ->
            RussianDirectRoutes.apply(state,country,fromNotice=false)
        }
    }
}
