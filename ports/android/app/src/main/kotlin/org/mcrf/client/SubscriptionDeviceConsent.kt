package org.mcrf.client

import org.json.JSONObject

/** Local consent belongs to the subscription, never to provider response metadata. */
internal object SubscriptionDeviceConsent {
    const val KEY="sendDeviceHeaders"
    fun allowed(subscription:JSONObject?,legacyDefault:Boolean):Boolean =
        if(subscription?.has(KEY)==true)subscription.getBoolean(KEY) else legacyDefault
    fun validate(subscription:JSONObject) {
        if(subscription.has(KEY))require(subscription.get(KEY) is Boolean) {"Некорректное разрешение передачи HWID."}
    }
    fun apply(subscription:JSONObject,choice:Boolean?) {
        if(choice!=null)subscription.put(KEY,choice)
    }
}
