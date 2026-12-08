package org.mcrf.client

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** Durable single-module queue. Background work never opens an Android installer. */
object EngineUpdates {
    private class EngineUpdateUnavailable(message: String) : IllegalArgumentException(message)
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val busy = AtomicBoolean(false)
    @Volatile private var currentRun:EngineUpdateRun?=null
    private val installerDrainScheduled = AtomicBoolean(false)
    private val liveInstallerResults = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<Int, Int>>()
    private val consentLock=Any()
    private var livePreparedToken:String?=null // Only under consentLock, never restored from preferences.
    private fun prefs(context: Context) = context.getSharedPreferences("engine-updates", Context.MODE_PRIVATE)
    private fun consentJournal(context:Context)=EngineConsentJournal.parse(prefs(context).getString("consentJournal",null))
    private fun forgetConsent(context:Context,token:String) {
        if(livePreparedToken==token)livePreparedToken=null
        if(consentJournal(context)?.token==token)check(prefs(context).edit().remove("consentJournal").commit())
    }
    data class Snapshot(val phase: EngineUpdatePolicy.Phase, val message: String, val received: Long, val total: Long)
    private fun save(context: Context, phase: EngineUpdatePolicy.Phase, message: String) {
        check(prefs(context).edit().putString("phase", phase.name).putString("message", message).commit())
    }
    fun snapshot(context: Context): Snapshot {
        val p = prefs(context)
        val phase = runCatching { EngineUpdatePolicy.Phase.valueOf(p.getString("phase", "IDLE")!!) }.getOrDefault(EngineUpdatePolicy.Phase.IDLE)
        return Snapshot(phase, p.getString("message", "Проверка оригинального репозитория OpenFlux и отдельного совместимого APK.").orEmpty(), p.getLong("received", 0), p.getLong("total", 0))
    }
    const val AUTOMATIC_PREFERENCE = "engineUpdatesAutomatic"
    fun automatic(context: Context) = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getBoolean(AUTOMATIC_PREFERENCE, EngineUpdatePolicy.DEFAULT_AUTOMATIC)
    fun automaticEligible(context: Context): Boolean {
        val preferences = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val saved = if (preferences.contains(AUTOMATIC_PREFERENCE)) preferences.getBoolean(AUTOMATIC_PREFERENCE, true) else null
        val installed = try { metadata(context); true } catch (_: Exception) { false }
        return EngineUpdatePolicy.automaticEligible(saved, installed)
    }
    fun setAutomatic(context: Context, enabled: Boolean) {
        check(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).edit().putBoolean(AUTOMATIC_PREFERENCE, enabled).commit())
        EngineUpdateSchedule.schedule(context)
    }
    fun isBusy() = busy.get()||EngineUpdateOpenFluxScripts.isBusy()
    internal fun scriptSnapshot()=EngineUpdateOpenFluxScripts.snapshot()
    internal fun inspectScripts(context:Context)=EngineUpdateOpenFluxScripts.inspect(context)
    internal fun checkScript(context:Context,id:String)=EngineUpdateOpenFluxScripts.check(context,id)
    internal fun applyScript(context:Context,id:String,sha:String)=EngineUpdateOpenFluxScripts.mutate(context,id,"apply",sha)
    internal fun rollbackScript(context:Context,id:String,sha:String)=EngineUpdateOpenFluxScripts.mutate(context,id,"rollback",sha)
    internal fun recoverScripts(context:Context)=runCatching{EngineUpdateOpenFluxScripts.recover(context)}.getOrNull()
    /** Coordinator must also reject connection/probe starts while the installer is outstanding. */
    fun installationPending(context: Context) = EngineUpdateGate.blocksUsage(context)
    private fun gateReceipt(context:Context,pending:EngineUpdateGate.Pending):Boolean {
        if(!pending.supportsReceiptKind(EngineModules.allKinds))return false
        if(pending.action=="remove")return try {
            context.packageManager.getApplicationInfo(EngineStorage.removalPackageId(pending.kind),0);false
        }catch(_:PackageManager.NameNotFoundException){true}
        if(pending.action!="apk")return false
        val abi=EnginePackage.abi(Build.SUPPORTED_ABIS.toList(),Process.is64Bit())
        val expected=EnginePackage(abi,"gate-receipt",URI("https://github.com/${EnginePackage.REPOSITORY}/"),pending.bytes,pending.digest,pending.kind)
        return EnginePackages.exactInstalledReceipt(context,expected)
    }
    fun confirmPendingReceipt(context:Context):Boolean {
        val pending=EngineUpdateGate.pending(context)?:return true
        val confirmed=EngineUpdateGate.complete(context,pending.token){gateReceipt(context,it)}
        if(confirmed)synchronized(consentLock){forgetConsent(context,pending.token)}
        return confirmed
    }
    /** Called off the UI thread. A foreground return only prompts an exact APK check. */
    internal fun recoverImportedApk(context: Context, request: Int, expected: EnginePackage): Boolean {
        require(EngineUpdateGate.isInstallerRequest(request))
        val pending = EngineUpdateGate.pending(context)
        if (pending != null) {
            if (!pending.matchesImport(request, expected)) return false
            if (EngineUpdateGate.complete(context, pending.token) {
                    EnginePackages.exactInstalledReceipt(context, expected)
                }) return true
        }
        // Startup recovery may already have consumed the same installed receipt.
        return EngineUpdateGate.pending(context) == null &&
            EnginePackages.exactInstalledReceipt(context, expected) &&
            EngineUpdateGate.pending(context) == null
    }
    /** Called with actual Android onActivityResult, never inferred from focus or a timeout. */
    fun installerReturned(context: Context, request: Int, resultCode: Int) {
        if (!EngineUpdateGate.isInstallerRequest(request)) return
        val app = context.applicationContext
        val result = request to resultCode
        liveInstallerResults.add(result)
        runCatching { EngineInstallerResults.add(app.noBackupFilesDir, result) }
            .onFailure { ClientEvents.record(app, "Ошибка", "Результат установщика сохранён в памяти; запись на диск пока недоступна.") }
        scheduleInstallerResults(app)
    }
    private fun scheduleInstallerResults(app: Context, attempt: Int = 0) {
        if (!installerDrainScheduled.compareAndSet(false, true)) return
        val delay = if (attempt == 0) 0L else minOf(5000L, 200L shl (attempt - 1))
        try {
            worker.schedule({
                var retry = false
                try {
                    val saved = try {
                        EngineInstallerResults.read(app.noBackupFilesDir)
                    } catch (_: Exception) {
                        retry = true
                        emptyList()
                    }
                    val results = (saved + liveInstallerResults.toList()).distinct()
                    for (result in results) {
                        try {
                            // Try persistence again before applying an in-memory-only callback.
                            runCatching { EngineInstallerResults.add(app.noBackupFilesDir, result) }
                            if (!applyInstallerResult(app, result.first, result.second)) {
                                retry = true
                                continue
                            }
                            EngineInstallerResults.remove(app.noBackupFilesDir, result)
                            liveInstallerResults.remove(result)
                        } catch (_: Exception) {
                            // Keep the exact result in memory and on disk where available.
                            retry = true
                        }
                    }
                } catch (_: Exception) {
                    retry = true
                } finally {
                    installerDrainScheduled.set(false)
                }
                if (retry) {
                    runCatching {
                        if (snapshot(app).phase != EngineUpdatePolicy.Phase.INSTALLING) {
                            save(app, EngineUpdatePolicy.Phase.ERROR,
                                "Результат установщика сохранён и ожидает обработки.")
                        }
                    }
                    if (attempt < 6) scheduleInstallerResults(app, attempt + 1)
                } else if (liveInstallerResults.isNotEmpty()) {
                    scheduleInstallerResults(app)
                }
            }, delay, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            installerDrainScheduled.set(false)
            // The saved/live result remains available for the next recovery attempt.
        }
    }
    /** Same handler for queued Android callbacks and isolated negative fixtures.
     * RESULT_OK alone is not an APK receipt; late request codes cannot clear a new token. */
    internal fun applyInstallerResult(app:Context,request:Int,resultCode:Int): Boolean {
        val terminalCode = EngineImportPresentation.terminalResult(resultCode)
        val awaitingReceipt = terminalCode == android.app.Activity.RESULT_OK
        val terminalFailure = terminalCode == android.app.Activity.RESULT_FIRST_USER
        val completed = EngineUpdateGate.completeInstaller(app, request) {
            !awaitingReceipt || gateReceipt(app, it)
        }
        if (completed != null) {
            synchronized(consentLock) { forgetConsent(app, completed.token) }
            if (terminalFailure) ClientEvents.record(app,"Установка движка",
                "${completed.kind} · Повторная установка доступна · запрос=$request")
        }
        recoverNow(app)
        CsqttMigrationRuntime.request(app)
        // RESULT_OK can precede visibility of the exact package to PackageManager.
        return !awaitingReceipt || EngineUpdateGate.pending(app)?.requestCode != request
    }
    fun abortPreparedConsent(context:Context,expectedToken:String?=null) = synchronized(consentLock) {
        val pending=EngineUpdateGate.pending(context)?.takeIf{it.owner=="openflux_update"&&it.action=="apk"}?:return@synchronized
        if(expectedToken!=null&&pending.token!=expectedToken)return@synchronized
        if(!EngineConsentJournal.mayAbort(pending.token,consentJournal(context)))return@synchronized
        if(!EngineUpdateGate.complete(context,pending.token){true})return@synchronized
        forgetConsent(context,pending.token)
        save(context,EngineUpdatePolicy.Phase.QUEUED,"Подготовленный APK сохранён; установщик не запускался.")
    }
    fun installerLaunchFailed(context:Context,expectedToken:String) = synchronized(consentLock) {
        val pending=EngineUpdateGate.pending(context)?.takeIf{it.owner=="openflux_update"&&it.action=="apk"&&it.token==expectedToken}?:return@synchronized
        if(consentJournal(context)?.token!=expectedToken)return@synchronized
        if(!EngineUpdateGate.complete(context,pending.token){true})return@synchronized
        forgetConsent(context,pending.token)
        save(context,EngineUpdatePolicy.Phase.QUEUED,"Установщик не открылся; проверенный APK остаётся в очереди.")
    }
    fun stopDownload() { currentRun?.cancel() }
    private fun cancelled()=currentRun?.cancelled==true
    private fun run(context: Context, operation: (Context) -> Unit): Boolean = runOwned(context,operation)!=null
    @Synchronized private fun runOwned(context: Context, operation: (Context) -> Unit): EngineUpdateRun? {
        if (!busy.compareAndSet(false, true)) return null
        val attempt=EngineUpdateRun();currentRun=attempt
        val app = context.applicationContext
        try {worker.execute {
            var failed=false
            try { operation(app) } catch (error: Exception) {
                failed=true
                save(app, EngineUpdatePolicy.Phase.ERROR, error.message?.take(500) ?: "Не удалось обновить движок. Повтори проверку.")
            } finally {
                attempt.finish(failed||runCatching{snapshot(app).phase==EngineUpdatePolicy.Phase.ERROR}.getOrDefault(true))
                busy.set(false)
            }
        }}catch(error:Exception){attempt.finish(true);busy.set(false);throw error}
        return attempt
    }
    private fun json(uri: URI): String {
        if(cancelled())throw InterruptedException("Проверка обновления движка отменена.")
        require(uri.scheme == "https" && uri.host == "api.github.com" && uri.userInfo == null && uri.port == -1)
        val c = uri.toURL().openConnection() as HttpsURLConnection
        try {
            c.instanceFollowRedirects = false; c.useCaches = false
            c.connectTimeout = 15000; c.readTimeout = 15000
            c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "MCRF-Android")
            require(c.responseCode == 200) { "GitHub: HTTP ${c.responseCode}. Проверка обновлений не завершена." }
            return c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) { val n = input.read(buffer); if (n < 0) break; require(out.size() + n <= 2 * 1024 * 1024); out.write(buffer, 0, n) }
                out.toString("UTF-8")
            }
        } finally { c.disconnect() }
    }
    private fun metadata(context: Context, file: File? = null): EngineUpdatePolicy.Revision {
        val pm = context.packageManager
        val info = if (file == null) NativeCarrier.installation(context,"openflux").also {
            require(it.packageName == EngineModules.packageName("openflux")); NativeCarrier.executable(context,"openflux")
        }
            else requireNotNull(pm.getPackageArchiveInfo(file.path, PackageManager.GET_META_DATA)?.applicationInfo)
        val m = requireNotNull(info.metaData)
        return EngineUpdatePolicy.source(JSONObject().put("repository", m.getString("org.mcrf.engines.source.repository"))
            .put("version", m.getString("org.mcrf.engines.source.version")).put("commit", m.getString("org.mcrf.engines.source.commit")))
    }
    fun installedSource(context: Context): String = try { metadata(context).let { "${it.version} · ${it.commit.take(12)}" } }
        catch (_: Exception) { "Источник установленного отдельного модуля не подтверждён" }
    private fun assetJson(asset: EnginePackage) = JSONObject().put("abi", asset.abi).put("version", asset.version)
        .put("url", asset.url.toString()).put("bytes", asset.bytes).put("sha256", asset.sha256).put("versionCode", asset.versionCode)
    private fun asset(context: Context): EnginePackage {
        val j = JSONObject(requireNotNull(prefs(context).getString("asset", null)))
        val deviceAbi = EnginePackage.abi(Build.SUPPORTED_ABIS.toList(), Process.is64Bit())
        val abi = j.getString("abi")
        // Read legacy receipts to reconcile a system installer already launched before upgrade.
        require(abi == deviceAbi || abi == "universal")
        val versionCode = if (j.has("versionCode")) j.getLong("versionCode").also { require(it > 0) } else null
        val a = EnginePackage(abi, j.getString("version"), URI(j.getString("url")), j.getLong("bytes"), j.getString("sha256"), "openflux", versionCode)
        require(a.bytes in 1..EnginePackage.MAX_BYTES && a.sha256.matches(Regex("[0-9a-f]{64}")) &&
            a.url.toString() == "https://github.com/${EnginePackage.REPOSITORY}/releases/download/${a.version}/${EngineModules.assetName("openflux", abi)}")
        return a
    }
    private fun revision(context: Context) = EngineUpdatePolicy.Revision(requireNotNull(prefs(context).getString("sourceVersion", null)), requireNotNull(prefs(context).getString("sourceCommit", null)))
    private fun queueDirectory(context:Context)=File(context.noBackupFilesDir.canonicalFile,"engine-update-queue")
    private fun queuedFile(context: Context): File? {
        val name = prefs(context).getString("file", null) ?: return null
        // Existing pre-upgrade queues remain valid; new downloads live outside evictable cache.
        val base=if(prefs(context).getString("fileStore",null)=="noBackup")queueDirectory(context)else context.cacheDir
        return EngineUpdateQueue.resolve(base,name)
    }
    private fun cleanupInstallerCopy(context:Context) {
        prefs(context).getString("installerFile",null)?.let {EngineUpdateQueue.resolve(context.cacheDir,it).delete()}
        check(prefs(context).edit().remove("installerFile").commit())
    }
    private fun verify(context: Context, file: File) {
        val expected = asset(context)
        MobileBetaUpdates.requireAllowed(context,expected)
        require(expected.abi!="universal" && EngineArchivePolicy.nativeAbis(file)==setOf(expected.abi)) {
            "Нужен APK OpenFlux для архитектуры устройства. Повтори проверку обновления."
        }
        require(expected.matchesInstalled(file.length()) { file.inputStream() }) { "Сохранённый APK изменён или удалён. Скачай его заново." }
        EnginePackages.verifyArchive(context, file, "openflux", expected.versionCode); EnginePackages.verifyRequirements(context, file, setOf("openflux"))
        if (metadata(context, file) != revision(context)) throw EngineUpdateUnavailable("Этот APK не собран из обнаруженного стабильного commit OpenFlux. Ожидаем публикацию совместимого модуля MCRF.")
    }
    fun check(context: Context, fetchAutomatically: Boolean = false): Boolean = run(context) {checkNow(it,fetchAutomatically)}
    internal fun checkScheduled(context:Context):EngineUpdateRun?=runOwned(context){checkNow(it,true)}
    private fun checkNow(app:Context,fetchAutomatically:Boolean) {
        if (installationPending(app)) return
        // A pending consent cannot be replaced by a periodic discovery operation.
        if (prefs(app).contains("file")) { recoverNow(app); return }
        save(app, EngineUpdatePolicy.Phase.CHECKING, "Проверяем стабильную версию и точный commit оригинального OpenFlux…")
        val tag = EngineUpdatePolicy.stableTag(JSONArray(json(URI("https://api.github.com/repos/${EngineUpdatePolicy.UPSTREAM}/releases?per_page=100"))))
        // target_commitish may be a moving branch. Resolve the tag to the actual commit instead.
        val latest = EngineUpdatePolicy.Revision(tag, JSONObject(json(URI("https://api.github.com/repos/${EngineUpdatePolicy.UPSTREAM}/commits/$tag"))).getString("sha"))
        check(prefs(app).edit().putString("sourceVersion", latest.version).putString("sourceCommit", latest.commit).putLong("checkedAt", System.currentTimeMillis()).commit())
        val installed = runCatching { metadata(app) }.getOrNull()
        if (installed != null && !EngineUpdatePolicy.needsUpdate(installed, latest)) {
            save(app, EngineUpdatePolicy.Phase.CURRENT, "Установлен стабильный OpenFlux ${installed.version} · ${installed.commit.take(12)}."); return
        }
        if(cancelled())throw InterruptedException("Проверка обновления движка отменена.")
        val beta=app.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).getBoolean(MobileBetaUpdates.KEY,false)
        val candidate = try { EnginePackages.published("openflux",beta) } catch (e: EnginePackage.Unpublished) {
            save(app, EngineUpdatePolicy.Phase.UNPUBLISHED, "Оригинальный OpenFlux: $tag · ${latest.commit.take(12)}. Совместимый отдельный APK MCRF ещё не опубликован."); return
        }
        if (prefs(app).getString("rejectedDigest", null) == candidate.sha256 && prefs(app).getString("rejectedCommit", null) == latest.commit) {
            save(app, EngineUpdatePolicy.Phase.UNPUBLISHED, "Оригинальный OpenFlux: $tag. Опубликованный APK MCRF уже проверен и содержит другой исходный commit; ждём новый совместимый пакет."); return
        }
        check(prefs(app).edit().putString("asset", assetJson(candidate).toString()).putLong("total", candidate.bytes).putLong("received", 0).commit())
        save(app, EngineUpdatePolicy.Phase.AVAILABLE, "OpenFlux $tag · ${latest.commit.take(12)}. Пакет MCRF: ${candidate.bytes} байт. Исходный commit будет проверен внутри подписанного APK.")
        if (fetchAutomatically && automaticEligible(app)) downloadNow(app)
    }
    fun download(context: Context): Boolean = run(context) { downloadNow(it) }
    private fun downloadNow(app: Context) {
        require(!prefs(app).contains("file")) { "Уже есть APK в очереди установки." }
        save(app, EngineUpdatePolicy.Phase.DOWNLOADING, "Загружаем отдельный APK и проверяем размер, SHA-256, подпись, интерфейс, ABI и исходный commit…")
        val file = EnginePackages.download(app, asset(app), { cancelled() }, { received -> prefs(app).edit().putLong("received", received).apply() })
        try {
            verify(app, file)
            retainPrevious(app)
            check(!cancelled()) { "Загрузка отменена; установленный движок сохранён." }
            val durable=EngineUpdateQueue.copyVerified(file,queueDirectory(app),asset(app)){cancelled()}
            try { check(prefs(app).edit().putString("file",durable.name).putString("fileStore","noBackup").commit()) }
            catch(e:Exception){durable.delete();throw e}
            file.delete()
            save(app, EngineUpdatePolicy.Phase.QUEUED, "APK проверен и сохранён. После отключения соединения открой обновления и подтверди установку Android.")
        } catch (e: EngineUpdateUnavailable) {
            file.delete()
            check(prefs(app).edit().putString("rejectedDigest", asset(app).sha256).putString("rejectedCommit", revision(app).commit).commit())
            save(app, EngineUpdatePolicy.Phase.UNPUBLISHED, e.message.orEmpty())
        } catch (e: Exception) { file.delete(); throw e }
    }
    private fun retainPrevious(context: Context) {
        val info = try { context.packageManager.getApplicationInfo(EngineModules.packageName("openflux"), 0) } catch (_: PackageManager.NameNotFoundException) { return }
        val original = File(info.sourceDir)
        require(original.length() in 1..EnginePackage.MAX_BYTES && info.splitSourceDirs.isNullOrEmpty()) { "Не удалось сохранить предыдущий отдельный APK. Установка отложена." }
        EnginePackages.verifyArchive(context, original, "openflux"); EnginePackages.verifyRequirements(context, original, setOf("openflux"))
        val dir = File(context.noBackupFilesDir, "engine-update-rollback").apply { require(isDirectory || mkdir()) }
        val temp = File(dir, "openflux.apk.tmp")
        try {
            original.inputStream().use { input -> java.io.FileOutputStream(temp).use { output -> input.copyTo(output); output.fd.sync() } }
            require(temp.length() == original.length())
            check(temp.renameTo(File(dir, "openflux.apk")))
        } finally { temp.delete() }
    }
    fun rollbackFile(context: Context): File? = File(context.noBackupFilesDir, "engine-update-rollback/openflux.apk").takeIf { it.isFile }
    private fun recoverNow(app: Context) {
        recoverScripts(app)
        val heldPreparation=synchronized(consentLock) {
            val pending=EngineUpdateGate.pending(app)
            if(pending?.owner=="openflux_update"&&pending.action=="apk") {
                when(EngineConsentJournal.recovery(pending.token,consentJournal(app),livePreparedToken)) {
                    EngineConsentJournal.Recovery.LIVE_PREPARATION -> {
                        save(app,EngineUpdatePolicy.Phase.CONSENT,"Проверенный APK подготовлен; ожидаем завершение текущего действия.")
                        true
                    }
                    EngineConsentJournal.Recovery.RELEASE_PREPARED -> {
                        check(EngineUpdateGate.complete(app,pending.token){true})
                        forgetConsent(app,pending.token)
                        false
                    }
                    else -> false // Missing/stale/LAUNCHING witness never authorizes barrier removal.
                }
            } else false
        }
        if(heldPreparation)return
        val mutation=EngineUpdateGate.pending(app)
        if(mutation?.let { it.owner=="engine_import" && it.action=="apk" && !confirmPendingReceipt(app) &&
                EngineUpdateGate.skipEngineImport(app,it.token,60_000L) }==true){
            save(app,EngineUpdatePolicy.Phase.IDLE,"Ожидание установщика истекло. Совместимый движок установлен.")
            return
        }
        if(mutation?.action in setOf("apk","remove")&&!confirmPendingReceipt(app)){
            synchronized(consentLock) {
                val current=EngineUpdateGate.pending(app)
                // Receipt hashing happened outside this lock. Do not publish a
                // stale phase over a replacement or a newly prepared UI owner.
                if(current!=null&&current.token==mutation?.token) {
                    val live=current.owner=="openflux_update"&&current.action=="apk"&&
                        EngineConsentJournal.recovery(current.token,consentJournal(app),livePreparedToken)==EngineConsentJournal.Recovery.LIVE_PREPARATION
                    val operation=if(current.action=="remove")"удаления"else"установки"
                    if(live)save(app,EngineUpdatePolicy.Phase.CONSENT,"Проверенный APK подготовлен; ожидаем завершение текущего действия.")
                    else save(app,EngineUpdatePolicy.Phase.INSTALLING,"Ожидаем точную квитанцию $operation или системный результат отмены. Соединение защищено общим межпроцессным барьером.")
                }
            }
            return
        }
        val file = queuedFile(app)
        if(mutation?.action=="remove"){
            EngineUpdateSchedule.schedule(app)
            if(file==null){save(app,EngineUpdatePolicy.Phase.IDLE,"Удаление отдельного модуля подтверждено. Сохранённые подключения остаются в каталоге.");return}
        }
        if (file != null && EnginePackages.exactInstalledReceipt(app, asset(app))) {
            file.delete();cleanupInstallerCopy(app);check(prefs(app).edit().remove("file").remove("fileStore").commit())
            save(app, EngineUpdatePolicy.Phase.INSTALLED, "Установка подтверждена точным SHA-256 APK. Работоспособность соединения проверяется отдельным подключением.")
        } else if (file != null && asset(app).let {it.abi=="universal"||!MobileBetaUpdates.allows(app,it)}) {
            require(file.delete()||!file.exists())
            cleanupInstallerCopy(app)
            check(prefs(app).edit().remove("file").remove("fileStore").remove("asset").commit())
            save(app,EngineUpdatePolicy.Phase.IDLE,"Повтори проверку обновления OpenFlux для архитектуры устройства.")
        } else if (file != null) {
            verify(app, file)
            save(app, EngineUpdatePolicy.Phase.QUEUED, "Проверенный APK ожидает подтверждения. Отмена установщика сохраняет очередь.")
        } else if (snapshot(app).phase in setOf(EngineUpdatePolicy.Phase.CHECKING, EngineUpdatePolicy.Phase.DOWNLOADING, EngineUpdatePolicy.Phase.INSTALLING)) {
            save(app, EngineUpdatePolicy.Phase.ERROR, "Операция прервана. Повтори проверку или загрузку; установленный движок не заменён автоматически.")
        }
    }
    fun recover(context: Context): Boolean {
        scheduleInstallerResults(context.applicationContext)
        return run(context) { recoverNow(it) }
    }
    /** Must run off the UI thread; caller checks its active/foreground state again before launch. */
    data class PreparedConsent(val file:File,val token:String)
    fun consentFile(context: Context, active: Boolean): PreparedConsent? {
        if (active) { save(context, EngineUpdatePolicy.readyPhase(true), "Установка отложена до отключения VPN/прокси и завершения замера."); return null }
        check(!busy.get()) { "Дождись завершения проверки обновления." }
        val file = queuedFile(context) ?: return null
        verify(context, file)
        val expected=asset(context)
        val lease=synchronized(consentLock){EngineUpdateGate.beginMutation(context,"openflux_update","apk","openflux",expected.sha256,expected.bytes)}
            ?: run{
                // A second view owns no token and must not turn an outstanding
                // installer's WAIT state back into an installable queue.
                synchronized(consentLock) {
                    if(EngineUpdateGate.pending(context)==null)
                        save(context,EngineUpdatePolicy.Phase.QUEUED,"Движок занят соединением, замером или другой установкой. APK сохранён.")
                }
                return null
            }
        try {
        cleanupInstallerCopy(context)
        // Existing provider exposes only a read-only cache URI. Durable bytes remain until exact installed receipt.
        val installer=EngineUpdateQueue.copyVerified(file,context.cacheDir,asset(context))
        try {check(prefs(context).edit().putString("installerFile",installer.name).commit())}
        catch(e:Exception){installer.delete();throw e}
        synchronized(consentLock) {
            check(EngineUpdateGate.pending(context)?.token==lease.pending.token)
            check(prefs(context).edit().putString("consentJournal",EngineConsentJournal.Entry(lease.pending.token,EngineConsentJournal.Stage.PREPARED).encode()).commit())
            livePreparedToken=lease.pending.token
            save(context, EngineUpdatePolicy.readyPhase(false), "Подтверди установку отдельного модуля в системном окне Android.")
        }
        return PreparedConsent(installer,lease.pending.token)
        }catch(e:Exception){
            synchronized(consentLock){
                if(EngineUpdateGate.complete(context,lease.pending.token){true})forgetConsent(context,lease.pending.token)
            }
            throw e
        }
    }
    fun installing(context: Context,expectedToken:String):Int = synchronized(consentLock) {
        val pending=requireNotNull(EngineUpdateGate.pending(context));require(pending.owner=="openflux_update"&&pending.action=="apk"&&pending.token==expectedToken)
        require(EngineConsentJournal.mayAbort(expectedToken,consentJournal(context))&&livePreparedToken==expectedToken)
        MobileBetaUpdates.requireAllowed(context,asset(context))
        // Commit BEFORE the external call; crashes after this point keep the durable barrier.
        check(prefs(context).edit().putString("consentJournal",EngineConsentJournal.Entry(expectedToken,EngineConsentJournal.Stage.LAUNCHING).encode()).commit())
        livePreparedToken=null
        save(context, EngineUpdatePolicy.Phase.INSTALLING, "Ожидаем результат Android. Принятие обновления подтверждается точным SHA-256 установленного APK.")
        pending.requestCode
    }
    @Synchronized fun cancel(context: Context): Boolean = synchronized(consentLock) {
        if (busy.get()) { stopDownload(); return@synchronized false }
        if (snapshot(context).phase == EngineUpdatePolicy.Phase.INSTALLING) return@synchronized false
        abortPreparedConsent(context)
        if(EngineUpdateGate.pending(context)!=null)return@synchronized false // Unknown/outstanding installer is not cancelled by a UI phase.
        queuedFile(context)?.delete();cleanupInstallerCopy(context);check(prefs(context).edit().remove("file").remove("fileStore").remove("asset").commit())
        save(context, EngineUpdatePolicy.Phase.IDLE, "Очередь обновления очищена. Установленный движок сохранён."); true
    }
}
