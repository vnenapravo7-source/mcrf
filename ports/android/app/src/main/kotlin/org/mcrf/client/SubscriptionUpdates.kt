package org.mcrf.client

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future

object SubscriptionUpdates {
    @JvmField val HOURS = SubscriptionSchedule.hours.toIntArray()
    @JvmField val LABELS = SubscriptionSchedule.labels.toTypedArray()
    private const val JOB = BackgroundJobIds.SUBSCRIPTIONS
    private const val CHANNEL = "subscription-updates-silent"
    @JvmStatic fun initialize(context: Context, prefs: SharedPreferences) {
        val saved = if (prefs.contains("subscriptionHours")) prefs.getInt("subscriptionHours", SubscriptionSchedule.DEFAULT_HOURS) else null
        val hours = SubscriptionSchedule.selected(saved)
        if (saved != hours) check(prefs.edit().putInt("subscriptionHours", hours).commit())
        scheduleMinutes(context, SubscriptionOptionsStore.load(context).intervalMinutes)
        ensureNotificationChannel(context)
    }
    @JvmStatic fun ensureNotificationChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Обновление подписок", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Результат автообновления подписок — без звука и вибрации"
                setSound(null, null); enableVibration(false); enableLights(false)
                setShowBadge(false)
            })
    }
    @JvmStatic fun notifyResult(context: Context, message: String, success: Boolean) {
        ensureNotificationChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled() || Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(context, JOB, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.status_icon)
            .setContentTitle(if (success) "MCRF · подписки обновлены" else "MCRF · подписки не обновлены")
            .setContentText(message).setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
            .setSound(null).setVibrate(longArrayOf()).setDefaults(0)
            .setCategory(Notification.CATEGORY_STATUS).setVisibility(Notification.VISIBILITY_PRIVATE).build()
        try { manager.notify(JOB, notification) } catch (_: SecurityException) { /* Permission can be revoked during the job. */ }
    }
    @JvmStatic fun identity(context: Context): String = synchronized(this) {
        val prefs = context.getSharedPreferences("identity", Context.MODE_PRIVATE)
        prefs.getString("hwid", null) ?: UUID.randomUUID().toString().also { check(prefs.edit().putString("hwid", it).commit()) }
    }
    internal fun options(context:Context,url:String,overrideAgent:String?=null,sendDeviceHeaders:Boolean?=null):SubscriptionOptions {
        val global=SubscriptionOptionsStore.load(context)
        val saved=Connections(context).apply {load()}.subscriptions()
            .firstOrNull {it.getString("url")==SubscriptionClient.address(url).toString()}
        return global.copy(userAgent=overrideAgent?:saved?.optString("userAgent")?.takeIf {it.isNotEmpty()}?:global.userAgent,
            sendDeviceHeaders=sendDeviceHeaders?:SubscriptionDeviceConsent.allowed(saved,global.sendDeviceHeaders))
            .also {SubscriptionOptions.header(it.userAgent)}
    }
    @JvmStatic @JvmOverloads fun fetch(context: Context, url: String,userAgent:String?=null,sendDeviceHeaders:Boolean?=null): SubscriptionClient.Downloaded {
        val options = options(context,url,userAgent,sendDeviceHeaders)
        val downloaded=AdaptivePolicyRuntime.measured(context, BatteryCostReport.Action.SUBSCRIPTION_UPDATE) { SubscriptionClient.fetch(url, hwid = if(options.sendDeviceHeaders) identity(context) else null,
            options = options, model = if(options.sendDeviceHeaders) Build.MODEL else null,
            osVersion = if(options.sendDeviceHeaders) Build.VERSION.RELEASE else null) }
        return SubscriptionClient.Downloaded(downloaded.servers,downloaded.metadata,options.userAgent,sendDeviceHeaders=sendDeviceHeaders)
    }
    @JvmStatic fun refresh(context: Context, catalogue: Connections): SubscriptionChanges {
        val snapshot = catalogue.subscriptions()
        val defaultAgent = SubscriptionOptionsStore.load(context).userAgent
        val batch = SubscriptionFetchBatch.fetch(snapshot, defaultAgent) { url, agent -> fetch(context, url, agent) }
        val updated = if (batch.downloads.isEmpty()) SubscriptionChanges()
            else catalogue.refreshFetched(batch.downloads, batch.expectedIds)
        val changes = updated.copy(failedSubscriptions = batch.failedCount)
        if (batch.failedCount > 0) {
            ClientEvents.record(context, "Подписки", "Ошибка обновления части подписок · ${batch.failureDetails()}")
        }
        ClientEvents.record(context, "Подписки", changes.summary())
        return changes
    }
    internal data class ProbeRefresh(val changed: Boolean, val failure: String? = null)
    internal fun refreshDueForProbe(context: Context, catalogue: Connections, id: String,
                                    checkActive: () -> Unit): ProbeRefresh {
        checkActive()
        val concurrentChange = catalogue.refreshPresentationFromStorage()
        val options = SubscriptionOptionsStore.load(context)
        val due = SubscriptionSchedule.dueSubscriptions(catalogue.subscriptions().filter { it.optString("id") == id },
            options.intervalMinutes, System.currentTimeMillis())
        if (due.isEmpty()) return ProbeRefresh(concurrentChange)
        val batch = SubscriptionFetchBatch.fetch(due, options.userAgent, checkActive) { url, agent ->
            fetch(context, url, agent)
        }
        if (batch.failedCount > 0) return ProbeRefresh(concurrentChange, batch.failureDetails())
        val expectedRevision = catalogue.materialServerGroups().firstOrNull { it.id == id }?.entries?.map { it.id }
        val changes = catalogue.refreshFetchedGuarded(batch.downloads, batch.expectedIds, checkActive)
        val entries = catalogue.materialServerGroups().firstOrNull { it.id == id }?.entries?.map { it.id }
        return ProbeRefresh(concurrentChange || changes.subscriptions > 0 || expectedRevision != entries)
    }
    @JvmStatic fun schedule(context: Context, hours: Int) {
        require(hours in HOURS)
        setInterval(context, hours * 60)
    }
    @JvmStatic fun setInterval(context: Context, minutes: Int) = synchronized(ProfileStore.storageLock) {
        SubscriptionSchedule.validateMinutes(minutes)
        val previous = SubscriptionOptionsStore.load(context)
        scheduleMinutes(context, minutes)
        try { SubscriptionOptionsStore.save(context, previous.copy(intervalMinutes = minutes)) }
        catch (failure: Exception) { scheduleMinutes(context, previous.intervalMinutes); throw failure }
    }
    @JvmStatic fun scheduleMinutes(context: Context, minutes: Int) {
        SubscriptionSchedule.validateMinutes(minutes)
        val subscriptions = Connections(context).apply { load() }.subscriptions()
        val effective = SubscriptionSchedule.pollingMinutes(subscriptions, minutes)
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (effective == 0) { scheduler.cancel(JOB);scheduler.cancel(SubscriptionOpenRefresh.JOB);return }
        val interval = effective * 60_000L
        // Opening the app must not postpone the next scheduled update indefinitely.
        if (scheduler.getPendingJob(JOB)?.intervalMillis == interval) return
        check(scheduler.schedule(JobInfo.Builder(JOB, ComponentName(context, SubscriptionUpdateService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setPeriodic(interval, minOf(interval / 5, 3_600_000L))
            .setBackoffCriteria(30 * 60_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()) == JobScheduler.RESULT_SUCCESS)
    }
}

/** Android batches this periodic work. No exact alarms, wakelocks or permanent refresh loop. */
class SubscriptionUpdateService : JobService() {
    companion object {private val activeFetch=java.util.concurrent.atomic.AtomicBoolean(false)}
    private val worker = Executors.newSingleThreadExecutor()
    private var work: Future<*>? = null
    private var activeLease:SubscriptionRefreshLease?=null
    private val runs=SubscriptionUpdateRuns()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    override fun onStartJob(params: JobParameters): Boolean {
        val fromOpen=params.extras.getBoolean("onOpen",false)
        if(fromOpen&&!SubscriptionOpenRefresh.idle(this))return false
        if(!activeFetch.compareAndSet(false,true))return false
        val lease=SubscriptionRefreshLease {activeFetch.set(false)};activeLease=lease
        val attempt=runs.begin(params.jobId)
        work?.cancel(true)
        try {work = worker.submit {
            if(!lease.enter())return@submit
            var retry = false
            var phase=SubscriptionFailure.Phase.FETCH
            try {
                if(fromOpen&&!SubscriptionOpenRefresh.dueNow(this))return@submit
                if(!AdaptivePolicyRuntime.backgroundUpdatesAllowed(this)){retry=!fromOpen;return@submit}
                val catalogue = Connections(this); catalogue.load()
                val options = SubscriptionOptionsStore.load(this)
                if (SubscriptionOpenRefresh.inviteDue(this,options.intervalMinutes)) runCatching {
                    InviteCodeSync.refreshIfLinked(this)
                    SubscriptionOpenRefresh.inviteCompleted(this)
                }.onFailure {
                    ClientEvents.record(this,"Инвайт-код","Автосинхронизация не выполнена; сохранённые подключения оставлены без изменений. ${SubscriptionFailure.describe(it,SubscriptionFailure.Phase.FETCH)}")
                }
                catalogue.load()
                val snapshot = SubscriptionSchedule.dueSubscriptions(catalogue.subscriptions(),
                    options.intervalMinutes, System.currentTimeMillis(), periodic = !fromOpen)
                val batch = SubscriptionFetchBatch.fetch(snapshot, options.userAgent, checkActive = {
                    attempt.checkActive()
                    if(fromOpen&&!SubscriptionOpenRefresh.idle(this))throw InterruptedException("App-open refresh retired")
                }) { url, agent -> SubscriptionUpdates.fetch(this, url, agent) }
                if (attempt.active && batch.failedCount > 0) {
                    retry = !fromOpen
                    ClientEvents.record(this, "Подписки", "Ошибка автообновления части подписок · ${batch.failureDetails()}")
                    if (batch.downloads.isEmpty()) SubscriptionUpdates.notifyResult(this,
                        "Не удалось обновить подписки · ${batch.failedCount}. Сохранённые подключения доступны.", false)
                }
                if (attempt.active && batch.downloads.isNotEmpty()) {
                    if(fromOpen&&!SubscriptionOpenRefresh.idle(this))throw InterruptedException("App-open refresh retired")
                    // Re-read at commit, never overwrite simultaneous user edits with the old snapshot.
                    catalogue.load()
                    val present = catalogue.subscriptions().map { it.getString("url") }.toSet()
                    val committed = batch.downloads.filterKeys { it in present }
                    if (committed.isNotEmpty()) {
                        phase=SubscriptionFailure.Phase.SAVE
                        val changes = catalogue.refreshFetchedGuarded(
                            committed,batch.expectedIds,attempt::checkActive,periodic=!fromOpen,
                        ).copy(failedSubscriptions=batch.failedCount)
                        attempt.checkActive()
                        val pending=catalogue.subscriptions().count(SubscriptionRulePolicy::pending)
                        val message=changes.summary()+if(pending>0) " · обновления правил требуют решения ($pending)" else ""
                        ClientEvents.record(this, "Подписки", "По расписанию · $message")
                        if(attempt.active)SubscriptionUpdates.notifyResult(this, message, true)
                    }
                }
            } catch (_: InterruptedException) { retry = !fromOpen }
            catch (error: Exception) {
                retry = !fromOpen
                if (attempt.active) {
                    val message = if(phase==SubscriptionFailure.Phase.SAVE)
                        "Не удалось подтвердить обновление подписок. Проверьте текущие данные при повторном открытии; повторим позже."
                        else "Не удалось обновить подписки. Сохранённые серверы оставлены; повторим позже."
                    ClientEvents.record(this, "Подписки", "$message ${SubscriptionFailure.describe(error,phase)}")
                    SubscriptionUpdates.notifyResult(this, message, false)
                }
            }
            finally {
                // Keep admission until the scheduler completion is delivered on main.
                // Otherwise a new ID can start before the old completion/stop callback.
                if(!main.post {try {runs.finish(attempt){jobFinished(params,retry)}}finally {lease.finish()}})lease.finish()
            }
        }}catch(_:Exception){lease.cancelQueued();runs.cancel();return false}
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        if(runs.cancel(params.jobId)){activeLease?.cancelQueued();work?.cancel(true)}
        return params.jobId!=SubscriptionOpenRefresh.JOB
    }
    override fun onDestroy() {runs.cancel();activeLease?.cancelQueued();work?.cancel(true);worker.shutdownNow();super.onDestroy()}
}
