package org.mcrf.client

import android.content.SharedPreferences

/**
 * Android assigns VPN membership by UID. A deny entry therefore also denies
 * every package sharing that UID. In allow mode, all packages sharing the UID
 * must be selected before it can be admitted.
 */
internal object VpnOwnerIsolation {
    const val KEY = "hideVpnFromApps"
    const val DEFAULT_ENABLED = false
    private const val DEFAULT_OFF_MIGRATED = "vpnOwnerIsolationDefaultOffMigrated"

    fun migrateDefaultOff(preferences: SharedPreferences) {
        if (preferences.getBoolean(DEFAULT_OFF_MIGRATED, false)) return
        preferences.edit()
            .putBoolean(KEY, DEFAULT_ENABLED)
            .putBoolean(DEFAULT_OFF_MIGRATED, true)
            .apply()
    }

    internal fun requiresRebuild(applied: Boolean?, desired: Boolean, packageSetChanged: Boolean): Boolean =
        packageSetChanged || applied != desired

    internal fun runningCarrierRequired(tunnel:Boolean,applied:Boolean?,recoveryTunnel:Boolean,desired:Boolean):Boolean =
        tunnel && (applied ?: desired) || recoveryTunnel && desired

    internal fun requiresPrivateCarrierUdp(kind: String, strict: Boolean): Boolean =
        kind in CsqttGenerations.engines || strict && kind in setOf("qwdtt", "wdtt", "openflux", MasterDnsProfile.KIND, S3BypassProfile.KIND)

    internal class InvalidAppScope(message: String) : IllegalArgumentException(message)

    data class Scope(
        val strict: Boolean,
        val includeOnly: Boolean,
        val included: Map<String, Int>,
        val excluded: Map<String, Int>,
        val includedNames: Set<String>,
        val excludedNames: Set<String>
    ) {
        private val allowedUids = included.values.toSet()
        private val deniedUids = excluded.values.toSet()

        fun admits(uid: Int, packages: Collection<String>): Boolean =
            uid >= 0 && (!strict || uid !in delegatedControlUids && packages.isNotEmpty() && uid !in deniedUids &&
                packages.none(excludedNames::contains) && (!includeOnly ||
                uid in allowedUids && packages.all { included[it] == uid }))

        fun tracksPackage(name: String, uid: Int): Boolean =
            name in includedNames || name in excludedNames || uid in allowedUids || uid in deniedUids

        fun apply(builder: android.net.VpnService.Builder) {
            if (includeOnly) included.keys.forEach(builder::addAllowedApplication)
            else excluded.keys.forEach(builder::addDisallowedApplication)
        }
    }

    // A request made by a privileged helper carries the helper's Linux UID.
    // Android cannot associate root or adb/Shizuku shell sockets with its app.
    private val delegatedControlUids = setOf(0, 2000)

    fun capture(
        strict: Boolean,
        includes: Collection<String>,
        excludes: Collection<String>,
        uidOf: (String) -> Int?,
        packagesOf: (Int) -> Collection<String>,
        bypassUid: Int? = null
    ): Scope {
        fun installed(names: Collection<String>) = names.distinct().mapNotNull { name ->
            uidOf(name)?.let { name to it }
        }.toMap()
        val denied = installed(excludes)
        val allowed = installed(includes).filterValues { it != bypassUid }.let { installed ->
            if (!strict) installed else {
                val deniedUids = denied.values.toSet()
                installed.filterValues { uid ->
                    if (uid in deniedUids) return@filterValues false
                    val aliases = packagesOf(uid)
                    if (uid in delegatedControlUids || aliases.isEmpty() || aliases.any { installed[it] != uid }) {
                        throw InvalidAppScope("Android не смог подтвердить все выбранные приложения. Проверьте список приложений с общим UID или выключите «Скрывать VPN от приложений».")
                    }
                    true
                }
            }
        }
        if (includes.isNotEmpty() && allowed.isEmpty()) {
            throw InvalidAppScope("Среди выбранных приложений нет установленных UID, разрешённых для VPN.")
        }
        return Scope(strict, includes.isNotEmpty(), allowed, denied, includes.toSet(), excludes.toSet())
    }
}
