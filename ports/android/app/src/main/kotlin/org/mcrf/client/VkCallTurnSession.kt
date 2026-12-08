package org.mcrf.client

import android.content.Context
import java.io.File
import org.json.JSONObject

/** Every request and reply belongs to one child and one verified profile. */
internal class VkCallTurnSession(
    private val context: Context,
    private val selection: Selection,
    private val isRunning: () -> Boolean,
    private val send: (ByteArray) -> Boolean,
    private val failed: () -> Unit,
    prepareBrowser: Boolean = false,
) : AutoCloseable {
    private val teamsNetwork=if(selection.teams)DirectAccessCheck.physical(context)else null
    private val teams = if(selection.teams) VkTeamsCredentials(running={ !closed && !teamsFailed && isRunning() && teamsNetwork!=null && DirectAccessCheck.physical(context)==teamsNetwork }, open={ url ->
        val physical=checkNotNull(teamsNetwork) { "Нет физической сети для VK Teams" }
        physical.openConnection(url) as java.net.HttpURLConnection
    }) else null
    private val teamsWorker = if(selection.teams) java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task,"mcrf-vk-teams").apply { isDaemon=true }
    } else null
    private val teamsPending = mutableSetOf<String>()
    private val active = mutableMapOf<String, VkCallBrowserClient>()
    @Volatile private var closed = false
    @Volatile private var loginRequired = false
    @Volatile private var teamsFailed = false
    @Volatile private var startupQuotaExhausted = false
    private var startupQuotaDenialObserved = false
    private var credentialsDelivered = false
    init {
        if (prepareBrowser && !selection.teams) VkCallBrowserService.prepareBrowser(context) { !closed && isRunning() }
    }

    internal fun requireLoginAvailable() {
        if (teamsFailed) throw IllegalStateException("VK Teams не выдал TURN-параметры. Повторите подключение позже или выберите вход через VK.")
        if (loginRequired) throw LoginRequired()
    }

    internal fun requireStartupQuotaAvailable() {
        if (startupQuotaExhausted) throw CarrierStartupFailure.TurnQuota()
    }

    @Synchronized fun observeStartupOutput(line: String) {
        if (closed) return
        if (selection.diagnoseStartupQuota && !startupQuotaDenialObserved && CarrierStartupFailure.isTurnQuota(line)) {
            startupQuotaDenialObserved = true
            BsStartupTimeline.QUOTA_NATIVE_DENIAL.mark()
        }
        if (!startupQuotaExhausted && selection.startupQuota?.observe(line) == true) {
            startupQuotaExhausted = true
        }
    }

    internal class LoginRequired : IllegalStateException(LOGIN_REQUIRED)

    private fun current() = !closed && isRunning() &&
        (selection.teams || runCatching { selection.account.callSessionOwner() }.getOrNull() == selection.owner)

    @Synchronized fun receive(line: String): Boolean {
        if (!line.startsWith(VkCallTurnWire.REQUEST)) return false
        val request = VkCallTurnWire.Request.parse(line, selection.hashes) ?: return true
        if (closed || !isRunning() || active.containsKey(request.hash)) return true
        if (!current() || loginRequired || teamsFailed || active.size >= 6) {
            send(request.cancellation())
            return true
        }
        if(selection.teams) {
            if(!teamsPending.add(request.hash)) { send(request.cancellation()); return true }
            BsStartupTimeline.CALL_REQUEST.mark()
            teamsWorker!!.execute {
                val reply=try { request.teamsCredentials(teams!!.mint(selection.owner+":"+request.hash)) } catch(_:Exception) { null }
                synchronized(this) {
                    teamsPending.remove(request.hash)
                    if(current()) {
                        val delivered=send(reply ?: request.cancellation())
                        if(reply!=null && delivered) BsStartupTimeline.NATIVE_TURN_QUEUED.mark()
                        if(reply==null || !delivered) { teamsFailed=true; failed() }
                    }
                }
            }
            return true
        }
        BsStartupTimeline.CALL_REQUEST.mark()
        active[request.hash] = VkCallBrowserClient(context, line, request.hash, selection.owner) { reply, redirectedToLogin ->
            synchronized(this) {
                active.remove(request.hash)
                if (!closed && isRunning()) {
                    val verified = reply?.takeIf { current() }
                    val delivered = send(verified ?: request.cancellation())
                    if (verified != null && delivered) {
                        credentialsDelivered = true
                        BsStartupTimeline.NATIVE_TURN_QUEUED.mark()
                    }
                    if (redirectedToLogin && current() && !credentialsDelivered) {
                        loginRequired = true
                    }
                    if (verified == null || !delivered) failed()
                }
            }
        }.also(VkCallBrowserClient::start)
        return true
    }

    @Synchronized override fun close() {
        closed = true
        teams?.close(); teamsWorker?.shutdownNow(); teamsPending.clear()
        active.values.forEach(VkCallBrowserClient::cancel)
        active.clear()
    }

    class Selection(val account: VkRelayAccount, val owner: String, val hashes: Set<String>,
                    val startupQuota: CarrierStartupFailure.TurnQuotaStartupBudget?, val diagnoseStartupQuota: Boolean, val teams: Boolean = false)

    companion object {
        internal const val LOGIN_REQUIRED = "VK просит войти заново. Откройте «VK Turn» и нажмите «Войти снова»."
        internal const val LOGIN_REQUIRED_WIRE = "PRIMARY_BS_VK_LOGIN_REQUIRED"
        fun select(context: Context, source: JSONObject, moduleKind: String, transport: File, interactive: Boolean, wrapper: File? = null): Selection? {
            val marker = VkCallTurnWire.capability(moduleKind) ?: return null
            val account = VkRelayAccount(AndroidDeployStore(context))
            val profile=account.effectiveProfile(source)
            val teams=VkTeamsProfile.uses(profile)
            if (!teams && !account.joinsExistingCall(profile)) return null
            if(!teams&&!account.browserSessionAllowed())throw LoginRequired()
            require(interactive) { if(teams) "VK Teams доступен при подключении; фоновая проверка не создаёт гостей." else "Вход в звонок через VK доступен при ручном подключении." }
            BsStartupTimeline.CAPABILITY_CHECK_START.mark()
            require(listOfNotNull(transport,wrapper).all { file ->
                file.isFile && file.inputStream().use { BsNativeContract.hasMarkers(it, listOf(marker)) }
            }) {
                "Обновите модуль ${moduleKind.uppercase(java.util.Locale.ROOT)} для входа в исходный звонок через VK."
            }
            val owner = if(teams) java.security.MessageDigest.getInstance("SHA-256").digest(
                JSONObject().put("type",profile.optString("type")).put("server",profile.optString("server"))
                    .put("port",profile.optInt("server_port")).put("password",profile.optString("password"))
                    .put("mode",profile.optString("mode")).toString().toByteArray(Charsets.UTF_8)
            ).joinToString("") { "%02x".format(it.toInt() and 255) } else account.callSessionOwner() ?: throw LoginRequired()
            BsStartupTimeline.CAPABILITY_CHECK_DONE.mark()
            val calls = SwgProfile.callFields(if(teams)VkTeamsProfile.runtime(profile)else profile)
            val diagnoseStartupQuota = BuildConfig.ISOLATED_UI_FIXTURE && moduleKind == "csqtt25"
            val startupQuota = CarrierStartupFailure.TurnQuotaStartupBudget.createWithDiagnostics(
                moduleKind, true, calls.size, profile.optInt("workers", 0),
                if (diagnoseStartupQuota) BsStartupTimeline::mark else null)
            if (diagnoseStartupQuota) {
                (if (startupQuota == null) BsStartupTimeline.QUOTA_BUDGET_DISABLED
                else BsStartupTimeline.QUOTA_BUDGET_ENABLED).mark()
            }
            return Selection(account, owner, calls.map(VkHashPool::key).toSet(), startupQuota, diagnoseStartupQuota, teams)
        }
    }
}
