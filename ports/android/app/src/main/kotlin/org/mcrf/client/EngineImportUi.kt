package org.mcrf.client

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One dialog for paste/QR/file/subscription, required engine size, download and acceptance. */
class EngineImportUi internal constructor(
    private val activity: MainActivity,
    private val readVkAccountStatus: () -> VkRelayAccount.Status
) {
    constructor(activity: MainActivity) : this(activity, {
        VkRelayAccount(AndroidDeployStore(activity.applicationContext)).status()
    })
    class State(@Volatile var source: String) {
        var prepareOnOpen = false
        internal var pairedTvProfile: TvTransferredProfile? = null
        internal var karingBackupAddress: java.net.URI? = null
        @Volatile internal var karingBackupSummary = ""
        @Volatile internal var karingRestore: KaringBackupTransfer.Prepared? = null
        @Volatile var basePlan:ImportPlan?=null
        @Volatile var baseSource=""
        @Volatile var csqttChoices:Map<String,String> = emptyMap()
        @Volatile var routingChoices:Map<String,String> = emptyMap()
        var subscriptionAgents:Map<String,String> = emptyMap()
        var subscriptionDeviceHeaders:Map<String,Boolean> = emptyMap()
        @Volatile internal var largeProfileChoices:Map<String,Boolean> = emptyMap()
        @Volatile internal var largeProfile:ServerImport.Server?=null
        @Volatile var routingRequired:List<ServerImport.Server> = emptyList()
        @Volatile var csqttRequired:List<ServerImport.Server> = emptyList()
        @Volatile internal var vkImportCandidates:List<ServerImport.Server> = emptyList()
        internal var teamsVk = true
        internal var anonymousVk = false
        internal var existingCallViaVk = false
        internal var replaceVkCalls = false
        internal var generatedVkCalls: List<String> = emptyList()
        @Volatile var csqttDetected=""
        @Volatile var phase = "input"
        @Volatile var plan: ImportPlan? = null
        @Volatile var asset: EnginePackage? = null
        @Volatile internal var manualDownload: EnginePackage? = null
        @Volatile var assets: List<EnginePackage> = emptyList()
        var requestedEngine:String?=null
        var requestedUpdates:Set<String>?=null
        val moduleOnly get()=requestedEngine!=null||requestedUpdates!=null
        var checkForUpdate=false
        var abiReplacement=false
        var downloadApproved=false
        var automaticInstall=false
        var stopDeadline=0L
        var permissionDownloadApproved=false
        internal val permissionReturn=EngineInstallPermission.ReturnGate()
        var batchInstall=false
        var installRequest=0
        @Volatile var file: File? = null
        @Volatile var missing: Set<String> = emptySet()
        @Volatile var received = 0L
        @Volatile var error = ""
        @Volatile var count = 0
        val cancelled = AtomicBoolean(false)

        internal fun installerRejected(reason: String) {
            automaticInstall = false
            stopDeadline = 0
            error = reason
            phase = "install-rejected"
        }

        internal fun restageMissingArchive(): Boolean {
            if (file?.isFile == true) return false
            file = null
            received = 0
            downloadApproved = false
            automaticInstall = false
            stopDeadline = 0
            error = "Android очистил временный APK. Загрузите движок ещё раз."
            phase = "download-ready"
            return true
        }
    }
    var state: State? = null; private set
    private var dialog: AlertDialog? = null
    private var updateVisibleVkAccount: (() -> Unit)? = null
    internal fun vkLoginReturned() { updateVisibleVkAccount?.invoke() }
    internal fun cancelForProcessRecovery() {
        val pending=state?:return
        // An accepting profile write and Android's installer have their own
        // completion barriers; cancelling UI never tears those leases down.
        if(pending.phase=="accepting")return
        if(pending.phase=="installing") {
            pending.automaticInstall=false
            pending.batchInstall=false
            return
        }
        pending.cancelled.set(true)
        state=null
        dialog?.dismiss()
    }
    private data class InstallerResult(
        val request:Int,val code:Int,val legacyStatus:Int?,val sessionStatus:Int?,val verification:Int?
    ) {
        val terminalCode:Int get()=EngineImportPresentation.terminalResult(code,legacyStatus,sessionStatus,verification)
    }
    private var installerResultBeforeAttach: InstallerResult? = null
    private var ownerResumed=false
    private var checkingReceiptRequest = 0
    private var checkingManualDownload: EnginePackage? = null
    private fun installEvent(pending:State,detail:String) {
        val asset=pending.asset
        val identity=asset?.let { "${it.engine ?: "aggregate"} · APK ${it.versionCode ?: "не указан"} · ${it.abi} · ${it.bytes} байт" }
            ?: pending.requestedEngine ?: "подбор движков"
        ClientEvents.record(activity,"Установка движка","$identity · $detail")
    }
    private val handler = Handler(Looper.getMainLooper())
    fun show(initial: String, prepareImmediately: Boolean = false) {
        if (state != null) return
        val source=initial.trim()
        if (ConfigShareUi.isTransferLink(source)) {
            activity.importDialog(source)
            return
        }
        if(CompatibilityImportEncrypted.isEncrypted(source)){
            CompatibilityImportUi.importEncrypted(activity,source){plain->show(plain,prepareImmediately)}
            return
        }
        attach(State(initial).apply { prepareOnOpen = prepareImmediately })
    }
    internal fun showTvProfile(profile: TvTransferredProfile) {
        if (state != null) return
        attach(State("").apply {
            pairedTvProfile = profile
            prepareOnOpen = true
        })
    }
    internal fun showKaringBackup(link: String) {
        if (state != null) return
        if (activity.active() || activity.probing()) {
            activity.alert("Импорт из Karing", "Сначала остановите подключение и замеры серверов.")
            return
        }
        val address = try { KaringBackupLink.address(link) } catch (error: IllegalArgumentException) {
            activity.alert("Импорт из Karing", error.message.orEmpty())
            return
        }
        attach(State("").apply { karingBackupAddress = address })
    }
    fun showEngine(kind:String,checkForUpdate:Boolean=false){
        require(kind in EngineModules.allKinds);val updateRequested=checkForUpdate;if(state==null)attach(State("").apply {requestedEngine=kind;this.checkForUpdate=updateRequested;prepareOnOpen=true})
    }
    fun showEngines(kinds:Set<String>){
        require(kinds.isNotEmpty()&&kinds.all {it in EngineModules.allKinds})
        if(state==null)attach(State("").apply {
            requestedUpdates=kinds.toCollection(linkedSetOf())
            batchInstall=true
            prepareOnOpen=true
        })
    }
    private fun required(pending:State):Set<String> {
        pending.requestedUpdates?.let {return it}
        pending.requestedEngine?.let {return setOf(it)}
        val plan=pending.plan?:return emptySet()
        val hasWg=plan.entries.any {WgAddonPolicy.isWireGuard(it.protocol)}
        if(!hasWg)return plan.engines
        val singBox=try {EngineUpdatePrimary.installation(activity,"sing-box");true}
            catch(_:android.content.pm.PackageManager.NameNotFoundException){false}
        return if(singBox)plan.engines else plan.engines+WgAddonPolicy.KIND
    }
    fun showUpdates(assets:List<EnginePackage>,abiReplacement:Boolean=false){
        require(assets.isNotEmpty()&&assets.all {it.engine in EngineModules.allKinds})
        if(state!=null)return
        attach(State("").apply {requestedUpdates=assets.mapTo(linkedSetOf()){requireNotNull(it.engine)};this.assets=assets;asset=assets.first();missing=requestedUpdates!!;phase="download-ready";this.abiReplacement=abiReplacement})
    }
    private fun missing(pending:State):Set<String> = (if(pending.moduleOnly)required(pending).filterTo(linkedSetOf()){kind->
        !try{val name=EngineModules.installation(activity,kind).packageName;(name==EngineModules.packageName(kind)||(name==BsEngineContract.PACKAGE&&kind in BsEngineContract.engines))&&EnginePackages.missing(activity,setOf(kind)).isEmpty()}catch(_:Exception){false}
    }else EnginePackages.missing(activity,required(pending)))+
        (if(pending.moduleOnly||pending.abiReplacement)pending.assets.filter {asset->required(pending).any{BsEngineContract.covers(asset.engine,it)}}
            .filterNot {EnginePackages.installed(activity,it)}.mapNotNull {it.engine}else emptyList())+
        pending.plan?.entries.orEmpty().mapNotNull {it.carrier}.flatMap {EnginePackages.missingForProfile(activity,it)}+
        (if(pending.plan?.entries.orEmpty().any {XrayFullProfile.contains(it.configuration)}&&
            !XrayFullProfile.moduleReady(activity))setOf(ClientXrayPrimaryIdentity.KIND)else emptySet())
    private fun installed(pending:State, completedRequest: Int?){
        if(pending.phase=="checking-install")return
        pending.phase="checking-install"
        val executor=Executors.newSingleThreadExecutor()
        executor.execute {try {
            EngineUpdates.confirmPendingReceipt(activity)
            if (completedRequest != null) {
                // The durable result worker retries verification of this Android callback.
                val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
                while (EngineUpdateGate.pending(activity)?.requestCode == completedRequest) {
                    if (pending.cancelled.get()) return@execute
                    if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                        pending.error = "Android завершил установку. MCRF пока не удалось подтвердить нужную версию APK."
                        installEvent(pending,"Ошибка подтверждения: Android сообщил успех, точный APK ещё не виден · запрос=$completedRequest")
                        pending.phase = "error"
                        return@execute
                    }
                    Thread.sleep(300)
                }
            }
            val remaining=missing(pending)
            if(pending.cancelled.get())return@execute
            pending.missing=remaining
            if(remaining.isEmpty()){
                installEvent(pending,"Успешно: нужный движок доступен; Android запрос=${completedRequest ?: "нет"}")
                pending.phase="accept-ready"
            }
            else {
                val next=pending.assets.firstOrNull {asset->remaining.any{BsEngineContract.covers(asset.engine,it)}}
                if(next!=null&&next!=pending.asset){pending.file?.delete();pending.file=null;pending.asset=next;pending.received=0;pending.phase="download-ready"}
                else if(completedRequest!=null&&pending.asset?.let {EnginePackages.exactInstalledReceipt(activity,it)}==true) {
                    pending.error="Android установил этот APK. Движок недоступен для запуска. Проверьте, включён ли он в настройках Android, и совместима ли его версия с MCRF."
                    installEvent(pending,"Ошибка проверки движка: точный APK установлен, но MCRF не может его запустить · запрос=$completedRequest")
                    pending.phase="error"
                } else pending.phase="install-ready"
            }
        }catch(error:Exception){
            if(pending.cancelled.get())return@execute
            pending.error="Не удалось подтвердить установку нужной версии движка. Подключения не добавлены."
            installEvent(pending,"Ошибка проверки установленного APK · запрос=${completedRequest ?: "нет"} · ${error.javaClass.simpleName}")
            pending.phase="error"
        }
        finally{executor.shutdown()}}
    }
    private fun permissionReturned(pending:State,allowed:Boolean) {
        pending.automaticInstall=allowed&&pending.downloadApproved
        pending.phase=EngineInstallPermission.resumePhase(allowed,pending.file?.isFile==true)
        installEvent(pending,if(allowed)"Android разрешил установку из этого источника" else "Установка не началась: Android не выдал разрешение для этого источника")
        if(!allowed)pending.downloadApproved=false
    }
    fun attach(pending: State) = with(activity) {
        state = pending
        val karing = pending.karingBackupAddress
        installerResultBeforeAttach?.takeIf { it.request == pending.installRequest }?.let { result ->
            installerResultBeforeAttach = null
            handleInstallResult(pending, result)
        }
        // Retained state may attach after onResume while the catalogue loads.
        if(ownerResumed)resumed()
        // Permission return can arrive via the result callback or an OEM onResume.
        val input = editor("HTTPS-подписка, ссылки или конфигурация").apply { tag="subscription-import-source";minLines = 4; maxLines = 8; setText(pending.source) }
        val message = text("", 13, Loft.MUTED)
        val progress = ProgressBar(this@with, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val holder = LinearLayout(this@with).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(8))
            pending.pairedTvProfile?.let {
                addView(text(it.name, 18, Loft.INK), space(0, 8))
                addView(text("Если подключение уже есть, его настройки будут обновлены после подтверждения.", 12, Loft.MUTED), space(0, 8))
            }
            addView(input); addView(message, space(12, 8)); addView(progress, LinearLayout.LayoutParams(-1, dp(8)))
        }
        val deviceAbi = runCatching {
            EnginePackage.abi(android.os.Build.SUPPORTED_ABIS.toList(), android.os.Process.is64Bit())
        }.getOrNull()
        val manualDetails = text("", 12, Loft.MUTED).apply { visibility = View.GONE }
        holder.addView(manualDetails, space(8, 4))
        fun manualAsset(): EnginePackage? {
            if (deviceAbi == null || karing != null || pending.phase !in
                setOf("error", "permission-denied", "install-rejected", "installer-busy")) return null
            val selected = pending.asset ?: pending.requestedEngine?.let { EnginePackages.knownAsset(it, deviceAbi) }
            return selected?.takeIf { it.manualDownloadUrl(deviceAbi) != null && MobileBetaUpdates.allows(this@with, it) }
        }
        fun openManualDownload() {
            val selected = manualAsset() ?: return
            val url = selected.manualDownloadUrl(requireNotNull(deviceAbi)) ?: return
            try {
                if(selected.engine==ClientXrayPrimaryIdentity.KIND)ClientXrayPrimaryReceipt.remember(this@with,selected)
                pending.manualDownload = selected
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: android.content.ActivityNotFoundException) {
                pending.manualDownload = null
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("APK движка MCRF", url.toString()))
                toast("Ссылка на APK скопирована")
            } catch (_: IllegalStateException) {
                alert("Установка Xray","Не удалось сохранить квитанцию каталога.")
            }
        }
        var displayedManualAsset: EnginePackage? = null
        val csqttRow=LinearLayout(this@with).apply {
            orientation=LinearLayout.VERTICAL;visibility=View.GONE;tag="import-csqtt-versions"
        }
        var csqttRendered=""
        fun renderCsqtt(){
            val choosing=pending.phase in setOf("csqtt-version","routing-choice")
            val versionIds=pending.csqttRequired.mapTo(hashSetOf()){it.id}
            val routingIds=pending.routingRequired.mapTo(hashSetOf()){it.id}
            val entries=(pending.routingRequired+pending.csqttRequired).distinctBy{it.id}
            val token=if(choosing)entries.joinToString("|"){"${it.id}:${it.id in versionIds}:${it.id in routingIds}"}else pending.csqttDetected
            if(token!=csqttRendered){
                csqttRendered=token;csqttRow.removeAllViews();updateVisibleVkAccount=null
                if(choosing){
                    if(pending.vkImportCandidates.isNotEmpty()) {
                        csqttRow.addView(text("Аккаунт VK",14,Loft.INK),space(12,4))
                        val status=text("Проверяем привязку VK…",13,Loft.MUTED).apply {
                            tag="import-vk-account-status"
                        }
                        csqttRow.addView(status,space(0,4))
                        val link=button("Привязать VK",false).apply {
                            tag="import-vk-account-link"
                            setOnClickListener {
                                if(state===pending&&status.isAttachedToWindow&&pending.phase in setOf("csqtt-version","routing-choice")) {
                                    startActivityForResult(Intent(this@with,VkRelayLoginActivity::class.java),VkRelayLoginActivity.REQUEST)
                                }
                            }
                        }
                        csqttRow.addView(link,space(8,12))
                        var statusRequest=0
                        fun refreshStatus() {
                            if(state!==pending||!status.isAttachedToWindow)return
                            val request=++statusRequest
                            AndroidDeployIo.submit(readVkAccountStatus) { result ->
                                if(request==statusRequest&&state===pending&&status.isAttachedToWindow) {
                                    status.text=result.fold(
                                        onSuccess={when(it){
                                            VkRelayAccount.Status.SIGNED_OUT -> "Аккаунт VK не привязан"
                                            VkRelayAccount.Status.LINKED -> "Аккаунт VK привязан"
                                            VkRelayAccount.Status.SIGN_IN_REQUIRED -> "Нужно снова войти в VK"
                                        }},
                                        onFailure={"Не удалось проверить привязку VK"}
                                    )
                                    link.text=when(result.getOrNull()){
                                        VkRelayAccount.Status.SIGN_IN_REQUIRED -> "Войти снова"
                                        VkRelayAccount.Status.LINKED -> "Сменить аккаунт VK"
                                        else -> "Привязать VK"
                                    }
                                }
                            }
                        }
                        updateVisibleVkAccount=::refreshStatus
                        status.post {
                            if(statusRequest==0)refreshStatus()
                        }
                        val guestAvailable = pending.vkImportCandidates.all(ConnectionEdits::supportsAnonymousVk)
                        val accountJoinAvailable = pending.vkImportCandidates.isNotEmpty() &&
                            pending.vkImportCandidates.all { candidate ->
                                VkCallTurnWire.capability(candidate.protocol) != null && ConnectionEdits.supportsAnonymousVk(candidate)
                            }
                        csqttRow.addView(text("Способ подключения БС",14,Loft.INK),space(6,4))
                        val modes = android.widget.RadioGroup(this@with).apply {
                            tag = "import-vk-anonymous"
                            orientation = LinearLayout.VERTICAL
                        }
                        fun mode(label:String):Int = View.generateViewId().also { id ->
                            modes.addView(android.widget.RadioButton(this@with).apply {
                                this.id = id
                                text = label
                                minHeight = dp(48)
                            })
                        }
                        val teams = mode("VK Teams")
                        val linked = if(accountJoinAvailable) mode("Через VK") else mode("Как указано в ссылке")
                        val guest = if(guestAvailable) mode("Анонимно") else View.NO_ID
                        modes.check(when {
                            pending.teamsVk -> teams
                            pending.anonymousVk && guest != View.NO_ID -> guest
                            else -> linked
                        })
                        modes.setOnCheckedChangeListener { _, id ->
                            pending.teamsVk = id == teams
                            pending.anonymousVk = id == guest && guest != View.NO_ID
                            pending.existingCallViaVk = id == linked && accountJoinAvailable
                        }
                        csqttRow.addView(modes,space(0,4))
                         if(!guestAvailable)csqttRow.addView(text("Для анонимного входа нужны ссылки на звонки в каждом добавляемом подключении.",
                            12,Loft.MUTED),space(0,4))
                        csqttRow.addView(text(if(accountJoinAvailable) "Для входа через VK нужен обновлённый модуль."
                            else "Вход в исходный звонок через привязанный VK пока недоступен для этой группы.",
                            12,Loft.MUTED),space(4,8))
                        if((pending.plan?:pending.basePlan)?.subscriptions?.isEmpty()==true) {
                            val account=VkRelayAccount(AndroidDeployStore(this@with))
                            val count=text("Создано звонков: ${pending.generatedVkCalls.size}",12,Loft.MUTED)
                            val generator=VkManualCallsUi.generator(this@with,account,{state===pending&&status.isAttachedToWindow}) {created->
                                pending.generatedVkCalls=VkHashPool.append(pending.generatedVkCalls,created)
                                count.text="Создано звонков: ${pending.generatedVkCalls.size}"
                            }
                            val replacement=LinearLayout(this@with).apply {
                                orientation=LinearLayout.VERTICAL
                                addView(generator)
                                addView(count)
                                visibility=if(pending.replaceVkCalls)View.VISIBLE else View.GONE
                            }
                            csqttRow.addView(android.widget.CheckBox(this@with).apply {
                                text="Не брать звонки из ссылки"
                                tag="import-vk-replace-calls"
                                minHeight=dp(48)
                                isChecked=pending.replaceVkCalls
                                setOnCheckedChangeListener {_,checked->
                                    pending.replaceVkCalls=checked
                                    replacement.visibility=if(checked)View.VISIBLE else View.GONE
                                }
                            })
                            csqttRow.addView(replacement)
                        }
                    }
                    entries.forEach {entry->
                        csqttRow.addView(text(entry.name,14,Loft.INK),space(12,4))
                        if(entry.carrier?.let(VkTeamsProfile::uses)==true) {
                            csqttRow.addView(text("VK Teams · аккаунт и ссылка на звонок не нужны",12,Loft.MUTED),space(0,4))
                        }
                        val needsVersion=CsqttImportResolution.ambiguous(entry)
                        if(entry.id in versionIds){
                            val generations=linkedMapOf<String,String>().apply {
                                putAll(CsqttImportResolution.choices(entry))
                            }
                            val keys=generations.keys.toList()
                            val current=pending.csqttChoices[entry.id]?:CsqttImportResolution.initialChoice(entry)
                            val visibleKeys=if(needsVersion) listOf("")+keys else keys
                            val labels=visibleKeys.map {generations[it]?:"Выберите поколение CSQTT"}
                            csqttRow.addView(HomeUiControls.selector(this@with,labels,visibleKeys.indexOf(current).coerceAtLeast(0)){index->
                                val chosen=visibleKeys[index]
                                pending.csqttChoices=if(chosen.isEmpty()) pending.csqttChoices-entry.id
                                    else pending.csqttChoices+(entry.id to chosen)
                             }.apply {tag="import-csqtt-version.${entry.id}"})
                        }
                    }
                    val plan = pending.plan?:pending.basePlan
                    val remaining = routingIds.toMutableSet()
                    fun routingPicker(label:String, ids:List<String>, tagId:String) {
                        if(ids.isEmpty())return
                        csqttRow.addView(text(label,14,Loft.INK),space(12,4))
                        val standalone=entries.filter {it.id in ids&&XrayFullProfile.localRoutingOnly(it.configuration)}.map {it.id}
                        val unavailable=ids.filter {it in plan?.unavailableRouting.orEmpty()}
                        val locked = (unavailable+standalone).distinct()
                        pending.routingChoices += locked.associateWith { "mcrf" }
                        val editable = ids - locked.toSet()
                        if(unavailable.isNotEmpty()){
                            csqttRow.addView(text("Только правила MCRF для подключений с недоступными правилами",13,Loft.MUTED),space(0,4))
                        }
                        if(standalone.isNotEmpty())csqttRow.addView(text(ServerRoutingMode.standaloneUriReason,13,Loft.MUTED),space(0,4))
                        if(editable.isEmpty())return
                        val fullProfiles=entries.filter {it.id in editable&&XrayFullProfile.contains(it.configuration)}
                        val choices = if(fullProfiles.isNotEmpty())ServerRoutingMode.fullProfileChoices else ServerRoutingMode.choices
                        if(fullProfiles.isNotEmpty())csqttRow.addView(text(
                            "${fullProfiles.size} подключений · ${XrayFullProfile.ruleSetCount(fullProfiles)} наборов правил. Общие наборы сохраняются один раз. Полный импорт требует совместимый основной движок Xray и может занять больше времени.",13,Loft.MUTED),space(0,8))
                        val keys = choices.keys.toList()
                        val selected = pending.routingChoices[editable.first()]?.takeIf {it in keys} ?: if(fullProfiles.isNotEmpty())"server"else"mcrf_first"
                        pending.routingChoices += editable.associateWith { selected }
                        csqttRow.addView(HomeUiControls.selector(this@with,choices.values.toList(),keys.indexOf(selected)){index->
                            pending.routingChoices += editable.associateWith { keys[index] }
                        }.apply { tag="import-routing-rules.$tagId" })
                    }
                    plan?.subscriptions?.values?.forEachIndexed { index, subscription ->
                        val ids = subscription.servers.map { it.id }.distinct().filter { remaining.remove(it) }
                        routingPicker("Правила подписки ${index + 1}", ids, "subscription-$index")
                    }
                    entries.filter { it.id in remaining }.forEach { entry ->
                        routingPicker(entry.name, listOf(entry.id), entry.id)
                    }
                }else if(pending.csqttDetected.isNotEmpty())csqttRow.addView(text(pending.csqttDetected,12,Loft.MUTED))
            }
            csqttRow.visibility=if(!pending.moduleOnly&&(choosing||pending.csqttDetected.isNotEmpty()))View.VISIBLE else View.GONE
        }
        holder.addView(csqttRow,1)
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { if (pending.phase in setOf("input", "error","csqtt-version","routing-choice")) {
                pending.source=s.toString();pending.basePlan=null;pending.plan=null;pending.baseSource="";pending.largeProfileChoices=emptyMap();pending.largeProfile=null;pending.csqttChoices=emptyMap();pending.csqttRequired=emptyList();pending.routingChoices=emptyMap();pending.routingRequired=emptyList();pending.vkImportCandidates=emptyList();pending.teamsVk=true;pending.anonymousVk=false;pending.existingCallViaVk=false;pending.replaceVkCalls=false;pending.generatedVkCalls=emptyList();pending.csqttDetected="";pending.phase="input"
            } }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        val moduleOnly=pending.moduleOnly
        val bsStorage by lazy {
            val legacy = BsEngineContract.engines.map(EngineModules::packageName).distinct()
                .sumOf { BsEngineMigration.installedApkBytes(this@with, it) }
            val current = BsEngineMigration.installedApkBytes(this@with, BsEngineContract.PACKAGE)
            legacy to current
        }

        val window = ThemedDialogBuilder(this@with, singleRowActions = true)
            .setTitle(if(karing!=null) "Импорт из Karing" else if(pending.batchInstall) "Установить ${required(pending).size} движка" else if(moduleOnly) "Добавить движок" else "Добавить подключения")
            .setView(ScrollView(this@with).apply { addView(holder) })
            .setNegativeButton("Отмена", null)
            .setNeutralButton("Скачать вручную", null)
            .setPositiveButton("Добавить", null)
            .create()
        dialog = window
        fun background(operation: () -> Unit) {
            val executor = Executors.newSingleThreadExecutor()
            executor.execute {
                try { operation() } catch (error: Exception) {
                    pending.file?.delete(); pending.file = null
                    val phase = pending.phase
                    pending.error = when {
                        (moduleOnly && phase == "preparing") || phase == "downloading" -> {
                            val stage = if (phase == "downloading") "Загрузка и проверка APK" else "Каталог движков"
                            val reason = when (error) {
                                is java.net.UnknownHostException -> "DNS не разрешил адрес GitHub."
                                is javax.net.ssl.SSLException -> "Не удалось установить защищённое соединение с GitHub."
                                is java.net.SocketTimeoutException -> "Истекло время ожидания ответа GitHub."
                                is java.net.ConnectException -> "Не удалось подключиться к GitHub."
                                is IllegalArgumentException -> ImportFailure.describe(error, phase)
                                else -> "Не удалось получить или проверить пакет. Проверьте доступность GitHub и повторите."
                            }
                            val safeLogReason = if (error is EnginePackage.Unpublished) {
                                "Совместимый пакет ещё не опубликован. Установленный движок сохранён."
                            } else if (error is IllegalArgumentException &&
                                !reason.matches(Regex("""GitHub не отдал (каталог движков|APK движка) \(HTTP [0-9]{3}\)\.""")))
                                "Пакет или данные каталога не прошли проверку." else reason
                            ClientEvents.record(this@with, "Ошибка", "$stage: $safeLogReason")
                            "$stage: $reason"
                        }
                        else -> ImportFailure.describe(error, phase)
                    }
                    if(moduleOnly||phase=="downloading")installEvent(pending,"Ошибка · этап=$phase · исключение=${error.javaClass.simpleName}")
                    pending.phase = when(error){is LargeProfileImport.Required->"large-profile";is LargeProfileImport.Empty->"nothing-selected";is CsqttImportResolution.Required->"csqtt-version";is ServerRoutingMode.Required->"routing-choice";else->"error"}
                } finally {
                    if (pending.cancelled.get()) pending.file?.delete()
                    executor.shutdown()
                }
            }
        }
        fun accept() {
            pending.phase = "accepting"
            val context = applicationContext; val connections = catalogue
            val probePossible=!active()&&ProbeCoordinator.measurements==null
            background {
                val plan = requireNotNull(pending.plan)
                require(missing(pending).isEmpty()) { "Пакет не установлен или не поддерживает эти движки. Подключения не добавлены." }
                require(pending.assets.all {EnginePackages.installed(context,it)}) { "Установка нужной версии движка не подтверждена. Подключения не добавлены." }
                if (!pending.cancelled.get()) {
                    val restore = pending.karingRestore
                    if (restore != null) {
                        try {
                            ConfigShare.applyImport(context, restore.change)
                        } catch (error: Exception) {
                            // A retry must preview the archive against the latest local generation.
                            pending.basePlan = null
                            pending.karingRestore = null
                            throw error
                        }
                        pending.count = restore.imported
                    } else {
                        val requested = if(pending.existingCallViaVk) pending.vkImportCandidates
                            .filter { VkCallTurnWire.capability(it.protocol)!=null }
                            .mapTo(hashSetOf()) { plan.importedEntryId(it.id) } else emptySet()
                        pending.count = plan.commit(connections)
                        if(requested.isNotEmpty()) {
                            val account = VkRelayAccount(AndroidDeployStore(context))
                            plan.entries.filter { it.id in requested }.mapNotNull { it.carrier }.forEach {
                                account.setExistingCallConsent(it,true)
                            }
                        }
                    }
                    pending.phase = "done"
                    // Import completion and list refresh do not wait for network, CAPTCHA or timeouts.
                    CsqttAutoRuntime.schedule(context,plan.entries.mapNotNull {it.carrier},probePossible) {active()||ProbeCoordinator.measurements!=null}
                }
            }
        }
        fun requestInstallPermission() {
            pending.permissionDownloadApproved=pending.downloadApproved
            pending.error=""
            pending.phase="permission"
            pending.permissionReturn.launched()
            try {
                startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")), 9)
            } catch (_:Exception) {
                pending.permissionReturn.consume(false)
                permissionReturned(pending,false)
                pending.error="Не удалось открыть настройки Android. Разрешите установку из этого источника для MCRF в настройках приложений и нажмите «Повторить»."
            }
        }
        fun rejectDisabledBeta():Boolean {
            val asset=pending.asset?:return false
            if(MobileBetaUpdates.allows(this@with,asset))return false
            pending.file?.delete();pending.file=null
            pending.automaticInstall=false;pending.downloadApproved=false;pending.stopDeadline=0
            pending.error=MobileBetaUpdates.DISABLED;pending.phase="error"
            return true
        }
        fun download() {
            if(rejectDisabledBeta())return
            pending.error=""
            pending.downloadApproved=true;pending.automaticInstall=true
            // Ask before downloading APK bytes, including every package in a batch.
            if(!packageManager.canRequestPackageInstalls()){requestInstallPermission();return}
            pending.phase="downloading";val context=applicationContext
            installEvent(pending,"Начата загрузка APK")
            background {
                pending.file=EnginePackages.download(context,requireNotNull(pending.asset),{pending.cancelled.get()||!MobileBetaUpdates.allows(context,requireNotNull(pending.asset))},{pending.received=it})
                EnginePackages.verifyRequirements(context,requireNotNull(pending.file),setOf(requireNotNull(pending.asset?.engine)))
                if(pending.abiReplacement)EnginePackages.verifyAbiReplacement(context,requireNotNull(pending.file),requireNotNull(pending.asset))
                installEvent(pending,"APK получен; размер, SHA-256, подпись и требования движка подтверждены")
                pending.phase="install-ready"
            }
        }
        fun install() {
            if(rejectDisabledBeta())return
            // Import needs a verified compatible runtime, not the catalogue's
            // exact APK. An explicit module update still requires its receipt.
            if(!pending.moduleOnly&&!pending.abiReplacement&&missing(pending).isEmpty()){
                installEvent(pending,"Совместимый движок уже установлен. Дополнительная установка для импорта не нужна.")
                installed(pending,null)
                return
            }
            // Permission can be revoked while downloading or while installation is deferred.
            if(!packageManager.canRequestPackageInstalls()){requestInstallPermission();return}
            if(pending.restageMissingArchive())return
            val file = requireNotNull(pending.file)
            if(active()||ProbeCoordinator.measurements!=null){pending.phase="deferred-install";return}
            EnginePackages.verifyArchive(this@with,file,pending.asset?.engine,pending.asset?.versionCode)
            EnginePackages.verifyRequirements(this@with,file,required(pending).filterTo(linkedSetOf()){BsEngineContract.covers(pending.asset?.engine,it)})
            val expected=requireNotNull(pending.asset)
            if(expected.engine==ClientXrayPrimaryIdentity.KIND&&pending.plan?.entries.orEmpty().any {XrayFullProfile.contains(it.configuration)}){
                require(EngineSignatures.archive(packageManager,file.absolutePath)?.info?.applicationInfo?.metaData?.getString(XrayFullProfile.PACKAGE_CAPABILITY)==XrayFullProfile.PRIMARY_CONTRACT){
                    "Опубликованный модуль Xray ещё не поддерживает полные профили. Нужен обновлённый пакет с правилами и балансировщиками."
                }
            }
            if(EnginePackages.installed(this@with,expected)){
                installEvent(pending,"Точный APK уже установлен. Системный установщик пропущен.")
                installed(pending,null)
                return
            }
            if(pending.abiReplacement)EnginePackages.verifyAbiReplacement(this@with,file,expected)
            val lease=EngineUpdateGate.beginMutation(this@with,"engine_import","apk",requireNotNull(expected.engine),expected.sha256,expected.bytes)
                ?: run {
                    pending.automaticInstall = false
                    pending.error = "Android ещё завершает операцию с движком или MCRF освобождает его. Повторите установку через несколько секунд."
                    pending.phase = "installer-busy"
                    return
                }
            pending.stopDeadline=0
            pending.error=""
            pending.phase = "installing"
            pending.installRequest=lease.pending.requestCode
            try {
                @Suppress("DEPRECATION") val intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
                    .setDataAndType(Uri.parse("content://$packageName.engine-package/${file.name}"), "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_RETURN_RESULT, true)
                startActivityForResult(intent, pending.installRequest)
            } catch (e: Exception) {
                EngineUpdateGate.complete(this@with, lease.pending.token) { true }
                throw e
            }
            installEvent(pending,"APK передан Android · запрос=${pending.installRequest} · API=${android.os.Build.VERSION.SDK_INT}")
            val request=pending.installRequest
            handler.postDelayed({
                if(state===pending&&pending.phase=="installing"&&pending.installRequest==request&&ownerResumed){
                    activity.finishActivity(request)
                    EngineUpdates.recover(activity)
                }
            },60_000L)
        }
        fun retryInstall() {
            if (rejectDisabledBeta() || pending.restageMissingArchive()) return
            val archive = requireNotNull(pending.file)
            val asset = requireNotNull(pending.asset)
            pending.phase = "checking-install"
            background {
                if (!asset.matchesInstalled(archive.length()) { archive.inputStream() }) {
                    pending.file = null
                    archive.delete()
                    pending.restageMissingArchive()
                    pending.error = "Копия APK изменилась или недоступна. Загрузите движок ещё раз."
                    installEvent(pending, "Повторная проверка размера или SHA-256 сохранённого APK не пройдена")
                } else {
                    pending.downloadApproved = true
                    pending.automaticInstall = true
                    pending.phase = "install-ready"
                }
            }
        }
        fun installFailed(error:Exception) {
            pending.error=if(error is IllegalArgumentException)error.message.orEmpty()else"Не удалось открыть установщик Android."
            installEvent(pending,"Ошибка до подтверждения Android · этап=${pending.phase} · исключение=${error.javaClass.simpleName}")
            pending.phase="error"
        }
        fun cancel() {
            if(pending.phase=="accepting")return
            pending.cancelled.set(true)
            // The Android installer may still be reading the granted URI.
            if (pending.phase != "installing") pending.file?.delete()
            state=null
            window.dismiss()
        }
        fun chooseLargeProfile(add:Boolean) {
            if(state!==pending||pending.cancelled.get())return
            val entry=pending.largeProfile?:return
            pending.largeProfileChoices=pending.largeProfileChoices+(entry.id to add)
            pending.largeProfile=null
            pending.phase="input"
            window.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            // A second fast tap must not approve the next profile before it is rendered.
            window.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=false
            window.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=false
        }
        fun openTransfer(value: String) {
            input.text.clear()
            pending.source = ""
            pending.cancelled.set(true)
            state = null
            window.dismiss()
            importDialog(value)
        }
        if (!moduleOnly && karing == null && pending.pairedTvProfile == null) {
            input.filters += InputFilter { source, start, end, dest, dstart, dend ->
                if (end - start <= ConfigShareUi.MAX_EDIT_CHARS || !ConfigShareUi.hasTransferPrefix(source, start, end)) {
                    return@InputFilter null
                }
                // Bypass editable layout and the draft watcher for complete Share/restore pastes.
                val value = if (end - start <= ConfigShare.MAX_LINK_CHARS + 32) source.subSequence(start, end).toString() else null
                input.post {
                    if (window.isShowing && state === pending && input.isEnabled && !working()) {
                        if (value == null) input.error = "Ключ MCRF слишком длинный." else openTransfer(value)
                    }
                }
                dest.subSequence(dstart, dend)
            }
        }
        window.setOnShowListener {
            window.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                // Don't cancel an atomic catalogue write halfway through.
                if(pending.phase=="large-profile")chooseLargeProfile(false)else cancel()
            }
            window.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { openManualDownload() }
            window.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                when (pending.phase) {
                    "large-profile" -> chooseLargeProfile(true)
                    "nothing-selected" -> cancel()
                    "input", "error", "csqtt-version", "routing-choice" -> {
                        val encrypted=input.text.toString().trim()
                        if (!moduleOnly && (ConfigShareUi.isTransferLink(encrypted) || KaringBackupLink.matches(encrypted))) {
                            openTransfer(encrypted)
                            return@setOnClickListener
                        }
                        if(!moduleOnly&&CompatibilityImportEncrypted.isEncrypted(encrypted)){
                            input.text.clear();pending.source="";pending.cancelled.set(true);state=null;window.dismiss()
                            CompatibilityImportUi.importEncrypted(this@with,encrypted){plain->show(plain,true)}
                            return@setOnClickListener
                        }
                        if(!moduleOnly&&pending.pairedTvProfile==null&&karing==null){
                            val urls=try {ImportPlan.subscriptionAddresses(input.text.toString())}
                                catch(error:Exception){input.error=error.message;return@setOnClickListener}
                            val existingUrls=catalogue.subscriptions().mapTo(hashSetOf()){it.getString("url")}
                            val next=urls.firstOrNull {it !in existingUrls&&it !in pending.subscriptionAgents}
                            if(next!=null){
                                SubscriptionCompatibilityUi.show(this@with,SubscriptionOptions.DEFAULT_USER_AGENT,SubscriptionOptionsStore.load(this@with).sendDeviceHeaders){agent,allowed->
                                    pending.subscriptionAgents=pending.subscriptionAgents+(next to agent)
                                    pending.subscriptionDeviceHeaders=pending.subscriptionDeviceHeaders+(next to allowed)
                                    window.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                                }
                                return@setOnClickListener
                            }
                        }
                        if(!pending.teamsVk&&pending.replaceVkCalls&&pending.generatedVkCalls.isEmpty()){
                            activity.toast("Сначала создайте звонки VK")
                            return@setOnClickListener
                        }
                        if(pending.existingCallViaVk && !pending.vkImportCandidates.all { VkCallTurnWire.capability(it.protocol)!=null }) {
                            pending.existingCallViaVk=false
                        }
                        pending.downloadApproved=pending.batchInstall
                        pending.automaticInstall=pending.batchInstall
                        pending.file?.delete();pending.file=null;pending.assets=emptyList();pending.asset=null;pending.received=0
                        pending.error = ""; pending.phase = "preparing"; val value = input.text.toString(); pending.source = value; val context = applicationContext
                        val selectedVersions=pending.csqttChoices;val existing=catalogue.entries().associateBy {it.id}
                        val routingChoices=pending.routingChoices
                        val replaceVkCalls=!pending.teamsVk&&pending.replaceVkCalls
                        val generatedVkCalls=pending.generatedVkCalls
                        val anonymousVk=pending.anonymousVk&&!replaceVkCalls
                        val subscriptionAgents=pending.subscriptionAgents.toMap()
                        val subscriptionDeviceHeaders=pending.subscriptionDeviceHeaders.toMap()
                        val existingSubscriptions = if (karing != null) catalogue.subscriptions().mapTo(hashSetOf()) { it.getString("url") } else emptySet()
                        background {
                            if(!moduleOnly){
                                val base=if(pending.baseSource==value)pending.basePlan else null
                                val rawPlan=base?:pending.pairedTvProfile?.let(ImportPlan::forTv)?:run {
                                    if (karing != null) {
                                        val preview = KaringBackupLink.fetch(karing, existingSubscriptions, pending.cancelled::get)
                                        val restore = preview.takeIf {it.requiresConfigurationTransfer}?.let {KaringBackupTransfer.prepare(context,it)}
                                        pending.karingRestore = restore
                                        pending.karingBackupSummary = restore?.summary
                                            ?: KaringBackupTransfer.TransferNotes().summary(preview, hasChanges = true)
                                        ImportPlan.forKaring(preview)
                                    } else {
                                        ImportPlan.prepareNew(value,{SubscriptionUpdates.fetch(context,it,subscriptionAgents[it],subscriptionDeviceHeaders[it])}) {raw->
                                            VkRelayRuntime.defaultsForNewQwdtt(raw,VkRelayAccount(AndroidDeployStore(context)))
                                        }
                                    }
                                }.also {
                                    pending.baseSource=value
                                    pending.basePlan=it
                                }
                                val largeChoices=pending.largeProfileChoices
                                LargeProfileImport.candidates(rawPlan).firstOrNull {it.id !in largeChoices}?.let {
                                    pending.largeProfile=it
                                    throw LargeProfileImport.Required()
                                }
                                val plan=rawPlan.withLargeProfileChoices(largeChoices)
                                pending.plan=plan
                                pending.csqttRequired=if(pending.pairedTvProfile!=null)emptyList()else plan.entries.filter {
                                    it.id !in existing&&if(karing==null)it.carrier?.optString("type")=="csqtt" else CsqttImportResolution.ambiguous(it)
                                }
                                pending.routingRequired=if(pending.pairedTvProfile!=null||karing!=null)emptyList()
                                    else plan.entries.filter {it.id !in existing||it.id in plan.unavailableRouting}
                                pending.vkImportCandidates=pending.routingRequired.filter {it.id !in existing&&ConnectionEdits.usesVkCalls(it)}
                                val resolved=if(pending.pairedTvProfile!=null)plan else plan.resolveCsqtt(selectedVersions,existing)
                                val choices=if(karing!=null)resolved.entries.associate {it.id to "mcrf"} else routingChoices
                                pending.plan=if(pending.pairedTvProfile!=null)resolved else resolved.withRoutingChoices(choices,existing.keys,anonymousVk,pending.teamsVk)
                                    .let {if(replaceVkCalls)it.withGeneratedVkCalls(generatedVkCalls,existing.keys)else it}
                                pending.csqttDetected=pending.plan!!.entries.mapNotNull {it.carrier?.takeIf {raw->raw.optString("type")=="csqtt"}?.let(CsqttGenerations::label)}.distinct().joinToString("\n")
                            }
                            pending.missing = missing(pending)
                            if(pending.checkForUpdate||pending.requestedUpdates!=null){
                                pending.assets=EnginePackages.published(required(pending),context.getSharedPreferences("MainActivity",0).getBoolean(MobileBetaUpdates.KEY,false))
                                    .filterNot {EnginePackages.isOlderThanInstalled(context,it)}
                                pending.asset=pending.assets.firstOrNull()
                                pending.missing=missing(pending)
                            }
                            if (pending.missing.isEmpty()) pending.phase = "accept-ready"
                            else {if(pending.assets.isEmpty()){pending.assets=BundledEngines.available(context,pending.missing);pending.asset=pending.assets.first()};pending.phase="download-ready"}
                        }
                    }
                    "download-ready" -> download()
                    "permission-denied" -> {
                        pending.downloadApproved=pending.permissionDownloadApproved
                        if(packageManager.canRequestPackageInstalls())permissionReturned(pending,true)else requestInstallPermission()
                    }
                    "install-rejected", "installer-busy" -> retryInstall()
                    "install-ready" -> try { install() } catch (error:Exception) { installFailed(error) }
                    "deferred-install" -> {
                        if(rejectDisabledBeta()||pending.restageMissingArchive())return@setOnClickListener
                        stopOwnedEngineProcesses()
                        pending.stopDeadline=android.os.SystemClock.elapsedRealtime()+15_000
                        pending.automaticInstall=true
                    }
                    "accept-ready" -> if (pending.karingRestore?.change?.hasChanges == false) cancel()
                        else if(!moduleOnly)accept()else pending.phase="loaded"
                }
            }
            // Android dispatches OnShow asynchronously. Starting sooner invokes
            // the default AlertDialog listener and dismisses the import instead.
            if (pending.prepareOnOpen) { pending.prepareOnOpen = false; window.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
        }
        window.setOnCancelListener {cancel()}
        window.setOnDismissListener { if (dialog === window) { dialog = null; updateVisibleVkAccount = null } }
        window.show()
        val manualButton = window.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
            tag = "engine-install-manual-download"
            visibility = View.GONE
        }
        val cancelButton = window.getButton(AlertDialog.BUTTON_NEGATIVE)
        (manualButton.parent as? LinearLayout)?.let { actions ->
            val manualIndex = actions.indexOfChild(manualButton)
            if (manualIndex >= 0 && actions.indexOfChild(cancelButton) > manualIndex) {
                actions.removeView(cancelButton)
                actions.addView(cancelButton, manualIndex)
            }
        }
        handler.post(object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed || !window.isShowing || state !== pending) return
                // Consume this transition on the UI thread before rendering the download offer.
                // A denial has its own phase and can only retry through an explicit tap.
                if(pending.phase=="download-ready")pending.phase=EngineInstallPermission.beforeOfferPhase(pending.phase,packageManager.canRequestPackageInstalls())
                if(pending.phase=="permission-required")requestInstallPermission()
                if(pending.phase=="install-ready"&&(active()||ProbeCoordinator.measurements!=null))pending.phase="deferred-install"
                if(pending.phase=="deferred-install"&&pending.stopDeadline>0&&android.os.SystemClock.elapsedRealtime()>=pending.stopDeadline){
                    val installer = runCatching { EngineUpdateGate.pending(this@with) }.getOrNull()
                    pending.stopDeadline=0;pending.automaticInstall=false
                    pending.error = when {
                        installer?.action in setOf("apk", "remove") -> "MCRF ещё ожидает результат предыдущей операции Android с движком."
                        active() || ProbeCoordinator.measurements != null -> "Подключение или замер ещё освобождает движки."
                        else -> "Не удалось освободить внутреннюю блокировку движков. Повторите установку."
                    }
                    pending.phase="error"
                }
                val phase = pending.phase; input.isEnabled = phase in setOf("input", "error","csqtt-version","routing-choice")
                val manual = manualAsset()
                if (manual != displayedManualAsset) {
                    displayedManualAsset = manual
                    val manualVisibility = if (manual == null) View.GONE else View.VISIBLE
                    manualDetails.visibility = manualVisibility
                    manualButton.visibility = manualVisibility
                    if (manual != null) {
                        val name = CsqttGenerations.engineLabel(requireNotNull(manual.engine))
                        manualDetails.text = "$name · ${manual.abi} · ${TrafficState.bytes(manual.bytes)}\nПосле установки вернитесь в MCRF."
                    }
                }
                window.setTitle(if(phase=="large-profile")"Крупный профиль"else if(karing!=null)"Импорт из Karing" else if(phase in setOf("csqtt-version","routing-choice"))"Настройки подключения" else if(pending.assets.any{it.engine==BsEngineContract.KIND})"Единый движок БС" else if(pending.batchInstall)"Установить ${required(pending).size} движка"else if(moduleOnly)"Добавить движок"else"Добавить подключения")
                renderCsqtt()
                for(index in 0 until csqttRow.childCount)csqttRow.getChildAt(index).isEnabled=phase in setOf("csqtt-version","routing-choice")
                input.visibility = if (!moduleOnly&&karing==null&&pending.pairedTvProfile==null&&phase in setOf("input", "error", "preparing")) View.VISIBLE else View.GONE
                window.setCancelable(phase != "accepting")
                val asset = pending.asset
                progress.visibility = if (phase in setOf("preparing", "accepting", "checking-install", "downloading")) View.VISIBLE else View.GONE
                val bytes = asset?.bytes ?: 0L
                progress.isIndeterminate = phase != "downloading" || bytes <= 0L
                if (!progress.isIndeterminate) progress.progress =
                    (pending.received.coerceIn(0L, bytes).toDouble() * progress.max / bytes).toInt()
                val button = window.getButton(AlertDialog.BUTTON_POSITIVE)
                val unavailable=(pending.plan?:pending.basePlan)?.unavailableRouting.orEmpty()
                button.isEnabled = phase in setOf("large-profile","nothing-selected","input", "error", "csqtt-version", "routing-choice", "download-ready", "install-ready", "permission-denied", "accept-ready", "deferred-install", "install-rejected", "installer-busy")&&(phase!="deferred-install"||pending.stopDeadline==0L)
                button.text = when (phase) { "deferred-install"->"Отключить и установить"; "csqtt-version"->"Продолжить"; "routing-choice"->if(unavailable.isNotEmpty()&&pending.routingRequired.all {it.id in unavailable})"Добавить с правилами MCRF"else"Продолжить"; "download-ready" -> if(pending.asset?.url?.scheme=="mcrf-bundled")"Подготовить из сборки"else EngineImportPresentation.button(moduleOnly); "install-ready", "permission", "installing" -> if(moduleOnly) "Установить" else "Установить и добавить"; "error", "permission-denied" ->"Повторить"; "install-rejected", "installer-busy" -> "Повторить установку"; "input" -> if(pending.batchInstall) "Установить ${required(pending).size} движка" else if(moduleOnly) "Проверить" else "Добавить"; else -> if(moduleOnly) "Проверить" else "Добавить" }
                if (karing != null && phase == "input") button.text = "Скачать ZIP"
                if(phase=="large-profile")button.text="Добавить"
                if(phase=="nothing-selected")button.text="Готово"
                cancelButton.text=if(phase=="large-profile")"Пропустить"else if(phase=="nothing-selected")"Закрыть"else"Отмена"
                cancelButton.isEnabled=phase!="accepting"
                if (phase == "accept-ready" && pending.karingRestore?.change?.hasChanges == false) button.text = "Готово"
                if (manual != null) button.text = "Повторить в MCRF"
                message.text = when (phase) {
                    "large-profile" -> pending.largeProfile?.let {"${it.name}\n${TrafficState.bytes(LargeProfileImport.bytes(it).toLong())}\n\nЭтот профиль крупнее обычного. Добавить его?"}.orEmpty()
                    "nothing-selected" -> "Все подключения пропущены. Ничего не добавлено."
                    "input" -> if (karing == null) "" else {
                        val origin = karing.host + if (karing.port in 1..65535 && karing.port != 443) ":${karing.port}" else ""
                        "Скачать резервную копию Karing с $origin? После проверки покажем, что можно добавить."
                    }
                    "routing-choice"->if(unavailable.isEmpty())"Какие правила применять? Выбор сохраняется для каждого сервера. Изменить его можно в настройках сервера в MCRF."
                        else unavailable.values.distinct().joinToString(" "){it.message}+" Эти подключения можно добавить только с правилами MCRF."
                    "csqtt-version"->"Выберите поколение CSQTT и правила маршрутизации для подключения."
                    "preparing" -> if(karing!=null) "Читаем ZIP-архив Karing…" else if(moduleOnly) "Проверяем доступный пакет движка…" else "Проверяем ссылки и необходимые движки…"
                    "download-ready", "downloading", "install-ready" -> if (phase=="download-ready"&&pending.error.isNotBlank()) pending.error else {
                        val received = if (phase == "downloading") TrafficState.bytes(pending.received) else null
                        val bs = pending.assets.firstOrNull { it.engine == BsEngineContract.KIND }
                        if (bs != null && (phase == "download-ready" || asset == bs)) {
                            val (legacy, current) = bsStorage
                            val saved = (legacy + current - bs.bytes).takeIf { legacy > 0 && it > 0 }
                            val total = if (phase == "download-ready") pending.assets.sumOf { it.bytes } else bs.bytes
                            EngineImportPresentation.unifiedBs(
                                TrafficState.bytes(total), saved?.let(TrafficState::bytes), legacy > 0, received
                            )
                        } else {
                            EngineImportPresentation.summary(pending.assets.mapNotNull { it.engine?.let(CsqttGenerations::engineLabel) },
                                TrafficState.bytes(pending.assets.sumOf { it.bytes }), asset?.engine?.let(CsqttGenerations::engineLabel), received)
                        }
                    }
                    "permission" -> if(pending.downloadApproved) "Разрешите MCRF установку из этого источника в настройках Android и вернитесь в приложение. Загрузка и установка продолжатся автоматически." else "Разрешите MCRF установку из этого источника в настройках Android и вернитесь в приложение, чтобы выбрать установку движка."
                    "permission-denied" -> pending.error.ifEmpty {"Разрешение на установку не выдано. Загрузка и установка остановлены. Нажмите «Повторить», чтобы открыть настройки Android."}
                    "installing" -> pending.error.ifEmpty {
                        if(moduleOnly) "Подтверди установку пакета в окне Android." else "Подтверди установку пакета в окне Android. Ссылки пока не добавлены."
                    }
                    "checking-install" -> "Проверяем установленную версию движка…"
                    "deferred-install" -> if(pending.stopDeadline>0)"Останавливаем подключение и освобождаем движки…"else"Пакет проверен. Отключите подключение и работающие движки кнопкой ниже. Затем установку подтвердит Android."
                    "accept-ready" -> if (karing != null) pending.karingBackupSummary else if (pending.pairedTvProfile != null) "Сохранить полученный профиль на телевизоре?" else listOfNotNull(
                        pending.plan?.subscriptions?.values?.sumOf {it.metadata.optInt("skippedServers",0)}?.takeIf {it>0}?.let {"Пропущено неподдерживаемых или некорректных серверов: $it. Остальные подключения готовы к добавлению."},
                        if(pending.plan?.subscriptions?.values?.any {SubscriptionRouting.missingExpected(it.metadata)&&SubscriptionRouting.unavailable(it.metadata)==null}==true)
                            "Правила подписки не получены: провайдер передал только флаг включения. Подключения можно добавить с правилами MCRF."else null
                    ).joinToString("\n")
                    "accepting" -> "Добавляем проверенные подключения…"
                    "error", "install-rejected", "installer-busy" -> pending.error
                    else -> ""
                }
                if (phase == "download-ready"&&pending.downloadApproved) window.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                if (phase == "install-ready"&&pending.automaticInstall&&!active()&&ProbeCoordinator.measurements==null) {
                    pending.automaticInstall=false
                    try {install()}catch(error:Exception){installFailed(error)}
                }
                if (phase == "deferred-install"&&!active()&&ProbeCoordinator.measurements==null&&pending.stopDeadline>0){pending.phase="install-ready";pending.automaticInstall=true}
                if (phase == "accept-ready" && pending.pairedTvProfile == null && karing == null) {if(!moduleOnly)accept()else pending.phase="loaded"}
                if (phase == "done") {
                    pending.phase = "refreshing"
                    val connections = catalogue
                    background { connections.load(); pending.phase = "loaded" }
                }
                if (phase == "loaded") {
                    EngineUpdateSchedule.schedule(this@with)
                    pending.file?.delete(); state = null
                    if (pending.karingRestore?.change?.hasChanges == true) {
                        window.dismiss()
                        toast("Конфигурация Karing применена")
                        recreate()
                        return
                    }
                    if(moduleOnly)engineInstallConfirmed(pending.requestedEngine)
                    if(!moduleOnly)showImportedConnections(pending.plan?.entries.orEmpty())else render()
                    val skipped=pending.plan?.subscriptions?.values?.sumOf {it.metadata.optInt("skippedServers",0)}?:0
                    toast(if(pending.pairedTvProfile!=null)"Профиль сохранён"else if(!moduleOnly)"Добавлено: ${pending.count}"+(if(skipped>0)" · Пропущено: $skipped"else"")else"Установка движков подтверждена");window.dismiss()
                    if(pending.assets.any{it.engine==BsEngineContract.KIND})BsEngineMigration.offer(this@with)
                    return
                }
                handler.postDelayed(this, 300)
            }
        })
    }
    fun paused() { ownerResumed=false;state?.permissionReturn?.paused() }
    fun resumed() {
        ownerResumed=true
        val pending=state?:return
        if(pending.phase=="permission"&&pending.permissionReturn.consume(true))
            permissionReturned(pending,activity.packageManager.canRequestPackageInstalls())
        recoverInstallReceipt(pending)
        val manual = pending.manualDownload ?: return
        if (checkingManualDownload == manual) return
        checkingManualDownload = manual
        val app = activity.applicationContext
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            try {
                val confirmed = EnginePackages.exactInstalledReceipt(app, manual)
                handler.post {
                    if (checkingManualDownload == manual) checkingManualDownload = null
                    if (!confirmed || state !== pending || pending.manualDownload != manual ||
                        pending.cancelled.get() || !ownerResumed ||
                        pending.phase !in setOf("error", "permission-denied", "install-rejected", "installer-busy")) return@post
                    pending.manualDownload = null
                    installed(pending, null)
                }
            } finally { executor.shutdown() }
        }
    }
    private fun recoverInstallReceipt(pending: State, attemptsLeft: Int = 15) {
        val request = pending.installRequest
        if (!ownerResumed || activity.isFinishing || activity.isDestroyed || state !== pending ||
            pending.phase != "installing" || !EngineUpdateGate.isInstallerRequest(request) ||
            checkingReceiptRequest == request) return
        val asset = pending.asset ?: return
        val app = activity.applicationContext
        checkingReceiptRequest = request
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            val confirmed = runCatching { EngineUpdates.recoverImportedApk(app, request, asset) }.getOrDefault(false)
            handler.post {
                if (checkingReceiptRequest == request) checkingReceiptRequest = 0
                if (!ownerResumed || activity.isFinishing || activity.isDestroyed || state !== pending ||
                    pending.phase != "installing" || pending.installRequest != request || pending.asset != asset) return@post
                if (confirmed) {
                    pending.installRequest = 0
                    installEvent(pending, "Точный APK подтверждён без результата Android · запрос=$request")
                    installed(pending, request)
                } else if (attemptsLeft > 1) {
                    handler.postDelayed({
                        if (pending.installRequest == request) recoverInstallReceipt(pending, attemptsLeft - 1)
                    }, 1_000L)
                } else {
                    pending.error = "Android не подтвердил установку. Системное окно закрывается. Если APK уже установлен, MCRF подтвердит его при повторной проверке."
                    activity.finishActivity(request)
                }
            }
        }
        executor.shutdown()
    }
    fun returned(request: Int, resultCode: Int? = null, data: Intent? = null) {
        if (EngineUpdateGate.isInstallerRequest(request) && resultCode != null) {
            fun number(key:String):Int?=runCatching {
                if(data?.hasExtra(key)==true)data.getIntExtra(key,Int.MIN_VALUE).takeUnless {it==Int.MIN_VALUE}else null
            }.getOrNull()
            val platformStatus=number(android.content.pm.PackageInstaller.EXTRA_STATUS)
            val status=number("android.intent.extra.INSTALL_RESULT")?.takeIf {it in -999..-1}
                ?: number("android.content.pm.extra.LEGACY_STATUS")?.takeIf {it in -999..-1}
                ?: if(platformStatus!=android.content.pm.PackageInstaller.STATUS_SUCCESS) {
                    EngineImportPresentation.legacyStatusMessage(runCatching {
                        data?.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE)
                    }.getOrNull())
                } else null
            val verification=number(android.content.pm.PackageInstaller.EXTRA_DEVELOPER_VERIFICATION_FAILURE_REASON)
            val returned=EngineImportPresentation.androidResult(request,resultCode,status,platformStatus,verification)
            val result = InstallerResult(request,resultCode,status,platformStatus,verification)
            val pending = state
            if(pending?.installRequest==request)installEvent(pending,returned)
            else ClientEvents.record(activity,"Установка движка",returned)
            EngineUpdates.installerReturned(activity,request,result.terminalCode)
            if (pending == null) installerResultBeforeAttach = result
            else if (request == pending.installRequest) handleInstallResult(pending, result)
            return
        }
        val pending = state ?: return
        if (request == 9 && pending.phase=="permission" && pending.permissionReturn.consume(false)) {
            val allowed=activity.packageManager.canRequestPackageInstalls()
            permissionReturned(pending,allowed)
        }
    }

    private fun handleInstallResult(pending: State, result: InstallerResult) {
        pending.installRequest = 0
        if (result.terminalCode==android.app.Activity.RESULT_FIRST_USER) {
            val reason = if (result.code !in setOf(android.app.Activity.RESULT_OK,android.app.Activity.RESULT_CANCELED,
                    android.app.Activity.RESULT_FIRST_USER) && result.legacyStatus==null &&
                !EngineImportPresentation.sessionFailure(result.sessionStatus) && result.verification==null) {
                "Android закрыл установщик с неизвестным результатом (код ${result.code}). Установка не подтверждена."
            } else EngineImportPresentation.rejected(result.legacyStatus,result.sessionStatus,result.verification)
            pending.installerRejected(reason)
        } else installed(pending, result.request.takeIf { result.terminalCode == android.app.Activity.RESULT_OK })
    }
}
