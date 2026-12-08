package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** User overrides and provider snapshots have independent ownership in the encrypted catalogue. */
internal object SubscriptionRulePolicy {
    const val MCRF = "mcrf"
    const val OWN = "own"
    const val GROUP = "group:"
    const val SUBSCRIPTION = "subscription:"
    const val COPY = "copy:"
    private const val LOCAL = "localRouting"
    private const val REVIEWED = "reviewedRouting"
    private const val PENDING = "routingReviewPending"
    private const val COPIES = "routingCopies"
    private const val CHOICE = "routingChoice"
    private const val INTERVAL = "intervalMinutes"
    private const val UPDATE_ACTION = "routingUpdateAction"
    private const val MAX_COPIES = 8
    private val idFormat = Regex("[a-zA-Z0-9_-]{1,128}")
    val fields = listOf("rules", "defaultTarget", "geoData", "remoteRouting", "globalDns", "advancedDns")

    enum class Decision { REPLACE, KEEP, COPY_UPDATE }
    enum class UpdateAction(val stored: String, val decision: Decision?) {
        ASK("ask", null),
        REPLACE("replace", Decision.REPLACE),
        KEEP("keep", Decision.KEEP),
        COPY_UPDATE("copy", Decision.COPY_UPDATE)
    }
    data class Configuration(val choice: String? = null, val interval: Int? = null,
                             val updateAction: UpdateAction = UpdateAction.ASK)

    fun configuration(subscription: JSONObject) = Configuration(choice(subscription), interval(subscription), updateAction(subscription))

    private fun updateAction(subscription: JSONObject): UpdateAction {
        if (!subscription.has(UPDATE_ACTION)) return UpdateAction.ASK
        val value = subscription.get(UPDATE_ACTION)
        return requireNotNull(UpdateAction.entries.firstOrNull { it.stored == value }) {
            "Неизвестное действие при обновлении правил подписки."
        }
    }

    fun setUpdateAction(subscription: JSONObject, action: UpdateAction) {
        if (action == UpdateAction.ASK) subscription.remove(UPDATE_ACTION)
        else subscription.put(UPDATE_ACTION, action.stored)
    }

    fun choice(subscription: JSONObject) = subscription.optString(CHOICE).ifEmpty { null }
    fun validateChoice(value: String) {
        require(value == MCRF || value == OWN || when {
            value.startsWith(GROUP) -> RoutingGroups.isImported(value.removePrefix(GROUP))
            value.startsWith(SUBSCRIPTION) -> idFormat.matches(value.removePrefix(SUBSCRIPTION))
            value.startsWith(COPY) -> idFormat.matches(value.removePrefix(COPY))
            else -> false
        }) { "Неизвестный источник правил подписки." }
    }

    fun select(subscription: JSONObject, value: String?) {
        if (value == null) subscription.remove(CHOICE)
        else {
            validateChoice(value)
            subscription.put(CHOICE, value)
        }
    }

    fun interval(subscription: JSONObject): Int? =
        if (subscription.has(INTERVAL)) subscription.getInt(INTERVAL) else null

    fun setInterval(subscription: JSONObject, minutes: Int?) {
        if (minutes == null) subscription.remove(INTERVAL)
        else {
            SubscriptionSchedule.validateMinutes(minutes)
            subscription.put(INTERVAL, minutes)
        }
    }

    fun validate(subscription: JSONObject) {
        if (subscription.has(CHOICE)) validateChoice(subscription.getString(CHOICE))
        updateAction(subscription)
        if (subscription.has(INTERVAL)) {
            val number = subscription.get(INTERVAL)
            require(number is Int || number is Long)
            require((number as Number).toLong() in 0..Int.MAX_VALUE.toLong())
            SubscriptionSchedule.validateMinutes(number.toInt())
        }
        subscription.optJSONObject(LOCAL)?.let { validateSettings(it.getJSONObject("settings")) }
        if (subscription.has(LOCAL)) subscription.getJSONObject(LOCAL)
        if (subscription.has(REVIEWED)) require(subscription.getString(REVIEWED).matches(Regex("[a-f0-9]{64}")))
        if (subscription.has(PENDING)) require(subscription.get(PENDING) is Boolean && subscription.has(LOCAL))
        val known = hashSetOf<String>()
        if (subscription.has(COPIES)) {
            val copies = subscription.getJSONArray(COPIES)
            require(copies.length() <= MAX_COPIES)
            repeat(copies.length()) {
                val copy = copies.getJSONObject(it)
                val id = copy.getString("id")
                require(idFormat.matches(id) && known.add(id))
                validateSettings(copy.getJSONObject("settings"))
            }
        }
    }

    fun provider(subscription: JSONObject): JSONObject? {
        val metadata = subscription.optJSONObject("metadata") ?: return null
        if (metadata.optBoolean("routingDisabled") || SubscriptionRouting.unavailable(metadata) != null) return null
        return metadata.optJSONObject("routing")
    }

    fun effective(subscription: JSONObject): JSONObject? =
        provider(subscription)?.let { subscription.optJSONObject(LOCAL) ?: it }

    fun locallyEdited(subscription: JSONObject) = subscription.has(LOCAL)
    fun pending(subscription: JSONObject) = subscription.optBoolean(PENDING) && provider(subscription) != null
    fun copies(subscription: JSONObject): List<JSONObject> {
        val list = subscription.optJSONArray(COPIES) ?: return emptyList()
        return (0 until list.length()).map(list::getJSONObject)
    }

    fun state(settings: JSONObject): JSONObject = RouteRules.defaults().apply {
        require(settings.keys().asSequence().all { it in fields })
        settings.keys().forEach { put(it, settings.get(it)) }
    }

    private fun validateSettings(settings: JSONObject) = RoutingStore.validate(state(settings))

    fun edit(subscription: JSONObject, copyId: String?, expected: String, edit: (JSONObject) -> Unit) {
        val copy = copyId?.let { id -> copies(subscription).firstOrNull { it.getString("id") == id } }
        val profile = if (copyId == null) effective(subscription) else copy
        requireNotNull(profile) { "Источник правил больше недоступен." }
        val settings = profile.getJSONObject("settings")
        require(fingerprint(settings) == expected) { "Правила изменились. Откройте редактор заново." }
        val next = state(JSONObject(settings.toString()))
        edit(next)
        TextGeoRules.compile(next)
        RoutingStore.validate(next)
        val saved = JSONObject().apply { fields.forEach { if (next.has(it)) put(it, next.get(it)) } }
        if (copy != null) copy.put("settings", saved)
        else if (ChangeHistoryStore.equivalent(state(provider(subscription)!!.getJSONObject("settings")).toString(), next.toString())) {
            subscription.remove(LOCAL)
            subscription.remove(REVIEWED)
            subscription.remove(PENDING)
        } else if (!ChangeHistoryStore.equivalent(state(settings).toString(), next.toString())) {
            if (!locallyEdited(subscription)) subscription.put(REVIEWED, fingerprint(provider(subscription)!!.getJSONObject("settings")))
            subscription.put(LOCAL, JSONObject(profile.toString()).put("settings", saved))
        }
    }

    fun sourceChanged(subscription: JSONObject) {
        subscription.remove(LOCAL)
        subscription.remove(REVIEWED)
        subscription.remove(PENDING)
    }

    /** True when a copy should be attempted once the whole catalogue draft is ready. */
    fun providerUpdated(subscription: JSONObject): Boolean {
        if (!locallyEdited(subscription)) return false
        val received = provider(subscription) ?: return false
        if (subscription.getJSONObject("metadata").optBoolean("routingUsingSaved")) return false
        val settings = received.getJSONObject("settings")
        val local = subscription.getJSONObject(LOCAL).getJSONObject("settings")
        if (ChangeHistoryStore.equivalent(state(settings).toString(), state(local).toString())) {
            subscription.remove(LOCAL)
            subscription.remove(REVIEWED)
            subscription.remove(PENDING)
            return false
        }
        val latest = fingerprint(settings)
        if (latest == subscription.optString(REVIEWED)) {
            subscription.remove(PENDING)
            return false
        }
        validateSettings(settings)
        subscription.put(PENDING, true)
        val decision = updateAction(subscription).decision
        if (decision == Decision.COPY_UPDATE) return true
        if (decision != null) resolve(subscription, latest, decision)
        return false
    }

    fun automaticCopy(subscription: JSONObject): JSONObject? {
        if (!pending(subscription) || updateAction(subscription) != UpdateAction.COPY_UPDATE ||
            (subscription.optJSONArray(COPIES)?.length() ?: 0) >= MAX_COPIES) return null
        return JSONObject(subscription.toString()).apply {
            val current = requireNotNull(provider(this)).getJSONObject("settings")
            resolve(this, fingerprint(current), Decision.COPY_UPDATE)
        }
    }

    fun resolve(subscription: JSONObject, expected: String, decision: Decision) {
        require(pending(subscription)) { "Правила уже рассмотрены." }
        val profile = requireNotNull(provider(subscription))
        val settings = profile.getJSONObject("settings")
        require(fingerprint(settings) == expected) { "Провайдер прислал новую версию. Откройте выбор заново." }
        when (decision) {
            Decision.REPLACE -> subscription.remove(LOCAL)
            Decision.KEEP -> subscription.put(REVIEWED, expected)
            Decision.COPY_UPDATE -> {
                val copies = subscription.optJSONArray(COPIES) ?: JSONArray()
                require(copies.length() < MAX_COPIES) { "В подписке уже восемь копий правил. Удалите лишнюю копию." }
                copies.put(JSONObject(profile.toString())
                    .put("id", UUID.randomUUID().toString())
                    .put("name", profile.optString("name", "Правила") + " · копия ${copies.length() + 1}"))
                subscription.put(COPIES, copies).put(REVIEWED, expected)
            }
        }
        if (!locallyEdited(subscription)) subscription.remove(REVIEWED)
        subscription.remove(PENDING)
    }

    fun deleteCopy(subscription: JSONObject, id: String) {
        val copies = subscription.optJSONArray(COPIES) ?: return
        val index = (0 until copies.length()).firstOrNull { copies.getJSONObject(it).getString("id") == id } ?: return
        copies.remove(index)
    }

    fun fingerprint(value: JSONObject): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(canonical(value).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun canonical(value: Any): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
            JSONObject.quote(it) + ":" + canonical(value.get(it))
        }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }
}