package org.mcrf.client

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.*
import android.net.VpnService
import android.os.*
import android.text.InputType
import android.text.TextUtils
import android.view.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.*

internal object CommunityUpdateNotice {
    const val VERSION="communityNoticeVersionCode"
    const val INSTALLATION="communityNoticeFirstInstallTime"
    private const val FIRST_V2_CODE=10065

    fun shouldShow(versionName:String,seen:Int,installation:Long,seenInstallation:Long,updated:Long):Boolean {
        if(installation<=0||updated<installation)return false
        val seenOnThisInstall=installation==seenInstallation
        if(updated==installation)return !seenOnThisInstall
        val isV2=versionName=="2.0"||versionName.startsWith("2.0.")||versionName.startsWith("2.0-")
        return isV2&&(!seenOnThisInstall||seen<FIRST_V2_CODE)
    }
}

class MainActivity : Activity() {
    private val tvUi by lazy { TvUi.enabled(this) }
    // Activity.getPreferences derives its name from the launcher alias on Android.
    // Keep the historical name shared with workers/backups for every icon/deep link.
    val prefs get() = getSharedPreferences("MainActivity",MODE_PRIVATE)
    lateinit var catalogue: Connections; private set
    lateinit var routing: RoutingStore; private set
    var selected = ""; private set
    var automatic = false; private set
    private val handler = Handler(Looper.getMainLooper())
    private val serverSwitch=ServerSwitchTransition()
    private val serverSwitchPoll=object:Runnable {
        override fun run() {
            val target=serverSwitch.target?:return
            when(serverSwitch.poll(SystemClock.elapsedRealtime(),active(),McrfVpnService.cleanupPending(),selected,hasWindowFocus())) {
                ServerSwitchTransition.Next.WAIT->handler.postDelayed(this,100)
                ServerSwitchTransition.Next.READY->prepareConnection(false,requestedWhitelists=target.whitelists,preferredServerId=target.id)
                ServerSwitchTransition.Next.TIMED_OUT->alert("Переключение сервера","Движок ещё освобождает ресурсы. Повтори подключение после его остановки.")
                else->Unit
            }
            updateHomeControl()
        }
    }
    private val recentsDeparture=RecentsDeparture()
    private val recentsPrivacyCheck=Runnable {finishHiddenUiIfLeaving()}
    private val worker = Executors.newSingleThreadExecutor()
    private val presentationWorker=Executors.newSingleThreadExecutor()
    private val probeWorker = Executors.newSingleThreadExecutor()
    private var serviceTestsUi: ServiceTestsUi? = null
    private var serviceDiagnosticsUi: ServiceDiagnosticsUi? = null
    internal val resourceMonitor = ResourceMonitorController()
    @Volatile private var probeBusy=false
    private lateinit var shell: LinearLayout
    private var bottomNavigation: BottomNavigationView? = null
    private var expressiveNavigation: ExpressiveNavigationBar? = null
    private var expressiveBottomFade:View?=null
    private var expressiveBaseBottomPadding=0
    private var expressiveWideHome:ScrollView?=null
    private var expressiveWideHomeSection:String?=null
    private var expressiveWideDock:LinearLayout?=null
    private var expressiveSelectedTab:String?=null
    private var expressiveGearCenter:Float?=null
    private var expressiveNavGeometry:ExpressiveNavigationBar.Geometry?=null
    private var expressiveWallpaperDrawable:ExpressiveWallpaper.Backdrop?=null
    private val expressiveSwipe by lazy { ExpressivePageSwipe(this) }
    private var expressiveSwipeCommit=false
    private data class ExpressiveHomeState(val caption:String,val phase:ExpressivePowerButton.Phase,val enabled:Boolean,val vpn:Boolean) {
        fun show(update:(String,ExpressivePowerButton.Phase,Boolean,Boolean)->Unit)=update(caption,phase,enabled,vpn)
    }
    private var expressiveHomeState:ExpressiveHomeState?=null
    private val layoutEditor by lazy {UiConstructor(this)}
    private var edgePanelScroll=0
    internal fun canEditInterface()=settingsExperience().first==ExperienceMode.EXPERT
    internal fun openInterfaceConstructor(){if(canEditInterface())layoutEditor.start()}
    internal fun bindConstructorDialog(content:LinearLayout,scope:String){
        layoutEditor.bind(content,scope)
    }
    internal fun constructorDialogControl(scope:String):View?=
        if(layoutEditor.editing)layoutEditor.levelControl(scope) else null
    internal fun enforceConstructorVisibility(){layoutEditor.enforceHidden()}
    private lateinit var page: LinearLayout
    private var current = "Главная"
    @Volatile private var savedConfig = ""
    private var loading = true; private var busy = false
    private val deferredNavigation=DeferredNavigation()
    private var source: EditText? = null; private var port: EditText? = null; private var tun: Switch? = null
    private var status: TextView? = null; private var connectionHint: TextView? = null
    private var connectionProgress:ConnectionStatusProgress?=null
    private var connectionIndicator:ConnectionIndicatorView?=null
    private var isolationUpgradeNotice:TextView?=null
    private var connectionPreparationError:String?=null
    private var connectionTarget:TextView?=null
    private var connectionAddress:TextView?=null
    private var connectionStreams:TextView?=null
    private var compactConnection:CompactConnectionBar?=null
    private var compactConnectionHeader:View?=null
    private var compactConnectionShown=false
    private var orbitRoutingLabel:((String)->String)?=null
    private var selectedServer: TextView? = null
    private var startupAccessStarted=false
    private var startupAccessPending:Pair<Long,DirectAccessCheck.Result>?=null
    private var navigationRevision=0L
    internal var expressiveWallpaperSettingsExpanded=false
    private var observedBsSwitch=McrfVpnService.autoBsSwitchSerial
    private var observedVpnSwitch=McrfVpnService.autoVpnSwitchSerial
    private val startupAccessWorker=java.util.concurrent.Executors.newSingleThreadExecutor()
    private var connect: View? = null
    private val connectionMotion=ConnectionMotion()
    private var animationResumed=false
    private var lastConnectionPage="Главная"
    private var connectionDock:ConnectionControlsDock?=null
    private var connectionToolbar:LinearLayout?=null
    private var csqttGenerationPrompt:String?=null
    private var homeAssistantEye:EyeParticleButton?=null
    private var miniature: EdgeConnectionControls? = null
    internal val edgeConnectionState=EdgeConnectionState()
    private var miniatureShown = false
    private lateinit var viewport: FrameLayout
    private var serversPanel: LinearLayout? = null
    private var settingsOrigin = "Главная"
    private var lastSettingsPage=ClientSettingsNavigation.ROOT
    private var systemBackCallback:android.window.OnBackInvokedCallback?=null
    private var advancedOrigin=ClientSettingsNavigation.ROOT
    private var settingsDirectEntry=false
    private var returnToDeployVk=false
    var selectedDeployRecipe: String?=null
    private var onboardingVisible = false
    private var communityUpdateDialog:AlertDialog?=null
    private var homeLayout: HomeLayout? = null; private var modeSwitch: ModeSwitch? = null; private var modeHint: TextView? = null
    private lateinit var telegram:TelegramBridge
    private var telegramControls:TelegramControls?=null
    var pageRefresh: (() -> Unit)? = null
    private var trafficCapturePage:TrafficCapturePage?=null
    private var trafficCaptureOrigin="Главная"
    private var trafficCaptureFromAssistant=false
    private var trafficCaptureSecure=false
    var autoControlsRefresh: (() -> Unit)? = null
    private var selectionPolicyRefresh: (() -> Unit)? = null
    private var captchaControlsRefresh: (() -> Unit)? = null
    private var directTunControlsRefresh: (() -> Unit)? = null
    private var catalogueRefreshInFlight=false
    private var lastCatalogueRefresh=0L
    private var catalogueRefreshRequested=true
    private var catalogueProfileRefreshRequested=false
    private val catalogueRefreshDelivery=CatalogueRefreshDelivery()
    private val probeRefresh: () -> Unit = {ui {pageRefresh?.invoke();updateHomeControl()}}
    private var activeScroll: ScrollView? = null
    private var renderedPage: String? = null
    private var renderedLoading=true
    private var pendingBackupPath: String? = null
    private lateinit var engineImport: EngineImportUi
    private var pendingConfigLink: String? = null
    private var pendingSettingsSave: Runnable? = null
    private var resumeAttempted=false
    private var preparedProxyPort: Int?=null
    private var pendingConnectionWhitelists:Boolean?=null
    private var deployUi: AndroidDeployUi?=null
    internal val deployNavigation=AndroidDeployBrowserUi.Navigation()
    private var warpController: WarpController?=null
    private var primaryChooser:AlertDialog?=null
    private var usageChooser:AlertDialog?=null
    private var experienceChooser:AlertDialog?=null
    private var carrierChallengeDialog:AlertDialog?=null
    private var carrierChallengePromptId:String?=null
    internal val routingScreenCache=RoutingScreenCache<LinearLayout>()
    private var pendingPrimaryConnection:(()->Unit)?=null
    private var pendingPrimaryInstallKind:String?=null
    private val bulkEngineRemoval=ArrayDeque<String>()
    private var bulkEngineRemovalRequest=0
    private var bulkEngineRemovalCompleted:(()->Unit)?=null
    private val primaryHost:EngineUpdatePrimaryUi.Host=object:EngineUpdatePrimaryUi.Host {
        override fun selected()=ClientPrimarySelection.selected(this@MainActivity)
        override fun confirmationRequired()=!prefs.getBoolean(ClientPrimarySelection.DUAL_CONFIRMED,false)
        override fun validateFullSnapshot(choiceId:String):List<String> {
            // The actual full snapshot and installed-native gate run asynchronously below.
            return emptyList()
        }
        override fun selectValidated(choiceId:String)=selectValidated(choiceId) {}
        override fun selectValidated(choiceId:String,onSelected:()->Unit) {
            if(working())return
            busy=true
            worker.execute {
                try {
                    require(!active()&&ProbeCoordinator.measurements==null){"Дождись остановки соединения и замера перед сменой движка."}
                    val state=routing.snapshot()
                    val entry=findSelected()
                    val wg=entry?.protocol?.let(WgAddonPolicy::isWireGuard)==true
                    val configuredExit=RouteServerPlan.defaultExitId(state)
                    val compatWgChain=wg&&configuredExit!=null&&!RouteServerPlan.hasChainedRule(state)
                    if(ClientPrimaryCorePolicy.Core.parse(choiceId).isAlternative()) {
                        require(!wg&&RouteServerPlan.activeIds(state).isEmpty()&&!RouteServerPlan.hasChain(state)) {
                            "Для WG/AWG и сервера выхода выберите совместимый основной движок."
                        }
                    }
                    val ownedPacketChain=compatWgChain&&choiceId!="singbox"
                    val xrayWithPacketProfile=choiceId==ClientXrayPrimaryIdentity.KIND&&
                        WgAddonPolicy.standaloneProfile(entry,prefs.getBoolean("tun",true),automatic)
                    if(wg&&!compatWgChain)RouteServerPlan.requireNoWireGuardChain(state)
                    val validationChoice=if(ownedPacketChain||xrayWithPacketProfile)choiceId
                        else ClientPrimarySelection.effectiveWireGuardChoice(this@MainActivity,choiceId,wg)
                    val steerExitId=RouteServerPlan.defaultExitId(state).takeIf { validationChoice=="steer" }
                    val packetChoice=validationChoice=="steer"&&findSelected()?.protocol?.let(WgAddonPolicy::isWireGuard)==true
                    val dispatcherChoice=validationChoice=="steer"&&!packetChoice&&RouteServerPlan.activeIds(routing.snapshot()).isNotEmpty()
                    var steerSettings:String?=null
                    if(ownedPacketChain) {
                        val packetEntry=requireNotNull(entry)
                        val routes=ProfilePolicyRuntime.routing(this@MainActivity) {
                            ClientPacketSelection.connectionRouting(state,packetEntry,catalogue.subscriptions(),catalogue.entries())
                        }
                        val exitId=NativeDefaultExit.requireScope(routes,prefs.getBoolean("tun",true),packetEntry.id)
                        val exit=catalogue.entries().singleOrNull {it.id==exitId}
                        val source=ServerImport.build(listOf(packetEntry),packetEntry.id,false,60,50,"Cloudflare")
                        OwnedWgChainHop.validateDefaultEntry(this@MainActivity,source,routes,packetEntry,requireNotNull(exit),true)
                    }else if(validationChoice==ClientXrayPrimaryIdentity.KIND) {
                        val prepared=if(xrayWithPacketProfile)null else ClientXrayPrimaryRuntime.prepare(this@MainActivity,
                            savedConfig.takeIf(String::isNotBlank)?.let(::JSONObject),routing.snapshot(),
                            prefs.getBoolean("tun",true),prefs.getBoolean(VpnOwnerIsolation.KEY,VpnOwnerIsolation.DEFAULT_ENABLED))
                        ClientXrayPrimaryRuntime.preflight(this@MainActivity,prepared)
                    }else if(steerExitId!=null) {
                        val entry=requireNotNull(findSelected())
                        val exit=catalogue.entries().singleOrNull {it.id==steerExitId}
                        val source=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
                        DnsConfig.applyGenerated(source,state.getJSONObject("globalDns"))
                        SteerDefaultExitPlan.preflight(this@MainActivity,source,state,entry,requireNotNull(exit),prefs.getBoolean("tun",true))
                    }else if(packetChoice) {
                        require(prefs.getBoolean("tun",true)) {"Компактный WG/AWG работает только в режиме VPN."}
                        val entry=requireNotNull(findSelected())
                        ClientPacketSelection.validateConfiguration(this@MainActivity,entry.original,ClientPacketSelection.validationDial(entry.host))
                    }else if(dispatcherChoice){
                        require(prefs.getBoolean("tun",true)){"Steer с отдельными серверами правил требует режим VPN."}
                        val entry=findSelected()?:throw IllegalArgumentException("Выбери основной сервер Steer.")
                        NativeRoutePreparation.capture(this@MainActivity,entry,routing.snapshot(),catalogue.entries()).validate(this@MainActivity,true,
                            prefs.getInt("port",10808),java.util.function.BooleanSupplier {isDestroyed||isFinishing})
                    }else if(validationChoice=="steer") {
                        val generation=routing.generation()
                        val result=ClientPrimarySelection.steerSnapshot(this@MainActivity,routing.snapshot(),prefs.getBoolean("tun",true),true,
                            prepareCachedGeo={!isDestroyed&&!isFinishing&&routing.generation()==generation})
                        require(result.supported) {ClientPrimarySelection.steerFailure(result)}
                        steerSettings=result.settingsJson
                    }
                    if(savedConfig.isNotBlank()&&!ownedPacketChain&&!packetChoice&&!dispatcherChoice&&steerExitId==null&&validationChoice!=ClientXrayPrimaryIdentity.KIND) {
                        val savedChoice=ClientPrimarySelection.selected(this@MainActivity)
                        val session=ClientPrimaryWorker.connect(this@MainActivity,validationChoice,System.nanoTime().coerceAtLeast(1),null)
                        try {
                            val vpn=prefs.getBoolean("tun",true)
                            val config=if(ClientPrimaryCorePolicy.Core.acceptsConfigEnvelope(validationChoice))ClientPrimarySelection.prepared(this@MainActivity,savedConfig,vpn,prefs.getInt("port",10808))else null
                            val profile=if(validationChoice=="steer")findSelected()?.original?:throw IllegalArgumentException("Выбери сервер с совместимой ссылкой для Steer.")else""
                            val settings=if(ClientPrimaryCorePolicy.Core.acceptsConfigEnvelope(validationChoice))ClientPrimarySelection.envelope(config!!,vpn,ClientBehaviorStore.load(this@MainActivity).metered)
                                else requireNotNull(steerSettings){"Снимок настроек Steer не подготовлен."}
                            val validation=session.validate(profile,settings,if(vpn)org.mcrf.engine.spi.v1.Engine.Mode.VPN else org.mcrf.engine.spi.v1.Engine.Mode.PROXY)
                            require(validation.supported) {"Профиль не поддерживается выбранным движком (${validation.code})."}
                            check(ClientPrimarySelection.selected(this@MainActivity)==savedChoice) {"Выбор изменился во время проверки. Повтори действие."}
                        }finally{session.close()}
                    }
                    require(!active()&&ProbeCoordinator.measurements==null){"Соединение ещё останавливается. Выбранный движок не изменён."}
                    ClientPrimarySelection.select(this@MainActivity,choiceId,checkTrafficChoice=steerExitId==null)
                    ui {
                        busy=false
                        val resume=pendingPrimaryConnection;pendingPrimaryConnection=null
                        primaryChooser?.dismiss();primaryChooser=null;render()
                        toast("Основной движок: ${ClientPrimaryCorePolicy.Core.parse(choiceId).label}")
                        onSelected()
                        if(resume!=null)resume()
                        else continueStartupChoices()
                    }
                }catch(e:ClientPrimarySelection.DnsModelConsentRequired){ui {
                    busy=false
                    if(!isFinishing&&!isDestroyed)ThemedDialogBuilder(this@MainActivity)
                        .setTitle("Модель DNS Steer")
                        .setMessage("Steer будет выдавать внутренние адреса для DNS-ответов и применять к ним правила. IPv6 обрабатывается только если включён и поддержан установленным модулем. Зашифрованный DNS самих приложений не перехватывается. Это отдельное согласие, прежний выбор IPv4 его не заменяет. Исходные настройки не изменяются.")
                        .setNegativeButton("Отмена",null)
                        .setPositiveButton("Подтвердить") {_,_->
                            if(!working()) {
                                busy=true
                                worker.execute {
                                    try {
                                        ClientPrimarySelection.acceptSteerDnsModel(this@MainActivity)
                                        ui {busy=false;if(!isFinishing&&!isDestroyed)primaryHost.selectValidated(choiceId,onSelected)}
                                    }catch(failure:Exception){ui {busy=false;alert("Основной движок",failure.message?:"Не удалось сохранить согласие.")}}
                                }
                            }
                        }.show()
                }}catch(e:PresetAssets.DownloadRequired){ui {
                    busy=false
                    offerPresetDownload(e){primaryHost.selectValidated(choiceId,onSelected)}
                }}catch(e:Exception){ui {busy=false;alert("Основной движок",e.message?:"Не удалось проверить движок.")}}
            }
        }
    }
    private fun offerPrimaryChoice(force:Boolean=false,startup:Boolean=false) {
        if(loading||isFinishing||isDestroyed||primaryChooser?.isShowing==true||(!force&&ClientPrimarySelection.selected(this)!=null))return
        var confirmDraft:(()->Unit)?=null
        val content=EngineUpdatePrimaryUi.updatesView(this,primaryHost,firstLaunch=true,onDraft={confirmDraft=it},optionalOnboarding=startup)
        primaryChooser=ThemedDialogBuilder(this,compactActions=startup)
            .setView(CompactUi.scroll(this,content,.72f).apply {
                tag="primary-choice-scroll";setPadding(dp(20),dp(20),dp(20),dp(4));isVerticalScrollBarEnabled=false
            })
            .setPositiveButton("Выбрать",null).apply {
                if(startup)setNegativeButton("Не нужно") {dialog,_->
                    prefs.edit().putBoolean("primaryOnboardingDeclined",true).apply()
                    dialog.dismiss()
                    continueStartupChoices()
                }else setNegativeButton("Позже",null)
            }.create().also {dialog->
                dialog.setOnDismissListener {primaryChooser=null;pendingPrimaryConnection=null}
                dialog.setOnShowListener {dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    tag="primary-choice-confirm";setOnClickListener {if(!working())confirmDraft?.invoke()}
                }}
                dialog.show()
            }
    }
    private fun startupChoices() {
        if(RuAppTunnelNotice.handle(this))return
        if(!tvUi&&offerCommunityUpdateNotice())return
        val fresh=savedConfig.isBlank()&&catalogue.entries().isEmpty()&&ClientPrimarySelection.selected(this)==null
        val testing=BuildConfig.DEBUG&&intent.getBooleanExtra("test_no_prompts",false)
        if(!testing&&!tvUi&&prefs.getBoolean(ExperienceFirstLaunch.PENDING,false)) {
            if(experienceChooser?.isShowing==true)return
            onboardingVisible=true
            experienceChooser=ExperienceFirstLaunch.show(this){
                experienceChooser=null;onboardingVisible=false;routingScreenCache.clear();render();startupChoices()
            }
            return
        }
        if(!testing&&UsageFeatures.needsFirstChoice(prefs.getString(UsageFeatures.KEY,null),prefs.getBoolean(UsageFeatures.ASKED,false),fresh)) {
            onboardingVisible=true
            usageChooser=UsageFeaturesUi.firstLaunch(this){usageChooser=null;onboardingVisible=false;continueStartupChoices()}
        }else continueStartupChoices()
    }
    private fun offerCommunityUpdateNotice():Boolean {
        if(isFinishing||isDestroyed||BuildConfig.DEBUG&&intent.getBooleanExtra("test_no_prompts",false))return false
        if(communityUpdateDialog?.isShowing==true)return true
        val info=runCatching {packageManager.getPackageInfo(packageName,0)}.getOrNull()?:return false
        val installation=info.firstInstallTime
        val seenInstallation=prefs.getLong(CommunityUpdateNotice.INSTALLATION,-1)
        val seen=prefs.getInt(CommunityUpdateNotice.VERSION,-1)
        val show=CommunityUpdateNotice.shouldShow(BuildConfig.VERSION_NAME,seen,installation,seenInstallation,info.lastUpdateTime)
        if(!show)return false
        if(!prefs.edit().putLong(CommunityUpdateNotice.INSTALLATION,installation)
                .putInt(CommunityUpdateNotice.VERSION,BuildConfig.VERSION_CODE).commit())return false
        onboardingVisible=true
        communityUpdateDialog=ThemedDialogBuilder(this).setTitle("Сообщество MCRF")
            .setMessage("В Telegram — новости, помощь и обсуждение MCRF.")
            .setPositiveButton("Перейти"){_,_->McrfCommunityLink.open(this)}
            .setNegativeButton("Закрыть",null).show().also {dialog->
                dialog.setOnDismissListener {communityUpdateDialog=null;onboardingVisible=false;startupChoices()}
            }
        return true
    }
    private fun continueStartupChoices() {
        if(isFinishing||isDestroyed)return
        val pending=pendingPrimaryInstallKind
        if(ClientPrimarySelection.selected(this)==null&&(pending!=null||!prefs.getBoolean("primaryOnboardingDeclined",false)&&!selectedConnectionHasOwnEngine())){
            if(pending!=null&&EnginePackages.missing(this,setOf(pending)).isEmpty())engineInstallConfirmed(pending)else offerPrimaryChoice(startup=pending==null)
            return
        }
        batteryPrompt()
        AppUpdates.onStart(this)
        resumeWantedOnLaunch()
        checkStartupAccess()
    }

    private fun selectedConnectionHasOwnEngine():Boolean {
        if(automatic)return false
        val entry=findSelected()?:return false
        val vpn=UsageFeatures.preferredVpn(UsageFeaturesUi.selected(this),prefs.getBoolean("tun",true))
        return entry.carrier?.let {BsNativeContract.connectionHint(this,it,vpn)}
            ?: (WgAddonPolicy.standaloneProfile(entry,vpn,false)&&WgAddonPolicy.standaloneHint(this)||
                StandaloneRouterSelection.hint(this,entry,vpn))
    }
    private fun checkStartupAccess(){
        if(startupAccessStarted||BuildConfig.DEBUG&&intent.getBooleanExtra("test_no_prompts",false))return
        startupAccessStarted=true
        val revision=navigationRevision
        startupAccessWorker.execute {
            val result=try{DirectAccessCheck.check(applicationContext)}catch(_:Exception){null}
            runOnUiThread {if(!isFinishing&&!isDestroyed&&result!=null)startupAccessPending=revision to result}
        }
    }
    private fun offerStartupAccess(){
        val pending=startupAccessPending?:return
        if(onboardingVisible||working())return
        startupAccessPending=null
        if(pending.first!=navigationRevision||current !in setOf("Главная",ClientSettingsNavigation.WHITELISTS))return
        if(pending.second.google==DirectAccessCheck.Outcome.CANCELLED||pending.second.gitlab==DirectAccessCheck.Outcome.CANCELLED)return
        if(!pending.second.anyInternetResponse&&(pending.second.google==DirectAccessCheck.Outcome.RESTRICTED||pending.second.gitlab==DirectAccessCheck.Outcome.RESTRICTED)){
            alert("Проверка доступа","Android не разрешил проверку напрямую. Это не подтверждает белые списки; настройки VPN и системные ограничения не изменены.")
            return
        }
        if(pending.second.anyInternetResponse){
            if(UsageFeatures.visible("Главная",UsageFeaturesUi.selected(this)))navigate("Главная")
        }else {
            if(UsageFeatures.whitelists(UsageFeaturesUi.selected(this)))navigate(ClientSettingsNavigation.WHITELISTS)
            alert("Возможны белые списки","Оба выбранных сайта не ответили напрямую. Возможно, сейчас работают белые списки; также проверь наличие сети. Текущее подключение не изменено.")
        }
    }
    private val scrollPositions = mutableMapOf<String, Int>()
    private var observedNetworkProfile=NetworkProfilesRuntime.revision
    private var observedWidgetSelection=McrfHomeWidget.selectionRevision
    private data class ScreenState(val page: String, val positions: Map<String, Int>, val pendingImport: EngineImportUi.State?, val pendingLink: String?, val settingsOrigin: String,val settingsDirectEntry:Boolean,val connectionPage:String,val advancedOrigin:String)
    private companion object {var hiddenScreenState:ScreenState?=null}
    private val refresh = object : Runnable {
        override fun run() {
            offerStartupAccess()
            if(!loading&&observedNetworkProfile!=NetworkProfilesRuntime.revision) {
                observedNetworkProfile=NetworkProfilesRuntime.revision
                selected=prefs.getString("selected","").orEmpty();automatic=prefs.getBoolean("automatic",false)
                catalogueRefreshRequested=true;catalogueProfileRefreshRequested=true
            }
            if(!working()&&observedWidgetSelection!=McrfHomeWidget.selectionRevision){
                observedWidgetSelection=McrfHomeWidget.selectionRevision
                selected=prefs.getString("selected","").orEmpty()
                automatic=prefs.getBoolean("automatic",false)
                refreshSelectedServer()
            }
            deliverCatalogueRefresh()
            if(observedBsSwitch!=McrfVpnService.autoBsSwitchSerial){
                observedBsSwitch=McrfVpnService.autoBsSwitchSerial
                if(current in setOf("Главная",ClientSettingsNavigation.WHITELISTS)&&UsageFeatures.whitelists(UsageFeaturesUi.selected(this@MainActivity)))navigate(ClientSettingsNavigation.WHITELISTS)
                toast("Похоже, работают белые списки. Подключение переключено.")
            }
            if(observedVpnSwitch!=McrfVpnService.autoVpnSwitchSerial){
                observedVpnSwitch=McrfVpnService.autoVpnSwitchSerial
                if(current in setOf("Главная",ClientSettingsNavigation.WHITELISTS)&&UsageFeatures.visible("Главная",UsageFeaturesUi.selected(this@MainActivity)))navigate("Главная")
                toast("Доступ восстановлен. Подключено сохранённое VPN-подключение.")
            }
            status?.apply { text = McrfVpnService.status; setTextColor(if (McrfVpnService.status.startsWith("Ошибка")) Loft.ERROR else Loft.INK) }
            updateHomeControl()
            pageRefresh?.invoke()
            drainRulesTile()
            if(!loading&&!catalogueRefreshInFlight&&(catalogueProfileRefreshRequested||
                current in setOf("Главная",ClientSettingsNavigation.WHITELISTS)&&!working()&&
                (catalogueRefreshRequested||SystemClock.elapsedRealtime()-lastCatalogueRefresh>=3000))) {
                val profileChanged=catalogueProfileRefreshRequested
                catalogueRefreshRequested=false;catalogueProfileRefreshRequested=false
                catalogueRefreshInFlight=true;lastCatalogueRefresh=SystemClock.elapsedRealtime()
                worker.execute {
                    val changed=try {catalogue.refreshPresentationFromStorage()}catch(_:Exception){null}
                    ui {
                        catalogueRefreshInFlight=false
                        if(changed!=null)catalogueRefreshDelivery.changed(changed,profileChanged)
                        else if(profileChanged)catalogueProfileRefreshRequested=true
                        deliverCatalogueRefresh()
                    }
                }
            }
            openPendingLink()
            if(engineImport.state==null&&!onboardingVisible){AppUpdates.offerPending(this@MainActivity);EngineStartupUpdates.offerPending(this@MainActivity)}
            // Native automatic deadlines can expire while this prompt is visible.
            // Retire that window so it cannot starve later live challenges.
            carrierChallengePromptId?.let {id->
                val live=if(id.startsWith("openflux:"))OpenFluxVerificationRequests.registry.get(id.removePrefix("openflux:"))!=null else CarrierChallenge.get(id)!=null
                if(!live)carrierChallengeDialog?.dismiss()
            }
            if(carrierChallengeDialog?.isShowing!=true&&!onboardingVisible)CarrierChallenge.unopened()?.let { request ->
                request.opened=true
                carrierChallengePromptId=request.id
                carrierChallengeDialog=ThemedDialogBuilder(this@MainActivity).setTitle("Подтверждение VK").setMessage("Для подключения VK просит капчу. Открыть страницу проверки?")
                    .setNegativeButton("Отмена") { _, _ -> if(!CarrierChallenge.respondAsync(request.id,"error:cancelled"))request.opened=false }
                    .setPositiveButton("Открыть") { _, _ -> startActivity(Intent(this@MainActivity,CarrierCaptchaActivity::class.java).putExtra("request",request.id)) }
                    .setOnCancelListener { if(!CarrierChallenge.respondAsync(request.id,"error:cancelled"))request.opened=false }.show().also {dialog->
                        dialog.setOnDismissListener {if(carrierChallengePromptId==request.id){carrierChallengeDialog=null;carrierChallengePromptId=null}}
                    }
            }
            if(carrierChallengeDialog?.isShowing!=true&&!onboardingVisible)OpenFluxVerificationRequests.registry.unopened(includeInline=true,includeHttp=OpenFluxHttpVerificationPolicy.productionEnabled)?.let {request->
                request.opened.set(true)
                val promptId="openflux:${request.id}"
                carrierChallengePromptId=promptId
                fun cancelFlux(){OpenFluxVerificationRequests.registry.cancel(request.id);OpenFluxVerificationUi.cancel(this@MainActivity,request.id)}
                carrierChallengeDialog=ThemedDialogBuilder(this@MainActivity).setTitle("Проверка OpenFlux")
                    .setMessage(if(request.http) "Скрипт запросил свою страницу проверки.\n\nСтраница открывается вручную в отдельном окне. Запросы передаются только текущему обработчику ядра; прямой доступ страницы к сети отключён. Внешние ресурсы и cookie-сессии не поддерживаются. Ответ передаётся отдельной кнопкой; выход отменяет проверку."
                        else if(request.inline) "Провайдер запросил встроенную проверку.\n\nСтраница открывается вручную в отдельном окне без доступа к сети. Ответ передаётся только кнопкой «Отправить». При выходе из окна незавершённая проверка отменяется; потребуется новый запрос."
                        else "Провайдер запросил ручную проверку.\n\nСайт: ${request.page.origin}\n\nВ отдельном окне сначала можно проверить адрес, затем открыть страницу.")
                    .setNegativeButton("Отмена"){_,_->cancelFlux()}
                    .setPositiveButton("Открыть"){_,_->
                        try{startActivity(OpenFluxVerificationUi.intent(this@MainActivity,request.id,request.inline,request.http))}
                        catch(_:Exception){
                            if(request.http){cancelFlux();alert("OpenFlux","Не удалось открыть окно текущей проверки. Нужен новый запрос; повторное открытие старой страницы запрещено.")}
                            else{OpenFluxVerificationRequests.registry.reopenAfterRecreate(request.id);alert("OpenFlux","Не удалось открыть окно текущей проверки. Запрос сохранён до истечения его времени.")}
                        }
                    }
                    .setOnCancelListener{cancelFlux()}.show().also {dialog->
                        dialog.setOnDismissListener {if(carrierChallengePromptId==promptId){carrierChallengeDialog=null;carrierChallengePromptId=null}}
                    }
            }
            handler.postDelayed(this, 750)
        }
    }
    /** Debug diagnostics only: fixed phase names and monotonic durations, never saved values or exceptions. */
    private fun startupTiming(stage: String, startedNs: Long) {
        if (!BuildConfig.DEBUG) return
        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startedNs) / 1_000_000L
        runCatching { android.util.Log.d("MCRF_STARTUP", "$stage=${elapsedMs}ms") }
    }
    private inline fun <T> startupStage(stage: String, action: () -> T): T {
        if (!BuildConfig.DEBUG) return action()
        val startedNs = SystemClock.elapsedRealtimeNanos()
        try { return action() } finally { startupTiming(stage, startedNs) }
    }
    private fun startupFirstDraw(startedNs: Long) {
        if (!BuildConfig.DEBUG) return
        val renderedNs = SystemClock.elapsedRealtimeNanos()
        val tree = shell.viewTreeObserver
        tree.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (tree.isAlive) tree.removeOnPreDrawListener(this)
                startupTiming("ui_first_predraw", renderedNs)
                return true
            }
        })
        tree.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            private var posted = false
            override fun onDraw() {
                if (posted) return
                posted = true
                // Removal during onDraw is forbidden. Post also waits until this actual frame has drawn.
                shell.post {
                    if (tree.isAlive) tree.removeOnDrawListener(this)
                    if (!isFinishing && !isDestroyed) {
                        startupTiming("ui_first_draw_ready", startedNs)
                        startupTiming("process_first_draw_ready", android.os.Process.getStartElapsedRealtime() * 1_000_000L)
                    }
                }
            }
        })
        shell.invalidate()
    }
    override fun onCreate(state: Bundle?) {
        updateScreenOrientation()
        ClientSettingsRegistry.register()
        val restoreProblem = try { AndroidBackup.applyRestoredPreferences(this); false } catch (_: Exception) { true }
        ExperienceFirstLaunch.prepare(this)
        ConnectionAppearance.applyMergedDefault(prefs)
        // Decide migration before first-launch defaults create durable settings.
        runCatching {ExperienceModeStore(this).load()}
        if(!tvUi)HomeUiTheme.applyV2Defaults(prefs)
        runCatching {LauncherIcons.applyOnFirstOpen(this,HomeUiTheme.mode(prefs).family)}
        UserThemeColorsUi.configure(this)
        applyAppearancePalette()
        super.onCreate(state); catalogue = Connections(this); routing = RoutingStore(this)
        layoutEditor.restore(state?.getString("constructorDraft"))
        engineImport = EngineImportUi(this)
        telegram=TelegramBridge(this){telegramControls?.update();miniature?.updateTelegram()}
        receiveConfigLink(intent)
        pendingBackupPath = state?.getString("backupPath")
        pendingPrimaryInstallKind=prefs.getString("pendingPrimaryInstallKind",null)
        selected = prefs.getString("selected", "").orEmpty(); automatic = prefs.getBoolean("automatic", false)
        // The old standalone toggle no longer exists. Preserve a currently live
        // legacy session, but never carry its hidden flag into a new connection.
        if(automatic&&!active()){automatic=false;prefs.edit().putBoolean("automatic",false).apply()}
        if (state != null) { helpExpertTarget=state.getString("helpExpertTarget"); current = state.getString("page", current); scrollPositions[current] = state.getInt("scroll", 0); settingsOrigin = state.getString("settingsOrigin", "Главная");returnToDeployVk=state.getBoolean("returnToDeployVk");selectedDeployRecipe=state.getString("selectedDeployRecipe") }
        val retained = (lastNonConfigurationInstance as? ScreenState)?:hiddenScreenState
        hiddenScreenState=null
        lastConnectionPage=retained?.connectionPage?:state?.getString("connectionPage")?:"Главная"
        settingsDirectEntry=state?.getBoolean("settingsDirectEntry")?:false
        retained?.let {settingsDirectEntry=it.settingsDirectEntry}
        advancedOrigin=retained?.advancedOrigin?:state?.getString("advancedOrigin")?:ClientSettingsNavigation.ROOT
        lastSettingsPage=state?.getString("lastSettingsPage")?.takeIf {ClientSettingsNavigation.isSettings(it)&&it!=ClientSettingsNavigation.INVITE}?:lastSettingsPage
        retained?.let { current = it.page; scrollPositions.putAll(it.positions); pendingConfigLink = it.pendingLink ?: pendingConfigLink; settingsOrigin = it.settingsOrigin }
        val restoredPage=current
        current = when (current) { "Журнал" -> "Логи";else->ClientSettingsNavigation.canonical(current) }
        trafficCaptureOrigin=state?.getString("trafficCaptureOrigin")?:"Главная"
        trafficCaptureFromAssistant=state?.getBoolean("trafficCaptureFromAssistant")?:false
        state?.getBundle("trafficCapturePage")?.let {saved->trafficCapturePage=TrafficCapturePage(this).apply {restore(saved)}}
        if(tvUi&&!TvUi.settingsVisible(this,current))current=ClientSettingsNavigation.ROOT
        if(current!=restoredPage)scrollPositions.remove(restoredPage)?.let {scrollPositions[current]=it}
        settingsOrigin=ClientSettingsNavigation.canonical(settingsOrigin)
        shell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = Loft.Backdrop(); isFocusableInTouchMode = !tvUi; defaultFocusHighlightEnabled=false; clipChildren = false; clipToPadding = false }
        SystemBarsUi.apply(this)
        shell.setOnApplyWindowInsetsListener { _,insets->
            applyShellInsets(insets)
            insets
        }
        setContentView(shell)
        if (!dashboardLayout()) ColdLaunchSwarm.begin(this, shell)
        TvUi.outlineFocus(shell)
        render(); shell.requestApplyInsets();ProbeCoordinator.observe(probeRefresh)
        if(intent.getBooleanExtra(TrafficCapturePage.OPEN,false)){
            intent.removeExtra(TrafficCapturePage.OPEN)
            openTrafficCapture()
        }
        if(BuildConfig.DEBUG&&packageName.endsWith(".ui20261120")&&intent.getBooleanExtra("mcrf_motion_preview",false)) {
            intent.removeExtra("mcrf_motion_preview")
            shell.postDelayed({
                if(!isFinishing&&!isDestroyed&&shell.isAttachedToWindow) {
                    runCatching {
                        Class.forName("org.mcrf.client.DebugMotionPreview",true,classLoader)
                            .getMethod("show",MainActivity::class.java).invoke(null,this)
                    }.onFailure {alert("Предпросмотр","Не удалось открыть тестовый предпросмотр.")}
                }
            },5000)
        }
        // Measure the saved-connections loading window, not ActivityTotal or time before the loading UI.
        val startupQueuedNs = if (BuildConfig.DEBUG) SystemClock.elapsedRealtimeNanos() else 0L
        worker.execute {
            startupTiming("load_queue", startupQueuedNs)
            try {
                if (restoreProblem) throw java.io.IOException("Pending restore preferences could not be applied")
                // Install the preference observer before startup/default writers; snapshots stay off UI.
                startupStage("history_observer") { runCatching {ChangeHistoryStore.local(applicationContext)} }
                startupStage("catalogue_load") { catalogue.load();catalogue.warmServerGroups() }
                startupTiming("catalogue_ready", startupQueuedNs)
                startupStage("recover_warp") { recoverWarpSelection() }
                startupStage("routing_load") { routing.load() }
                var saved = startupStage("profile_read") { ProfileStore(this).read() }
                startupStage("local_proxy_settings") { LocalProxySettings.value(this) }
                val direct = BuildConfig.DEBUG && saved.isEmpty() && intent.getBooleanExtra("test_direct", false)
                if (direct) saved = assets.open("direct.json").use { String(ImportIO.read(it), Charsets.UTF_8) }
                savedConfig = saved
                val startupUiQueuedNs = if (BuildConfig.DEBUG) SystemClock.elapsedRealtimeNanos() else 0L
                ui { loading = false;
                    startupTiming("ui_queue_wait", startupUiQueuedNs)
                    startupStage("ui_render") {
                        val requested=deferredNavigation.take(); if(requested!=null&&!direct)navigate(requested)else render()
                    }
                    shell.post { ColdLaunchSwarm.pageReady(this) }
                    startupFirstDraw(startupQueuedNs)
                    retained?.pendingImport?.let(engineImport::attach)
                    if (direct) {
                        openDiagnosticPage(); tun?.isChecked = true; prepareConnection(true)
                    } else if (!handleQuickTile()) {
                        ColdLaunchSwarm.afterReveal(this) {
                            if (BuildConfig.DEBUG) startupTiming(
                                "process_interface_revealed", android.os.Process.getStartElapsedRealtime() * 1_000_000L
                            )
                            startupChoices()
                            EngineStartupUpdates.onOpen(this)
                        }
                    }
                }
            } catch (_: Exception) { ui { loading = false; deferredNavigation.take(); render(); alert("Подключения", "Не удалось открыть сохранённые подключения. Исходные файлы не изменены.") };return@execute }
            // The saved UI does not depend on optional job/package scheduling. Keep
            // these failures separate from a catalogue/route read failure.
            runCatching {RemoteRoutingSchedule.cancelRetired(this)}
            runCatching {SubscriptionUpdates.initialize(this,prefs)}
            if(!(BuildConfig.DEBUG&&intent.getBooleanExtra("test_direct",false)))
                runCatching {SubscriptionOpenRefresh.onOpen(this,catalogue.subscriptions().isNotEmpty())}
            runCatching {EngineUpdateSchedule.schedule(this);EngineUpdates.recover(this)}
        }
    }
    private fun deliverCatalogueRefresh() {
        val update=catalogueRefreshDelivery.take(
            animationResumed&&!loading&&!working()&&!catalogueProfileRefreshRequested&&!catalogueRefreshInFlight,
            ConnectionAppearance.isConnection(current))
        when(update) {
            CatalogueRefreshDelivery.Update.PAGE->if(current=="Логи"||current==ClientSettingsNavigation.TRAFFIC)
                pageRefresh?.invoke() else render()
            CatalogueRefreshDelivery.Update.SERVERS->{
                refreshConnectionServers(connectionSectionWhitelists())
                captchaControlsRefresh?.invoke();updateHomeControl()
            }
            CatalogueRefreshDelivery.Update.NONE->Unit
        }
    }
    private var dashboardConnection: ((String, ExpressivePowerButton.Phase, Boolean, Boolean) -> Unit)? = null
    internal val statisticsLinkHistory=LinkProbeHistory()

    @Suppress("DEPRECATION")
    private fun applyShellInsets(insets:WindowInsets) {
        val expressive=dashboardLayout()
        val bars:android.graphics.Insets
        val keyboard:Int
        if(Build.VERSION.SDK_INT>=30) {
            bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            keyboard=insets.getInsets(WindowInsets.Type.ime()).bottom
        }else {
            val bottom=insets.systemWindowInsetBottom
            val navigation=insets.stableInsetBottom.coerceAtMost(bottom)
            bars=android.graphics.Insets.of(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,insets.systemWindowInsetRight,navigation)
            keyboard=if(bottom>navigation)bottom else 0
        }
        val bottom=ExpressiveBackdrop.bottomInsets(expressive,bars.bottom,keyboard)
        if(shell.paddingLeft!=bars.left||shell.paddingTop!=bars.top||
            shell.paddingRight!=bars.right||shell.paddingBottom!=bottom.shell)
            shell.setPadding(bars.left,bars.top,bars.right,bottom.shell)
        if(expressive)applyExpressiveBottomInset(bottom.floatingBar)
    }

    private fun applyExpressiveBottomInset(inset:Int) {
        val nav=expressiveNavigation?:return
        val navLayout=nav.layoutParams as FrameLayout.LayoutParams
        if(navLayout.bottomMargin!=inset) {navLayout.bottomMargin=inset;nav.layoutParams=navLayout}
        expressiveBottomFade?.let {fade->
            val fadeLayout=fade.layoutParams
            if(fadeLayout.height!=dp(96)+inset) {fadeLayout.height=dp(96)+inset;fade.layoutParams=fadeLayout}
        }
        val scroll=activeScroll
        val content=scroll?:page
        val wideDock=expressiveWideDock
        val reserved=dp(88)+inset
        val padding=(if(wideDock==null)reserved else if(content===expressiveWideHome)0 else inset)+
            if(scroll==null)expressiveBaseBottomPadding else 0
        if(content.paddingBottom!=padding)content.setPadding(content.paddingLeft,content.paddingTop,content.paddingRight,padding)
        if(wideDock!=null&&wideDock.paddingBottom!=reserved)
            wideDock.setPadding(wideDock.paddingLeft,wideDock.paddingTop,wideDock.paddingRight,reserved)
    }

    private fun updateScreenOrientation() {
        val orientation = when {
            tvUi -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            dashboardLayout() -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    fun render() {
        updateScreenOrientation()
        updateTrafficCaptureWindow()
        expressiveSwipe.reset()
        expressiveWideHomeSection?.let {section->expressiveWideHome?.let {scrollPositions[section]=it.scrollY}}
        val previousFocusTag=if(tvUi&&renderedPage==current)shell.findFocus()?.tag as? String else null
        layoutEditor.beginRender()
        val shownFeatures=UsageFeaturesUi.selected(this)
        if(!dashboardLayout()&&current in setOf(ClientSettingsNavigation.SERVERS,ClientSettingsNavigation.TRAFFIC))current="Главная"
        if(!UsageFeatures.visible(current,shownFeatures))current=when {
            UsageFeatures.visible("Главная",shownFeatures)->"Главная"
            UsageFeatures.whitelists(shownFeatures)->ClientSettingsNavigation.WHITELISTS
            UsageFeatures.Feature.WARP in shownFeatures->"WARP"
            else->"Настройки"
        }
        if(current!="Логи"&&!ClientSettingsNavigation.visible(current,settingsExperience().first))current=ClientSettingsNavigation.ROOT
        updateSystemBack()
        val expressive=dashboardLayout()
        val expressiveHome=ConnectionAppearance.isConnection(current)
        val wideHome=if(expressive&&!layoutEditor.editing&&ExpressiveBackdrop.wide(contentWidthDp()))
            ConnectionAppearance.section(lastConnectionPage,UsageFeatures.visible("Главная",shownFeatures),UsageFeatures.whitelists(shownFeatures))
        else null
        val expressiveWallpaper=expressive&&prefs.getBoolean(ExpressiveWallpaper.ENABLED,false)
        SystemBarsUi.apply(this,expressive)
        if(ClientSettingsNavigation.isRoutes(current)) {
            val routePage=ClientSettingsNavigation.routePage(current)
            if(prefs.getString(ClientSettingsNavigation.ROUTES_PAGE_KEY,null)!=routePage)
                prefs.edit().putString(ClientSettingsNavigation.ROUTES_PAGE_KEY,routePage).apply()
        }
        if(current==ClientSettingsNavigation.ROOT)settingsDirectEntry=false
        deployUi?.detach();deployUi=null
        if(ConnectionAppearance.isConnection(current))lastConnectionPage=current
        pendingSettingsSave?.let { handler.removeCallbacks(it); it.run() }; pendingSettingsSave = null
        if(expressiveWallpaper){
            // One full-window surface covers both the content and the system insets.
            shell.background=null
            val previous=expressiveWallpaperDrawable
            expressiveWallpaperDrawable=ExpressiveWallpaper.background(this,shell,expressiveHome,previous)
            window.setBackgroundDrawable(expressiveWallpaperDrawable)
        }else {
            expressiveWallpaperDrawable?.let {
                it.stopAnimation()
                it.bindScene(null)
                expressiveWallpaperDrawable=null
                window.setBackgroundDrawable(Loft.rootBackground(this))
            }
            shell.background=Loft.rootBackground(this)
        }
        val animatePage = !expressiveSwipeCommit && renderedPage != null && renderedPage != current && renderedPage!=ClientSettingsNavigation.VK
        renderedPage?.let { name -> activeScroll?.let { scrollPositions[name] = it.scrollY } }
        renderedPage = current
        renderedLoading=loading
        // Keep the navigation attached so page renders cannot cancel its transition.
        expressiveGearCenter=expressiveNavigation?.findViewWithTag<View>(DashboardUi.SETTINGS_GEAR)
            ?.takeIf {it.width>0}?.let {it.left+it.width/2f}
        expressiveNavGeometry=expressiveNavigation?.geometry()
        for(index in shell.childCount-1 downTo 0)if(shell.getChildAt(index)!==bottomNavigation)shell.removeViewAt(index)
        if(expressive)bottomNavigation?.let(shell::removeView)
        expressiveNavigation=null
        expressiveBottomFade=null
        expressiveWideHome=null
        expressiveWideHomeSection=null
        expressiveWideDock=null
        shell.clipChildren=false
        source = null; port = null; tun = null; connect = null; status = null; connectionHint = null;connectionTarget=null;connectionAddress=null;connectionStreams=null;orbitRoutingLabel=null;connectionProgress=null;connectionIndicator=null;isolationUpgradeNotice=null
        connectionDock?.close();connectionDock=null;connectionToolbar=null;homeAssistantEye=null
        miniature?.let {edgePanelScroll=it.scrollOffset();it.animate()?.cancel()}; miniature = null; miniatureShown = false; serversPanel = null
        compactConnection=null;compactConnectionHeader=null;compactConnectionShown=false
        dashboardConnection=null
        selectedServer = null; homeLayout = null; modeSwitch = null; modeHint = null
        telegramControls=null
        pageRefresh=null;autoControlsRefresh=null;selectionPolicyRefresh=null;captchaControlsRefresh=null;directTunControlsRefresh=null
        val scroll = object : ScrollView(this) { override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val available=MeasureSpec.getSize(widthSpec)
            val width=if(tvUi||wideHome!=null)available else min(available,dp(720))
            homeLayout?.fit(width-page.paddingLeft-page.paddingRight, MeasureSpec.getSize(heightSpec)-page.paddingTop-page.paddingBottom)
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightSpec)
        } }
        activeScroll = scroll; scroll.defaultFocusHighlightEnabled=false; scroll.isFillViewport = true; scroll.clipToPadding = false; scroll.isVerticalScrollBarEnabled = false; scroll.overScrollMode = View.OVER_SCROLL_NEVER
        fun FrameLayout.LayoutParams.reservePinnedEdge()=apply {
            if(!loading&&isEdgePanelPinned()){
                if(EdgePanelAppearance.left(prefs))leftMargin=dp(pinnedEdgeWidthDp()) else rightMargin=dp(pinnedEdgeWidthDp())
            }
        }
        fun viewportContent()=FrameLayout.LayoutParams(-1,-1,Gravity.CENTER_HORIZONTAL)
        page = LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            tag="screen-$current"
            val connectionPage=ConnectionAppearance.isConnection(current)
            val fullOrbit=connectionPage&&orbitEnabled()&&!loading
            val horizontal=when {
                tvUi->32
                fullOrbit->0
                expressive->expressiveHorizontalPadding(connectionPage)
                connectionPage->16
                else->24
            }
            val top=if(fullOrbit)0 else if(connectionPage)6 else if(expressive)24 else 14
            val bottom=if(fullOrbit||expressive&&connectionPage)0 else if(connectionPage)6 else if(expressive)16 else 24
            setPadding(dp(horizontal),dp(top),dp(horizontal),dp(bottom))
            isFocusableInTouchMode=!tvUi
            // This is a focus sink, not a control. Native focus fill otherwise
            // washes out the whole page after keyboard navigation or unlock.
            defaultFocusHighlightEnabled=false
        }
        scroll.addView(page)
        // A live blur forces the rules list through another render target on entry.
        // Use the themed navigation surface on this screen to keep rule binding responsive.
        val frost=expressive&&current!=ClientSettingsNavigation.ROUTES&&
            ExpressiveBackdrop.enabled(android.os.Build.VERSION.SDK_INT,resources.configuration.screenWidthDp,
            expressiveHome,prefs.getBoolean(ExpressiveBackdrop.ENABLED,true))
        val backdrop=if(frost)ExpressiveBackdrop(this,expressiveWallpaperDrawable,Loft.BACKGROUND,
            ExpressiveBackdrop.intensity(prefs))else null
        viewport=(backdrop?:FrameLayout(this)).apply {clipToPadding=false}
        // Center the page inside the reduced viewport. Centering a child with
        // a one-sided margin in FrameLayout also shifts it into the opposite edge.
        val pageViewport=if(!loading&&isEdgePanelPinned())FrameLayout(this).also {
            viewport.addView(it,FrameLayout.LayoutParams(-1,-1,Gravity.LEFT or Gravity.TOP).reservePinnedEdge())
        }else viewport
        val homePane=wideHome?.let {FrameLayout(this).apply {tag="expressive-wide-home"}}
        val wideDock=homePane?.let {LinearLayout(this).apply {
            tag="expressive-wide-dock"
            orientation=LinearLayout.VERTICAL
            setPadding(dp(32),0,dp(32),0)
        }}.also {expressiveWideDock=it}
        fun attachWideHome(scroller:ScrollView,section:String) {
            scroller.tag="expressive-wide-home-scroll"
            expressiveWideHome=scroller
            expressiveWideHomeSection=section
            checkNotNull(homePane).addView(LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                addView(scroller,LinearLayout.LayoutParams(-1,0,1f))
                addView(checkNotNull(wideDock),LinearLayout.LayoutParams(-1,-2))
            },FrameLayout.LayoutParams(-1,-1))
        }
        val swipePage=if(homePane!=null&&expressiveHome) {
            attachWideHome(scroll,current)
            View(this).apply {tag="expressive-wide-empty-page";pageViewport.addView(this,viewportContent())}
        } else {
            pageViewport.addView(scroll,viewportContent())
            scroll
        }
        expressiveWallpaperDrawable?.bindScene(backdrop)
        val stage=when {
            homePane!=null->LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL
                viewport.tag="expressive-wide-pages"
                addView(homePane,LinearLayout.LayoutParams(0,-1,1f))
                addView(viewport,LinearLayout.LayoutParams(0,-1,1f))
            }
            expressive->FrameLayout(this).apply {addView(viewport,FrameLayout.LayoutParams(-1,-1))}
            else->viewport
        }
        val navigationAbove=tvUi||navigationPosition()==BottomNavigationStyle.TOP
        shell.addView(stage,if(navigationAbove&&bottomNavigation?.parent===shell)1 else 0, LinearLayout.LayoutParams(-1, 0, 1f))
        val logsScreen=current=="Логи"||current==ClientSettingsNavigation.TRAFFIC
        if(logsScreen || current==ClientSettingsNavigation.DIAGNOSTICS||!loading&&orbitEnabled()&&ConnectionAppearance.isConnection(current)) {scroll.removeView(page);pageViewport.removeView(scroll);pageViewport.addView(page,viewportContent());activeScroll=null}
        val heading = when {
            current=="Диагностика"->"Конфигурация"
            current=="Главная"||expressive&&current==ClientSettingsNavigation.ROOT->"Подключение"
            expressive&&current==ClientSettingsNavigation.APPEARANCE->"Интерфейс"
            current==ClientSettingsNavigation.ROUTES->"Маршруты"
            current==ClientSettingsNavigation.TRAFFIC->"Статистика"
            else->ClientSettingsNavigation.tabTitle(current)
        }
        if(ClientSettingsNavigation.isRoutes(current))page.addView(RoutingPage.sections(this,current,::navigate),space(0,12))
        val expressiveNoTitle=expressive&&current in setOf(ClientSettingsNavigation.SERVERS,
            ClientSettingsNavigation.ROOT,ClientSettingsNavigation.APPEARANCE)
        if (!expressiveNoTitle && !ConnectionAppearance.isConnection(current) && current!=ClientSettingsNavigation.DIAGNOSTICS) {
            val protectHeading=expressive&&(ClientSettingsNavigation.isSettings(current)||ClientSettingsNavigation.isRoutes(current))
            val title=text(heading,26,if(protectHeading)materialHeadingColor(true) else if(expressive)Loft.ACCENT else Loft.INK).apply {
                tag="screen-heading"
                if(expressive) adaptWallpaperText(this,currentTextColor)
                if(!expressive)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
                setAccessibilityHeading(true)
            }
            if(current==TrafficCapturePage.TITLE)page.addView(LinearLayout(this).apply {
                gravity=Gravity.CENTER_VERTICAL
                addView(iconButton("back","Вернуться на предыдущий экран").apply {
                    tag="traffic-capture-back"
                    if(resources.configuration.layoutDirection==View.LAYOUT_DIRECTION_RTL)scaleX=-1f
                    setOnClickListener {backFromTrafficCapture()}
                },LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginEnd=dp(8)})
                addView(title,LinearLayout.LayoutParams(0,-2,1f))
            },space(0,12))else if(current==ClientSettingsNavigation.ROOT)page.addView(LinearLayout(this).apply {
                gravity=Gravity.CENTER_VERTICAL
                addView(title,LinearLayout.LayoutParams(0,-2,1f))
                addView(engineRecoveryButton(),LinearLayout.LayoutParams(dp(48),dp(48)))
                addView(inviteSettingsButton(),LinearLayout.LayoutParams(dp(48),dp(48)))
            },space(0,20))else if(ClientSettingsNavigation.isSettings(current))page.addView(LinearLayout(this).apply {
                gravity=Gravity.CENTER_VERTICAL;tag="settings-section-heading"
                addView(settingsBackButton(),LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginEnd=dp(8)})
                addView(title,LinearLayout.LayoutParams(0,-2,1f))
            },space(0,20))else if(!ClientSettingsNavigation.isRoutes(current))page.addView(title,space(0,20))
        }
        // Until the asynchronous catalogue read completes, an empty in-memory
        // list is not an empty saved catalogue (nor a subscription read error).
        if (loading) {
            val loadingHost=if(current in setOf("Главная",ClientSettingsNavigation.WHITELISTS))card().apply {
                tag="servers-loading";addView(text(if(current==ClientSettingsNavigation.WHITELISTS)"Серверы БС"else"Серверы VPN",21,Loft.INK))
                page.addView(this,space(0,16))
            }else page
            loadingHost.addView(AppearanceMotion.loading(this),space(16,12))
            loadingHost.addView(text("Загружаем сохранённые подключения…",14,Loft.MUTED).apply {
                tag="catalogue-loading-message";gravity=Gravity.CENTER
                accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
            },space(0,16))
        } else if(dashboardLayout()&&ConnectionAppearance.isConnection(current)) {
            renderDashboardHome(page,dock=wideDock)
        } else when (current) { ClientSettingsNavigation.ANUBIS -> page.addView(AppLaunchGroupsUi.view(this)); "Маршрутизация" -> RoutingPage(this, routing, openWarp = { navigate("WARP") }).build(page); ClientSettingsNavigation.SCHEDULE -> schedule(); "WARP" -> page.addView(warp().build(this),space(0,16)); ClientSettingsNavigation.WHITELISTS -> whiteLists(); "Настройки" -> settings(); "Логи" -> journal(); "Диагностика" -> diagnostics(); ClientSettingsNavigation.DIAGNOSTICS -> ConnectionDiagnosticsUi.build(this,page); in ClientSettingsNavigation.children -> settingsPage(current)
            ClientSettingsNavigation.SERVERS -> page.addView(serverCard(false).also {
                serversPage().build(it,scrollHint=scrollPositions[ClientSettingsNavigation.SERVERS]?:0)
            },space(0,12))
            ClientSettingsNavigation.TRAFFIC -> LogsPage(this).build(page,showStatistics=true)
            TrafficCapturePage.TITLE -> (trafficCapturePage?:TrafficCapturePage(this).also {trafficCapturePage=it})
                .display(page,animationResumed)
            else -> home()
        }
        if(homePane!=null&&!expressiveHome) {
            val section=checkNotNull(wideHome)
            val homeContent=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                setPadding(dp(32),dp(6),dp(32),0)
            }
            val homeScroll=ScrollView(this).apply {
                isFillViewport=true
                isVerticalScrollBarEnabled=false
                overScrollMode=View.OVER_SCROLL_NEVER
                defaultFocusHighlightEnabled=false
                addView(homeContent)
                addOnLayoutChangeListener(object:View.OnLayoutChangeListener {
                    override fun onLayoutChange(view:View,l:Int,t:Int,r:Int,b:Int,oldL:Int,oldT:Int,oldR:Int,oldB:Int) {
                        removeOnLayoutChangeListener(this)
                        scrollTo(0,scrollPositions[section]?:0)
                    }
                })
            }
            attachWideHome(homeScroll,section)
            if(!loading)renderDashboardHome(homeContent,section,wideDock)
        }
        if(!loading&&!tvUi&&!EdgePanelAppearance.homeControls(prefs))miniature=EdgeConnectionControls(this,telegram,::toggleEdgeConnection).apply {
            val edge=if(EdgePanelAppearance.left(prefs))Gravity.LEFT else Gravity.RIGHT
            viewport.addView(this,FrameLayout.LayoutParams(dp(EdgePanelAppearance.width(prefs)),-2,Gravity.CENTER_VERTICAL or edge))
            restoreScroll(edgePanelScroll)
        }
        if(!loading&&!tvUi&&!dashboardLayout()&&!orbitEnabled()&&ConnectionAppearance.isConnection(current)){
            compactConnection=CompactConnectionBar(this,::toggleConnection).apply {
                visibility=View.GONE
                viewport.addView(this,FrameLayout.LayoutParams(-1,dp(48),Gravity.TOP).reservePinnedEdge())
            }
            scroll.setOnScrollChangeListener {_,_,_,_,_->updateCompactConnection()}
            scroll.post {updateCompactConnection()}
        }
        resourceMonitor.attach(this,viewport)
        updateHomeControl()
        if(expressive) {
            val navigationHost=homePane?:stage as FrameLayout
            val nav=ExpressiveNavigationBar(this).apply {tag="bottom-section-navigation"}
            expressiveNavigation=nav
            if(!expressiveWallpaper)expressiveBottomFade=View(this).apply {
                tag="expressive-bottom-fade"
                background=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(ExpressiveBackdrop.withOpacity(Loft.BACKGROUND,0),ExpressiveBackdrop.withOpacity(Loft.BACKGROUND,97)))
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also {navigationHost.addView(it,FrameLayout.LayoutParams(-1,dp(96),Gravity.BOTTOM))}
            navigationHost.addView(nav,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            expressiveBaseBottomPadding=page.paddingBottom
            if(activeScroll!=null){
                // Reserve room for the last item while letting the list continue beneath the pills.
                scroll.clipToPadding=expressiveHome
            }
            applyExpressiveBottomInset(0)
            updateBottomNavigation()
        } else {
            val nav=bottomNavigation?:BottomNavigationView(this,::icon).also {bottomNavigation=it}
            nav.atTop=navigationAbove
            updateBottomNavigation()
            if(nav.parent!==shell)shell.addView(nav,if(navigationAbove)0 else shell.childCount,LinearLayout.LayoutParams(-1,-2))
            (nav.layoutParams as LinearLayout.LayoutParams).apply {topMargin=if(navigationAbove)dp(6)else 0;bottomMargin=if(navigationAbove)dp(6)else 0}.also {nav.layoutParams=it}
            nav.tag=if(navigationAbove)"top-section-navigation"else"bottom-section-navigation"
        }
        shell.rootWindowInsets?.let(::applyShellInsets)
        if(expressive&&!loading&&!layoutEditor.editing) {
            expressiveSwipe.bind(pageViewport,swipePage,expressiveSwipePage(false),expressiveSwipePage(true),::buildExpressiveSwipePage,
                warmUpNeighbors=current !in ExpressiveNavigationBar.settingsTabs) {name->
                expressiveSwipeCommit=true
                try {navigate(name)}finally {expressiveSwipeCommit=false}
            }
        }
        layoutEditor.bind(page,"page:$current")
        miniature?.editContent()?.let {layoutEditor.bind(it,"edge")}
        (if(expressive)expressiveNavigation else bottomNavigation)?.visibility=
            if(layoutEditor.editing)View.GONE else View.VISIBLE
        if(layoutEditor.editing){
            val header=layoutEditor.header("page:$current")
            val tabEditor=layoutEditor.tabEditor(navigationItems(),::openNavigationTab)
            fun panelMargins()=LinearLayout.LayoutParams(-1,-2).apply {
                marginStart=dp(8);marginEnd=dp(8);topMargin=dp(4);bottomMargin=dp(4)
            }
            if(navigationAbove)shell.addView(layoutEditor.panel(header,tabEditor),0,panelMargins())
            else {
                shell.addView(layoutEditor.panel(header),0,panelMargins())
                shell.addView(layoutEditor.panel(tabEditor),panelMargins())
            }
        }
        AppTypography.applyTree(shell)
        MathTextMotion.bindTree(shell)
        if(!tvUi)page.requestFocus()
        val pageName = current
        if (animatePage && current!=ClientSettingsNavigation.VK && DashboardUi.motionEnabled(this)) {
            page.alpha = .94f
            page.animate().alpha(1f).setDuration(105).start()
        }
        val anchor=pendingSettingsAnchor.takeUnless {loading}
        if(anchor!=null) {
            pendingSettingsAnchor=null
            HelpSettingTarget.await(this,page,scroll,anchor)
        }
        // Restore position before the new hierarchy's FIRST visible frame.
        // A posted scroll briefly painted the top after Apply and other saves.
        scroll.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw():Boolean {
                if(activeScroll!==scroll){
                    scroll.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
                if(tvUi) {
                    val previous=previousFocusTag?.let {shell.findViewWithTag<View>(it)}
                    if(previous?.requestFocus()!=true&&shell.findFocus()==null) TvUi.firstAction(shell)?.requestFocus()
                }
                scroll.viewTreeObserver.removeOnPreDrawListener(this)
                if(anchor==null)scroll.scrollTo(0,scrollPositions[pageName]?:0)
                updateMiniature(false)
                if(!loading)ColdLaunchSwarm.pageReady(this@MainActivity)
                return true
            }
        })
    }
    fun applyUserThemeColors() {
        UserThemeColorsUi.configure(this)
        applyAppearancePalette()
        window.setBackgroundDrawable(Loft.rootBackground(this))
        routingScreenCache.clear()
        render()
    }
    internal fun dashboardLayout()=!tvUi&&HomeUiTheme.mode(prefs).expressive
    internal var dashboardEdgeCollapsed=true
    internal fun orbitEnabled()=!tvUi&&HomeUiTheme.mode(prefs).orbit
    internal fun mergedConnections()=tvUi||dashboardLayout()||prefs.getBoolean(ConnectionAppearance.MERGED,true)
    internal fun isEdgePanelPinned()=!tvUi&&EdgePanelAppearance.pinned(prefs)
    private fun navigationPosition()=if(dashboardLayout())BottomNavigationStyle.BOTTOM
        else BottomNavigationStyle.position(prefs.getString(BottomNavigationStyle.POSITION,null))
    private fun pinnedEdgeWidthDp()=if(isEdgePanelPinned())EdgePanelAppearance.width(prefs) else 0
    internal fun contentWidthDp()=(resources.configuration.screenWidthDp-pinnedEdgeWidthDp()).coerceAtLeast(1)
    internal fun refreshAutoSelectionUi(){
        selectionPolicyRefresh?.invoke()
        miniature?.updateAutoSelection()
    }
    private fun applyAppearancePalette(){
        AppTypography.configure(this)
        val theme=if(tvUi)HomeUiTheme.Mode.AMOLED_BACKGROUND else HomeUiTheme.mode(prefs)
        HomeUiTheme.amoled=theme.orbit
        HomeUiTheme.amoledGradient=theme==HomeUiTheme.Mode.AMOLED_BACKGROUND
        HomeUiTheme.concept=theme.family.concept
        val dark=!theme.light
        HomeUiTheme.expressive=if(theme.expressive)DashboardUi.palette(this,dark)else null
        Loft.apply(dark)
        setTheme(if(dark)R.style.AppThemeDark else R.style.AppTheme)
    }
    internal fun applyWallpaperPaletteIfEnabled() {
        if(!isDestroyed&&!isFinishing&&dashboardLayout()&&prefs.getBoolean(ExpressiveWallpaper.ENABLED,false)&&
            prefs.getBoolean(ExpressiveWallpaper.MATCH_COLORS,true)&&HomeUiTheme.expressive!=DashboardUi.palette(this,Loft.dark))
            applyUserThemeColors()
    }

    internal fun refreshWallpaperAppearance() {
        if(prefs.getBoolean(ExpressiveWallpaper.MATCH_COLORS,true))applyUserThemeColors() else render()
    }

    private var pendingSettingsAnchor:String?=null
    internal fun wallpaperSettingsSearchRequested()=pendingSettingsAnchor?.let {anchor->
        anchor in setOf("expressive-wallpaper-remove",ExpressiveWallpaper.GRAYSCALE_OFFLINE,ExpressiveWallpaper.MATCH_COLORS)||
            ExpressiveWallpaper.Option.entries.any {it.key==anchor}
    }==true
    private var helpExpertTarget:String?=null
    internal fun searchExperience()=settingsExperience().first
    internal fun openHelpSetting(target:String,anchor:String?){
        if(!tvUi&&ExperienceModeStore(this).load()==ExperienceMode.SIMPLE&&(!ClientSettingsNavigation.visible(target,ExperienceMode.SIMPLE)||anchor=="backup-settings"))helpExpertTarget=target
        if(target==ClientSettingsNavigation.DEPLOY&&(anchor=="deploy-servers-and-panels"||anchor=="deploy-new-installation"))
            deployNavigation.push(AndroidDeployBrowserUi.Destination())
        pendingSettingsAnchor=anchor
        navigate(target)
    }
    fun openAdvanced(anchor:String) {
        pendingSettingsAnchor=anchor
        navigate(ClientSettingsNavigation.ADVANCED)
    }
    /** A catalogue mutation must refresh even when navigation would keep the same tab. */
    fun showImportedConnections(entries:List<ServerImport.Server>) {
        reconcileSelection(true)
        val destination=ConnectionSections.importDestination(entries)
        if(ConnectionSections.needsNavigation(destination,current))navigate(requireNotNull(destination))else render()
    }
    fun navigate(name: String) {
        // Re-selecting an already visible tab is not a refresh. Keep the same
        // controls, focus and scroll position (also after alias normalization).
        if(name==ClientSettingsNavigation.ANUBIS&&!AnubisRouteAccess.allowed(this))return
        if(name=="WARP"&&!showWarpTools())return
        if(name==ClientSettingsNavigation.INVITE){InviteCodeUi(this){kinds->engineImport.showEngines(kinds)}.show();return}
        if(name=="VPN"){navigate("Главная");return}
        if(name in setOf(ClientSettingsNavigation.CAPTCHA,ClientSettingsNavigation.CONNECTIONS)){navigate(ConnectionAppearance.section(settingsOrigin,UsageFeatures.visible("Главная",UsageFeaturesUi.selected(this)),UsageFeatures.whitelists(UsageFeaturesUi.selected(this)))?:"Главная");return}
        if(name==ClientSettingsNavigation.TLS){openAdvanced("advanced-tls");return}
        if(name==ClientSettingsNavigation.XRAY){openAdvanced("advanced-xray");return}
        if(name==ClientSettingsNavigation.GEO){openAdvanced("advanced-geo");return}
        if(name==ClientSettingsNavigation.SHARING){pendingSettingsAnchor="lan-sharing-page";navigate(ClientSettingsNavigation.VPN);return}
        val canonical=ClientSettingsNavigation.canonical(name)
        if(canonical!=name){navigate(canonical);return}
        if(tvUi&&!TvUi.settingsVisible(this,name))return
        val target=if(name=="Журнал")"Логи"else name
        if(helpExpertTarget!=null&&target!=helpExpertTarget)helpExpertTarget=null
        if(!loading&&!renderedLoading&&target==current&&renderedPage==current&&pendingSettingsAnchor==null)return
        navigationRevision++
        if (loading) {deferredNavigation.capture(name);return}
        if(!UsageFeatures.visible(name,UsageFeaturesUi.selected(this))){current="Главная";render();return}
        if(switchConnectionSection(target))return
        activeScroll?.let { scrollPositions[current] = it.scrollY }
        if(name==ClientSettingsNavigation.ADVANCED&&current!=ClientSettingsNavigation.ADVANCED)advancedOrigin=current
        if(current!=TrafficCapturePage.TITLE&&ClientSettingsNavigation.isSettings(name)&&!ClientSettingsNavigation.isSettings(current)){
            settingsOrigin=current;settingsDirectEntry=name!=ClientSettingsNavigation.ROOT
        }
        if(ClientSettingsNavigation.isSettings(current))lastSettingsPage=current
        if(name==ClientSettingsNavigation.ROOT)settingsDirectEntry=false
        val legacyServers=name==ClientSettingsNavigation.SERVERS&&!dashboardLayout()
        current=if(legacyServers)"Главная"else target
        render()
        if(legacyServers)activeScroll?.post { serversPanel?.let { activeScroll?.smoothScrollTo(0,it.top) } }
    }
    internal fun openTrafficCapture(fromAssistant:Boolean=false) {
        if(tvUi||current==TrafficCapturePage.TITLE)return
        trafficCaptureOrigin=current
        trafficCaptureFromAssistant=fromAssistant
        navigate(TrafficCapturePage.TITLE)
    }
    private fun backFromTrafficCapture() {
        val previous=trafficCaptureOrigin.takeUnless {it==TrafficCapturePage.TITLE}?:"Главная"
        val reopenAssistant=trafficCaptureFromAssistant
        trafficCaptureFromAssistant=false
        navigate(previous)
        if(reopenAssistant)SmartHelpUi.show(this)
    }
    private fun updateTrafficCaptureWindow() {
        val secure=android.view.WindowManager.LayoutParams.FLAG_SECURE
        if(current==TrafficCapturePage.TITLE){
            if(window.attributes.flags and secure==0){window.addFlags(secure);trafficCaptureSecure=true}
        }else{
            trafficCapturePage?.hide()
            if(trafficCaptureSecure){window.clearFlags(secure);trafficCaptureSecure=false}
        }
    }
    fun openDeployVkSettings() {
        returnToDeployVk=true
        settingsOrigin="Автодеплой"
        navigate(ClientSettingsNavigation.VK)
    }
    private fun updateSystemBack() {
        if(android.os.Build.VERSION.SDK_INT<33)return
        if(current!="Главная"&&systemBackCallback==null){
            val callback=android.window.OnBackInvokedCallback {onBackPressed()}
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback)
            systemBackCallback=callback
        }else if(current=="Главная"){
            systemBackCallback?.let {onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)};systemBackCallback=null
        }
    }
    @Deprecated("Legacy back dispatch for the Activity-based UI")
    override fun onBackPressed() {
          if(current==TrafficCapturePage.TITLE){backFromTrafficCapture();return}
          if(current=="Автодеплой"&&deployUi?.back()==true)return
          else if(current==ClientSettingsNavigation.VK&&returnToDeployVk){returnToDeployVk=false;navigate("Автодеплой")}
          else if(current==ClientSettingsNavigation.ANUBIS)navigate(ClientSettingsNavigation.ROUTES)
          else if(tvUi&&ClientSettingsNavigation.isSettings(current)&&current!=ClientSettingsNavigation.ROOT)navigate(ClientSettingsNavigation.ROOT)
          else if(ClientSettingsNavigation.isSettings(current))navigate(ClientSettingsNavigation.back(current,settingsOrigin,settingsDirectEntry,advancedOrigin))
        else if(current=="Логи"&&dashboardLayout())navigate(ClientSettingsNavigation.TRAFFIC)
        else if(current=="Диагностика")navigate(settingsOrigin)
        else if(current!="Главная")navigate("Главная")
        else if((activeScroll?.scrollY?:0)>0)activeScroll?.smoothScrollTo(0,0)
        else super.onBackPressed()
    }
    internal fun settingsBackButton()=iconButton("back","Вернуться в родительское меню").apply {
        tag="settings-section-back"
        if(resources.configuration.layoutDirection==View.LAYOUT_DIRECTION_RTL)scaleX=-1f
        setOnClickListener {navigate(ClientSettingsNavigation.back(current,settingsOrigin,false,advancedOrigin))}
    }
    private fun connectionButton(action:()->Unit):View {
        val style=connectionStyle()
        return if(ConnectionAppearance.isToggle(style))ToggleConnectionButton(this,action,style,native=style==ConnectionAppearance.TOGGLE)
        else ForgeConnectionButton(this,connectionMotion,style,ConnectionAppearance.exit(prefs.getString(ConnectionAppearance.EXIT,null)),action).apply {resumeAnimation(animationResumed)}
    }
    private fun connectionStyle()=if(tvUi)ConnectionAppearance.TOGGLE else ConnectionAppearanceUi.style(this)
    private fun home(whitelists:Boolean=false) {
        val wideTv=tvUi&&resources.configuration.screenWidthDp>=680
        val controlsColumn=if(wideTv)LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
        }else page
        val serverColumn=if(wideTv)LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
        }else page
        if(wideTv)page.addView(LinearLayout(this).apply {
            tag="tv-connection-columns"
            isBaselineAligned=false
            addView(controlsColumn,LinearLayout.LayoutParams(0,-2,2f).apply {marginEnd=dp(20)})
            addView(serverColumn,LinearLayout.LayoutParams(0,-2,3f))
        },space(0,24))
        val connectionCard=card().apply {tag=if(whitelists)"bs-connection-card"else"vpn-connection-card"}
        compactConnectionHeader=connectionCard
        val control=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL;tag=if(whitelists)"whitelist-connection-control"else"home-connection-control";setPadding(0,dp(2),0,dp(2))}
        val style=connectionStyle()
        val cardAction={
            if(!ConnectionAppearance.isToggle(style)&&(connectionPreparationError!=null||ConnectionPresentation.failed(McrfVpnService.status)||LastConnectionFailure.detail()!=null)&&!active()&&!working())navigate("Логи")
            else toggleConnection()
        }
        val orbit=orbitEnabled()
        if(orbit){
            connectionCard.background=null
            connectionCard.setPadding(dp(8),0,dp(8),0)
        }
        val concept=HomeUiTheme.concept
        concept?.let {ConceptConnectionLayout.surface(connectionCard,it)}
        val sideOnly=style==ConnectionAppearance.SIDE_ONLY&&concept==null
        val orbitToggle=orbit&&ConnectionAppearance.isToggle(style)
        connect=if(concept!=null)button("Подключиться",true).apply {
            tag="concept-connection-action"
            isAllCaps=concept==HomeUiTheme.Concept.BRUTALIST
            textSize=if(concept==HomeUiTheme.Concept.BRUTALIST)19f else 16f
            maxLines=Int.MAX_VALUE;ellipsize=null
            if(concept==HomeUiTheme.Concept.SWISS)background=ConceptConnectionLayout.swissConnectionButton(this@MainActivity)
            setOnClickListener {toggleConnection()}
        }else if(sideOnly||orbit&&!orbitToggle)null else connectionButton {toggleConnection()}
        val custom=connect is ForgeConnectionButton
        if(custom)connectionCard.setOnClickListener {cardAction()}
        val compact=prefs.getBoolean(ConnectionAppearance.COMPACT,true)
        val controls=object:LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
                if(custom&&!compact)connect?.layoutParams?.width=((View.MeasureSpec.getSize(widthMeasureSpec)-paddingLeft-paddingRight)*.8f).toInt().coerceAtLeast(1)
                super.onMeasure(widthMeasureSpec,heightMeasureSpec)
            }
        }.apply {gravity=Gravity.CENTER;orientation=LinearLayout.VERTICAL}
        if(orbit) {
            orbitRoutingLabel=RoutingProfileUi.labels(this)
            status=ConnectionCaptionView(this).apply {
                textSize=14f;maxLines=2;gravity=Gravity.START;tag="orbit-connection-status"
                letterSpacing=.05f
                accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
                setOnClickListener {
                    val challenge=CarrierChallenge.pendingManual()
                    if(challenge!=null)startActivity(Intent(this@MainActivity,CarrierCaptchaActivity::class.java).putExtra("request",challenge.id))
                    else if(connectionPreparationError!=null||ConnectionPresentation.failed(McrfVpnService.status)||LastConnectionFailure.detail()!=null)navigate("Логи")
                    else if(showingOrbitRouting||sideOnly)
                        RoutingProfileUi.show(this@MainActivity,McrfVpnService.selectedId.takeIf {active()}?:findSelected()?.id)
                    else toggleConnection()
                }
            }
            val statusRow=connectionStatusRow(requireNotNull(status),true)
            val pixelLoading=AppearanceMotion.pixelLoading(this)
            // Reserve identical space for both caption lines, stream count and the optional pixel indicator.
            controls.minimumHeight=maxOf(dp(ToggleConnectionButton.HEIGHT_DP),
                requireNotNull(status).lineHeight*2+(connectionStreams?.lineHeight?:0)+dp(if(pixelLoading)28 else 8))
            if(orbitToggle){
                controls.addView(LinearLayout(this).apply {
                    gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false;tag="connection-toggle-progress-row"
                    addView(connect,LinearLayout.LayoutParams(dp(ToggleConnectionButton.WIDTH_DP),dp(ToggleConnectionButton.HEIGHT_DP)).apply {marginEnd=dp(12)})
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation=LinearLayout.VERTICAL
                        addView(statusRow,LinearLayout.LayoutParams(-1,-2))
                        if(pixelLoading)connectionProgress=ConnectionStatusProgress(this@MainActivity,captionInBar=false,visualOnly=true,pixelAnchor=status){}.also {
                            addView(it,LinearLayout.LayoutParams(-1,-2))
                        }
                    },LinearLayout.LayoutParams(0,-2,1f))
                },LinearLayout.LayoutParams(-1,-2))
            }else{
                controls.addView(statusRow,LinearLayout.LayoutParams(-1,-2))
                if(pixelLoading)connectionProgress=ConnectionStatusProgress(this,captionInBar=false,visualOnly=true,pixelAnchor=status){}.also {
                    controls.addView(it,LinearLayout.LayoutParams(-1,-2))
                }
            }
        }else if(concept!=null) {
            controls.addView(connect,LinearLayout.LayoutParams(-1,-2))
        }else if(connect is ToggleConnectionButton) {
            val toggleRow=LinearLayout(this).apply {orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;tag="connection-toggle-progress-row";isBaselineAligned=false}
            toggleRow.addView(connect,LinearLayout.LayoutParams(dp(ToggleConnectionButton.WIDTH_DP),dp(ToggleConnectionButton.HEIGHT_DP)).apply {marginEnd=dp(12)})
            connectionProgress=ConnectionStatusProgress(this,captionInBar=false) {phase->
                if(phase==ConnectionProgressState.Phase.FAILED)navigate("Логи")
            }.also {progress->
                toggleRow.addView(LinearLayout(this).apply {
                    orientation=LinearLayout.VERTICAL
                    addView(connectionStatusRow(progress.captionView,alignStart=true),LinearLayout.LayoutParams(-1,-2))
                    addView(progress,LinearLayout.LayoutParams(-1,-2))
                },LinearLayout.LayoutParams(0,-2,1f))
            }
            controls.addView(toggleRow,LinearLayout.LayoutParams(-1,-2))
        }else if(connect!=null)controls.addView(connect,LinearLayout.LayoutParams(if(compact)dp(ConnectionAppearance.COMPACT_SCENE_DP)else -1,dp(if(compact)ConnectionAppearance.COMPACT_SCENE_DP else ConnectionAppearance.EXPANDED_SCENE_DP)))
        control.addView(controls,LinearLayout.LayoutParams(-1,-2).apply {bottomMargin=dp(4)})
        if(!orbit)status=ConnectionCaptionView(this).apply {text="Отключено";textSize=12f;setTextColor(Loft.MUTED);gravity=Gravity.CENTER;tag="home-connection-status";setPadding(dp(8),dp(2),dp(8),dp(2));visibility=if(connect is ToggleConnectionButton)View.GONE else View.VISIBLE}
        if(!orbit)connectionHint=text("",12,Loft.MUTED).apply {
            gravity=Gravity.CENTER;maxLines=3;ellipsize=TextUtils.TruncateAt.END;tag="home-connection-hint"
            setPadding(dp(8),dp(4),dp(8),dp(6));minimumHeight=dp(36)
            setOnClickListener {
                val challenge=CarrierChallenge.pendingManual().takeIf {connectionSectionWhitelists()}
                if(challenge!=null)startActivity(Intent(this@MainActivity,CarrierCaptchaActivity::class.java).putExtra("request",challenge.id))
                else if(custom)cardAction()
                else if(connectionPreparationError!=null||ConnectionPresentation.failed(McrfVpnService.status)||LastConnectionFailure.detail()!=null)navigate("Логи")
            }
        }
        if(concept!=null){
            val label=if(whitelists)"Подключение БС" else "Подключение VPN"
            control.removeView(controls)
            controls.removeView(connect)
            connectionHint?.apply {minimumHeight=0;gravity=Gravity.START;maxLines=Int.MAX_VALUE;ellipsize=null}
            control.addView(ConceptConnectionLayout.build(this,concept,label,
                connectionStatusRow(requireNotNull(status),alignStart=true),requireNotNull(status),
                connectionTargetView(alignStart=true),connectionHint,requireNotNull(connect),
                if(concept==HomeUiTheme.Concept.TERMINAL)TerminalGlobe(this) else null),LinearLayout.LayoutParams(-1,-2))
        }else if(!orbit){
        val details=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL
            if(custom||sideOnly)addView(connectionStatusRow(requireNotNull(status),alignStart=compact||sideOnly));addView(connectionHint);addView(connectionTargetView(alignStart=sideOnly))}
        if(sideOnly)listOf(status,connectionHint).forEach {it?.gravity=Gravity.START}
        if(custom&&compact){
            control.removeView(controls)
            val sceneRow=LinearLayout(this).apply {gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false;tag="connection-scene-status-row"
                addView(controls,LinearLayout.LayoutParams(dp(ConnectionAppearance.COMPACT_SCENE_DP),dp(ConnectionAppearance.COMPACT_SCENE_DP)).apply {marginEnd=dp(8)})
                addView(details,LinearLayout.LayoutParams(0,-2,1f))}
            listOf(status,connectionHint,connectionTarget,connectionAddress).forEach {it?.gravity=Gravity.START}
            control.addView(sceneRow,LinearLayout.LayoutParams(-1,-2))
        }else control.addView(details,LinearLayout.LayoutParams(-1,-2))
        }

        connectionCard.addView(control,space(0,if(orbit)0 else 6))
        isolationUpgradeNotice=text("Изоляция пока не применяется: обновите движок и переподключите VPN. Открыть обновления",13,Loft.INK).apply {
            tag="connection-isolation-upgrade"
            visibility=View.GONE;minHeight=dp(48);gravity=Gravity.CENTER_VERTICAL
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener {navigate(ClientSettingsNavigation.UPDATES)}
        }.also {connectionCard.addView(it,space(0,6))}
        tun = Switch(this).apply { isChecked = if(active())prefs.getBoolean("tun",true)else UsageFeatures.preferredVpn(UsageFeaturesUi.selected(this@MainActivity),prefs.getBoolean("tun",true)) }
        modeSwitch = ModeSwitch(this, tun!!.isChecked, java.util.function.Consumer { changeMode(it) })
        modeSwitch?.tag="home-mode-switch"
        modeSwitch?.visibility=if(UsageFeatures.showModeSwitch(UsageFeaturesUi.selected(this)))View.VISIBLE else View.GONE
        modeHint = text("", 11, Loft.MUTED).apply { maxLines = 2; gravity = Gravity.CENTER }

        controlsColumn.addView(connectionCard)
        if(!tvUi&&(!whitelists||!mergedConnections()))VkUpgradeNotice.add(this,controlsColumn,catalogue::entries)
        val inlineControls=!tvUi&&EdgePanelAppearance.homeControls(prefs)
        val toolbar=if(concept==null||inlineControls)LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;tag="connection-toolbar-host"
        }else null
        connectionToolbar=toolbar
        if(inlineControls||tvUi){
            val tools=card().apply {
                tag="connection-controls-block"
                if(orbit){
                    background=null
                    setPadding(dp(12),dp(4),dp(12),0)
                }
                addView(autoBsChoice(),LinearLayout.LayoutParams(-1,-2))
                addView(LinearLayout(this@MainActivity).apply {
                    tag="connection-mode-actions";gravity=Gravity.END or Gravity.CENTER_VERTICAL
                    addView(modeSwitch,LinearLayout.LayoutParams(0,-2,1f))
                },space(6,8))
                toolbar?.let {addView(it,LinearLayout.LayoutParams(-1,-2))}
            }
            controlsColumn.addView(tools,space(12,0))
        }else {
            toolbar?.let {controlsColumn.addView(it,space(0,0))}
        }
        val serverCard=serverCard(whitelists)
        serversPage().build(serverCard,whitelistOnly=whitelists,controlsHost=connectionToolbar?:serverCard,scrollHint=scrollPositions[current]?:0)
        serversPanel=serverCard
        serverColumn.addView(serverCard,if(orbit)LinearLayout.LayoutParams(-1,0,1f)else space(if(wideTv)0 else 16,72))
        updateHomeControl()
    }
    private fun serversPage()=ServersPage(this,ServerPageActions(
        vkSettings={navigate(ClientSettingsNavigation.VK)},
        telegramProxy={try {telegram.openTelegram()}catch(_:ActivityNotFoundException){alert("Telegram","На телефоне не найден Telegram.")}},
        warp={navigate("WARP")},
        compareTransports={bs->TransportComparisonUi.show(this,bs){refreshConnectionServers(bs)}}
    ))
    internal fun openTransportComparison(){
        if(probing()||working())toast("Дождитесь завершения замера")
        else TransportComparisonUi.show(this,false){refreshConnectionServers(false)}
    }
    internal fun openEdgeTelegram(){
        try {telegram.openTelegram()}catch(_:ActivityNotFoundException){alert("Telegram","На телефоне не найден Telegram.")}
    }
    internal fun openEdgeHiddenServers(){
        val bs=connectionSectionWhitelists()
        TransportComparisonUi.showHidden(this,bs){refreshConnectionServers(bs)}
    }
    internal fun measureEdgeServers(){
        if(probing())ProbeCoordinator.cancel(this)
        else if(!working())serversPage().measureVisible(connectionSectionWhitelists())
    }
    internal fun importFromClipboard(){
        ConfigShareUi.withClipboardText(this) { value ->
            if(value.isBlank())toast("В буфере нет ссылки или конфигурации")else importDialog(value)
        }
    }
    internal fun scanServerQr() {
        if(!tvUi)startActivityForResult(Intent(this,QrScanActivity::class.java),6)
    }
    private fun refreshConnectionServers(bs:Boolean) {
        if(!ConnectionAppearance.isConnection(current)||connectionSectionWhitelists()!=bs||loading||isFinishing||isDestroyed)return
        val old=serversPanel?:return
        val host=old.parent as? ViewGroup?:return
        val index=host.indexOfChild(old);if(index<0)return
        // Build detached; the connection control, wallpaper, scroller and edge tab survive.
        val replacement=serverCard(bs)
        connectionToolbar?.removeAllViews()
        serversPage().build(replacement,whitelistOnly=bs,controlsHost=connectionToolbar?:replacement,scrollHint=activeScroll?.scrollY?:0)
        host.removeViewAt(index);host.addView(replacement,index,old.layoutParams)
        serversPanel=replacement
    }
    internal fun showConnectionServers() {
        if(!ConnectionAppearance.isConnection(current))return
        val scroll=activeScroll?:return
        val panel=serversPanel?:return
        scroll.post {
            if(activeScroll!==scroll||serversPanel!==panel||!panel.isAttachedToWindow)return@post
            val bounds=android.graphics.Rect()
            panel.getDrawingRect(bounds)
            scroll.offsetDescendantRectToMyCoords(panel,bounds)
            scroll.smoothScrollTo(0,bounds.top)
        }
    }
    private fun switchConnectionSection(target:String):Boolean {
        if(orbitEnabled()||mergedConnections()||layoutEditor.editing)return false
        if(loading||renderedLoading||renderedPage!=current||target==current||
            !ConnectionAppearance.isConnection(current)||!ConnectionAppearance.isConnection(target)||serversPanel==null)return false
        val scroll=activeScroll?:return false
        scrollPositions[current]=scroll.scrollY
        current=target;lastConnectionPage=target;renderedPage=target;page.tag="screen-$target"
        val bs=connectionSectionWhitelists()
        page.findViewWithTag<View>(if(bs)"vpn-connection-card"else"bs-connection-card")?.tag=if(bs)"bs-connection-card"else"vpn-connection-card"
        page.findViewWithTag<TextView>("concept-connection-heading")?.text=if(bs)"Подключение БС"else"Подключение VPN"
        page.findViewWithTag<View>(if(bs)"home-connection-control"else"whitelist-connection-control")?.tag=if(bs)"whitelist-connection-control"else"home-connection-control"
        refreshConnectionServers(bs)
        // Only section labels change; do not restart the connection animation or fade the page.
        updateBottomNavigation()
        val position=scrollPositions[target]?:0
        scroll.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw():Boolean {
                scroll.viewTreeObserver.removeOnPreDrawListener(this)
                if(activeScroll===scroll&&current==target){scroll.scrollTo(0,position);updateMiniature(false)}
                return true
            }
        })
        refreshAutoSelectionUi()
        updateHomeControl();return true
    }
    private var sectionSwipeStart: Pair<Float,Float>?=null
    private var sectionSwipePage: String?=null

    private fun sectionSwipesEnabled()=prefs.getBoolean("sectionSwipesEnabled",dashboardLayout())

    internal fun expressiveWideLayout()=expressiveWideHome!=null

    internal fun expressiveNavigationWidthDp():Int = contentWidthDp().let {
        if(expressiveWideLayout())it/2 else it
    }

    internal fun expressiveHomeWallpaperDim()=(
        if(expressiveWideLayout()&&!ConnectionAppearance.isConnection(current)) ExpressiveWallpaper.Option.SCREEN_DIM
        else ExpressiveWallpaper.Option.HOME_DIM
    ).read(prefs)

    private fun expressiveHorizontalPadding(home:Boolean):Int =
        when(val width=contentWidthDp()) {
            in 0..399->16
            else->if(home||ExpressiveBackdrop.wide(width))32 else 24
        }

    private fun dashboardModeSwitch(change:(Boolean)->Unit=::changeMode)=ModeSwitch(this,
        UsageFeatures.preferredVpn(UsageFeaturesUi.selected(this),prefs.getBoolean("tun",true)),
        java.util.function.Consumer {change(it)}).apply {tag="home-mode-switch"}

    private fun renderDashboardHome(content:LinearLayout,wideSection:String?=null,dock:LinearLayout?=null) {
        fun section()=wideSection?.let {
            if(mergedConnections())findSelected()?.whitelists?: (it==ClientSettingsNavigation.WHITELISTS)
            else it==ClientSettingsNavigation.WHITELISTS
        }
        dashboardConnection=DashboardUi.connection(this,content,{toggleConnection(section())},dock) {navigate(ClientSettingsNavigation.SERVERS)}
        VkUpgradeNotice.add(this,content,catalogue::entries)
        if(EdgePanelAppearance.homeControls(prefs)){
            content.addView(card().apply {
                tag="connection-controls-block"
                addView(autoBsChoice(),space(0,6))
                if(UsageFeatures.showModeSwitch(UsageFeaturesUi.selected(this@MainActivity))){
                    modeSwitch=dashboardModeSwitch {vpn->changeMode(vpn,section())}.also {addView(it,space(0,6))}
                }
            },space(8,12))
        }else {
            if(UsageFeatures.showModeSwitch(UsageFeaturesUi.selected(this))) {
                modeSwitch=dashboardModeSwitch {vpn->changeMode(vpn,section())}.also {(dock?:content).addView(it,space(0,12))}
            }
        }
    }

    internal fun homeAssistantButton()=FrameLayout(this).apply {
        tag="connection-controls-assistant"
        val eye=EyeParticleButton(this@MainActivity)
        homeAssistantEye=eye
        addView(eye,FrameLayout.LayoutParams(dp(48),dp(48),Gravity.CENTER))
    }

    private fun expressiveSwipePage(left:Boolean):String? {
        val target=expressiveSwipeTarget(left)?:return null
        if(target==ConnectionAppearance.TAB) {
            val features=UsageFeaturesUi.selected(this)
            return ConnectionAppearance.bottomTarget(UsageFeatures.visible("Главная",features),UsageFeatures.whitelists(features))
        }
        return ClientSettingsNavigation.bottomTarget(target,prefs.getString(ClientSettingsNavigation.ROUTES_PAGE_KEY,null))
    }

    private fun buildExpressiveSwipePage(name:String):ExpressivePageSwipe.Page {
        val home=ConnectionAppearance.isConnection(name)
        val wide=expressiveWideLayout()
        if(home&&wide)return ExpressivePageSwipe.Page(View(this).apply {tag="expressive-wide-empty-page"})
        val content=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            val horizontal=dp(expressiveHorizontalPadding(home))
            setPadding(horizontal,dp(if(home)6 else 24),
                horizontal,if(home)0 else dp(16))
        }
        val navInset=(expressiveNavigation?.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin?:0
        val scroll=ScrollView(this).apply {
            isFillViewport=true
            clipToPadding=home
            isVerticalScrollBarEnabled=false
            overScrollMode=View.OVER_SCROLL_NEVER
            defaultFocusHighlightEnabled=false
            setPadding(0,0,0,(if(wide)0 else dp(88))+navInset)
            addView(content)
            addOnLayoutChangeListener(object:View.OnLayoutChangeListener {
                override fun onLayoutChange(view:View,l:Int,t:Int,r:Int,b:Int,oldL:Int,oldT:Int,oldR:Int,oldB:Int) {
                    view.removeOnLayoutChangeListener(this)
                    scrollTo(0,scrollPositions[name]?:0)
                }
            })
        }
        val refresh:()->Unit=when {
            home->{
                val update=DashboardUi.connection(this,content) {navigate(ClientSettingsNavigation.SERVERS)}
                if(UsageFeatures.showModeSwitch(UsageFeaturesUi.selected(this)))
                    content.addView(dashboardModeSwitch(),space(0,12))
                ({expressiveHomeState?.show(update);Unit})
            }
            name==ClientSettingsNavigation.SERVERS->{
                val servers=card().apply {tag="vpn-server-card";background=null;setPadding(0,0,0,0)}
                serversPage().build(servers,preview=true,scrollHint=scrollPositions[name]?:0)
                content.addView(servers,space(0,12))
                ({})
            }
            name==ClientSettingsNavigation.TRAFFIC->DashboardUi.traffic(this,content,preview=true)
            ClientSettingsNavigation.isRoutes(name)->{
                DashboardUi.routingPreview(this,content,name)
                ({})
            }
            else->{
                when(name) {
                    ClientSettingsNavigation.ROOT->settings(content)
                    ClientSettingsNavigation.APPEARANCE->content.addView(UserThemeColorsUi.view(this),space(0,16))
                }
                ({})
            }
        }
        AppTypography.applyTree(content)
        refresh()
        val frame=FrameLayout(this).apply {
            tag="expressive-swipe-preview-$name"
            descendantFocusability=ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(scroll,FrameLayout.LayoutParams(
                if(!wide&&contentWidthDp()>720)dp(720) else -1,-1,Gravity.CENTER_HORIZONTAL))
        }
        return ExpressivePageSwipe.Page(frame,refresh)
    }

    private fun expressiveSwipeTarget(left:Boolean):String? {
        val categories=ExpressiveNavigationBar.settingsTabs
        val tabs=navigationItems().filter {it.id in ExpressiveNavigationBar.mainTabs}
        val rtl=shell.layoutDirection==View.LAYOUT_DIRECTION_RTL
        if(current in categories)return ExpressiveNavigationBar.adjacent(categories,current,left,rtl)
        val selected=tabs.firstOrNull {navigationSelected(it.id)}?.id?:return null
        return ExpressiveNavigationBar.adjacent(tabs.map(NavigationTab::id),selected,left,rtl)
    }

    private fun swipeHitsControl(view:View,x:Int,y:Int):Boolean {
        val bounds=android.graphics.Rect()
        if(!view.isShown||!view.getGlobalVisibleRect(bounds)||!bounds.contains(x,y))return false
        if(view.isClickable||view.isLongClickable||view is ServerSwipeRow||view is AndroidDeployDraftSwipeRow||
            view is android.webkit.WebView||view is android.widget.EditText||view is StreamCountSlider||
            dashboardLayout()&&(view is android.widget.SeekBar||view is android.widget.HorizontalScrollView))return true
        if(view is android.view.ViewGroup)for(index in view.childCount-1 downTo 0)
            if(swipeHitsControl(view.getChildAt(index),x,y))return true
        return false
    }

    override fun dispatchTouchEvent(event:android.view.MotionEvent):Boolean {
        if(ColdLaunchSwarm.consumeDismissGesture(event))return true
        val reset=event.actionMasked==MotionEvent.ACTION_UP||event.actionMasked==MotionEvent.ACTION_CANCEL
        moveAssistantEyes(event,reset)
        fun cancelChild() {
            val cancel=MotionEvent.obtain(event)
            try {cancel.action=MotionEvent.ACTION_CANCEL;super.dispatchTouchEvent(cancel)}finally {cancel.recycle()}
        }
        fun eligible():Boolean {
            val x=event.rawX.toInt();val y=event.rawY.toInt()
            val bounds=android.graphics.Rect()
            val overNavigation=expressiveNavigation?.let {it.getGlobalVisibleRect(bounds)&&bounds.contains(x,y)}==true
            return sectionSwipesEnabled()&&!layoutEditor.editing&&!loading&&!overNavigation&&::viewport.isInitialized&&
                viewport.getGlobalVisibleRect(bounds)&&bounds.contains(x,y)&&
                (dashboardLayout()&&expressiveSwipe.isSettling||!swipeHitsControl(viewport,x,y))
        }
        if(dashboardLayout()) {
            if(expressiveSwipe.touch(event,::eligible,::cancelChild))return true
            return super.dispatchTouchEvent(event)
        }
        when(event.actionMasked){
            android.view.MotionEvent.ACTION_DOWN->{
                sectionSwipeStart=if(eligible())event.rawX to event.rawY else null
                sectionSwipePage=current
            }
            android.view.MotionEvent.ACTION_MOVE->sectionSwipeStart?.let {(x,y)->
                val dx=kotlin.math.abs(event.rawX-x);val dy=kotlin.math.abs(event.rawY-y)
                if(dy>android.view.ViewConfiguration.get(this).scaledTouchSlop&&dy>dx) sectionSwipeStart=null
            }
            android.view.MotionEvent.ACTION_UP->{
                val start=sectionSwipeStart;sectionSwipeStart=null
                if(start!=null&&sectionSwipePage==current&&sectionSwipesEnabled()){
                    val dx=event.rawX-start.first;val dy=event.rawY-start.second
                    if(kotlin.math.abs(dx)>=dp(64)&&kotlin.math.abs(dx)>1.6f*kotlin.math.abs(dy)){
                        val tabs=layoutEditor.tabs(navigationItems()).map(NavigationTab::id)
                        val selected=tabs.indexOfFirst {navigationSelected(it)}
                        val adjacent=if(selected>=0)tabs.getOrNull(selected+if(dx<0)1 else -1)else null
                        if(adjacent!=null){
                            cancelChild()
                            openNavigationTab(adjacent)
                            return true
                        }
                    }
                }
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN,android.view.MotionEvent.ACTION_CANCEL->sectionSwipeStart=null
        }
        return super.dispatchTouchEvent(event)
    }

    private fun moveAssistantEyes(event:MotionEvent,reset:Boolean) {
        miniature?.particleEye?.followPointer(event.rawX,event.rawY,reset)
        homeAssistantEye?.takeIf(View::isAttachedToWindow)?.followPointer(event.rawX,event.rawY,reset)
    }

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_HOVER_MOVE ->
                moveAssistantEyes(event,false)
            android.view.MotionEvent.ACTION_HOVER_EXIT ->
                moveAssistantEyes(event,true)
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun visibleNavigationTabs():List<String> {
        val features=UsageFeaturesUi.selected(this)
        if(dashboardLayout())return ExpressiveNavigationBar.mainTabs.filter { tab ->
            tab!=ConnectionAppearance.TAB||UsageFeatures.visible("Главная",features)||UsageFeatures.whitelists(features)
        }+ClientSettingsNavigation.ROOT
        return ConnectionAppearance.tabs(mergedConnections(),
            UsageFeatures.visible("Главная",features),UsageFeatures.whitelists(features))
            .filter {it==ConnectionAppearance.TAB||ClientSettingsNavigation.visible(it,settingsExperience().first)}
    }
    private fun navigationSelected(tab:String)=when(tab){
        ClientSettingsNavigation.ROOT->ClientSettingsNavigation.isSettings(current)
        ConnectionAppearance.TAB->ConnectionAppearance.isConnection(current)
        ClientSettingsNavigation.TRAFFIC->current==ClientSettingsNavigation.TRAFFIC||current=="Логи"
        else->ClientSettingsNavigation.mainTab(current)==tab
    }
    private fun openNavigationTab(tab:String){
        if(tab==UiConstructor.RECOVER){navigate(ClientSettingsNavigation.APPEARANCE);return}
        if(tab==ConnectionAppearance.TAB){
            val features=UsageFeaturesUi.selected(this)
            ConnectionAppearance.bottomTarget(UsageFeatures.visible("Главная",features),
                UsageFeatures.whitelists(features))?.let {navigate(it)}
        }else if(tab==ClientSettingsNavigation.ROOT)navigate(if(tvUi||dashboardLayout())ClientSettingsNavigation.ROOT else ClientSettingsNavigation.settingsTabTarget(current,lastSettingsPage))
        else navigate(ClientSettingsNavigation.bottomTarget(tab,prefs.getString(ClientSettingsNavigation.ROUTES_PAGE_KEY,null)))
    }
    private fun navigationItems()=visibleNavigationTabs().map {tab->
                val joined=tab==ConnectionAppearance.TAB
                val chosen=navigationSelected(tab)
                val label=if(joined&&dashboardLayout())"Главная"else if(joined)"VPN" else ClientSettingsNavigation.tabTitle(tab)
                val description=label
                NavigationTab(tab,label,when(tab){ConnectionAppearance.TAB->if(dashboardLayout())"home"else"rkn";"Главная"->"home";"Маршрутизация"->"routes";ClientSettingsNavigation.WHITELISTS->"shield";ClientSettingsNavigation.SERVERS->"globe";ClientSettingsNavigation.TRAFFIC->"ping";"Настройки"->"gear";else->"logs"},description,chosen)
            }
    internal fun refreshUsageFeaturesUi() {
        updateBottomNavigation()
        miniature?.updateFeatureVisibility()
        updateMiniature(false)
    }

    private fun updateBottomNavigation() {
        if(dashboardLayout()) {
            expressiveNavigation?.let {nav->
                expressiveSelectedTab=DashboardUi.navigation(this,nav,navigationItems(),current,expressiveSelectedTab,expressiveGearCenter,
                    nav.geometry()?:expressiveNavGeometry,viewport as? ExpressiveBackdrop,::openNavigationTab,::navigate) {
                    if(current in ExpressiveNavigationBar.settingsTabs)
                        navigate(settingsOrigin.takeUnless(ClientSettingsNavigation::isSettings)?:"Главная")
                    else onBackPressed()
                }
            }
            return
        }
        expressiveSelectedTab=null
        val position=navigationPosition()
        val style=BottomNavigationStyle.resolve(prefs.getString(BottomNavigationStyle.KEY,null),position,HomeUiTheme.concept!=null)
        val items=navigationItems()
        bottomNavigation?.submit(layoutEditor.tabs(items),style,position,::openNavigationTab)
        bottomNavigation?.let {AppearanceMotion.bindNavigationPill(this,it,position==BottomNavigationStyle.TOP)}
    }
    private fun serverCard(whitelists:Boolean)=card().apply {
        tag=if(whitelists)"bs-server-card"else"vpn-server-card"
        if(orbitEnabled()||dashboardLayout()){background=null;setPadding(0,0,0,0)}
        selectedServer=null
    }
    internal fun openConnectionImportFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),3)
    }

    fun serverActionsMenu(anchor:View) {
        val actions=mutableListOf<Pair<String,()->Unit>>()
        if(dashboardLayout()||HomeUiTheme.concept!=null)actions.add("Сканировать QR-код" to {scanServerQr()})
        actions.add("Импортировать из файла" to ::openConnectionImportFile)
        actions.add("Ввести ссылку" to {importDialog("")})
        if(HomeUiTheme.concept==null&&!tvUi&&UsageFeatures.telegram(UsageFeaturesUi.selected(this),telegram.state.wanted,telegram.state.running))actions.add("Добавить в TG Proxy" to {try{telegram.openTelegram()}catch(_:ActivityNotFoundException){alert("Telegram","На телефоне не найден Telegram.")}})
        if(settingsExperience().first==ExperienceMode.EXPERT&&UsageFeatures.Feature.WARP in UsageFeaturesUi.selected(this))actions.add("WARP · добавить сервер" to {navigate("WARP")})
        if(HomeUiTheme.concept==null)actions.add("Логи" to {navigate("Логи")})
        if(dashboardLayout()){
            ExpressiveContextMenu.show(this,anchor,"Добавить подключение",actions.map {
                DropdownPopup.Item(it.first,selectable=false)
            }) {actions[it].second()}
            return
        }
        ThemedActionMenu(this,anchor).apply {
            actions.forEachIndexed {index,item->menu.add(0,index,index,item.first)}
            setOnMenuItemClickListener {item->actions[item.itemId].second();true};show()
        }
    }
    private fun captchaChoice(entry:ServerImport.Server?):LinearLayout {
        fun supported():ServerImport.Server? {
            val entries=catalogue.entries()
            val candidates=listOfNotNull(findSelected(),entries.firstOrNull {it.id==BsAutoSelectionPolicy.last(prefs,true)},entries.firstOrNull {it.id==entry?.id})
            return candidates.firstOrNull {it.protocol in SwgProfile.TYPES&&it.carrier!=null}
        }
        lateinit var choice:ModeSwitch
        choice=ModeSwitch(this,CarrierCaptchaMode.automatic(supported()?.carrier?.optString("captcha_mode","auto")?:"auto"),java.util.function.Consumer {automatic->
            val target=supported()
            if(target!=null&&!working())run(Operation {
                catalogue.setCaptchaMode(target.id,automatic)
                "Режим капчи сохранён. Применится при следующем подключении."
            },false,Runnable {captchaControlsRefresh?.invoke()})
        },listOf("Авто","Вручную"),listOf("",""),true)
        choice.tag="captcha-mode-switch";choice.contentDescription="Капча выбранного сервера"
        captchaControlsRefresh={
            choice.setMode(CarrierCaptchaMode.automatic(supported()?.carrier?.optString("captcha_mode","auto")?:"auto"),true)
            choice.setAvailable(supported()!=null&&!working())
        }
        captchaControlsRefresh?.invoke()
        return connectionOptionRow("Капча","home-captcha-settings",choice)
    }
    private fun connectionOptionRow(label:String,rowTag:String,choice:View)=LinearLayout(this).apply {
        orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false;tag=rowTag;minimumHeight=dp(48)
        addView(text(label,11,Loft.MUTED).apply {
            gravity=Gravity.CENTER_VERTICAL;setSingleLine(false);maxLines=3;setHorizontallyScrolling(false);includeFontPadding=false
            setAutoSizeTextTypeUniformWithConfiguration(9,11,1,android.util.TypedValue.COMPLEX_UNIT_SP)
        },LinearLayout.LayoutParams(0,dp(48),1.15f).apply {rightMargin=dp(8);gravity=Gravity.CENTER_VERTICAL})
        addView(choice,if(choice.minimumWidth>0)LinearLayout.LayoutParams(choice.minimumWidth,dp(48)).apply {gravity=Gravity.CENTER_VERTICAL}
            else LinearLayout.LayoutParams(0,dp(48),1f).apply {gravity=Gravity.CENTER_VERTICAL})
    }
    private fun directTunChoice():LinearLayout {
        fun saved()=CsqttDirectTunSettings.selected(prefs::getBoolean)
        fun state():CsqttDirectTunSettings.UiState {
            val bs=connectionSectionWhitelists()
            val running=catalogue.entries().firstOrNull {it.id==McrfVpnService.selectedId}.takeIf {active()}
            val entry=running?:findSelected()
            val vpn=if(active()||working())prefs.getBoolean("tun",true)
                else UsageFeatures.preferredVpn(UsageFeaturesUi.selected(this),prefs.getBoolean("tun",true))
            val csqtt=entry?.whitelists==true&&entry.carrier?.optString("type")=="csqtt"
            val pending=working()||McrfVpnService.cleanupPending()
            val blocked=when {
                running!=null&&!running.whitelists->"Сначала отключите соединение в разделе VPN."
                !bs||!vpn||!csqtt||pending->null // Do not probe native capabilities on unrelated/hidden controls.
                else->CsqttDirectTunSupport.unavailableReason(this,entry?.carrier,vpn)
            }
            return CsqttDirectTunSettings.state(saved(),bs,vpn,csqtt,pending,blocked)
        }
        lateinit var refresh:()->Unit
        val choice=ModeSwitch(this,saved(),java.util.function.Consumer {enabled->
            val current=state()
            if(enabled!=current.selected) {
                if(!current.canSet(enabled))toast(current.reason?:"Тестовый режим недоступен.")
                else {
                    fun change() {
                        // Recheck after the confirmation: selection/mode/native support may have changed.
                        val latest=state()
                        if(!latest.canSet(enabled))toast(latest.reason?:"Тестовый режим недоступен.")
                        else if(!prefs.edit().putBoolean(CsqttDirectTunSettings.KEY,enabled).commit())
                            alert(CsqttDirectTunSettings.TITLE,"Не удалось сохранить настройку.")
                        else McrfVpnService.directTunChanged(this)
                        refresh()
                    }
                    if(active())ThemedDialogBuilder(this).setTitle("Переподключить CSQTT?")
                        .setMessage(if(enabled)"Эксперимент: соединение будет переподключено напрямую в Rust, без обычных правил, автовыбора и сетевых политик MCRF для этого подключения."
                            else "Соединение будет переподключено с обычными правилами MCRF.")
                        .setNegativeButton("Отмена",null).setPositiveButton("Переключить"){_,_->change()}.show()
                    else change()
                }
            }
            refresh()
        },listOf("Вкл","Выкл"),listOf("",""),true).apply {
            tag="bs-direct-tun-switch";contentDescription=CsqttDirectTunSettings.TITLE
        }
        val info=button("i",false).apply {
            tag="bs-direct-tun-help";DropdownStyle.apply(this@MainActivity,this)
            contentDescription="Справка: ${CsqttDirectTunSettings.TITLE}"
            setOnClickListener {alert(CsqttDirectTunSettings.TITLE,CsqttDirectTunSettings.HELP)}
        }
        val controls=LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false
            addView(choice,LinearLayout.LayoutParams(0,dp(48),1f))
            addView(info,LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginStart=dp(4)})
        }
        val reason=text("",11,Loft.MUTED).apply {
            tag="bs-direct-tun-unavailable";maxLines=3;includeFontPadding=false
            setPadding(0,0,0,dp(4));accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        return LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;tag="bs-direct-tun-control"
            addView(connectionOptionRow(CsqttDirectTunSettings.TITLE,"bs-direct-tun-row",controls),LinearLayout.LayoutParams(-1,dp(48)))
            addView(reason,LinearLayout.LayoutParams(-1,-2))
            refresh={
                val current=state()
                visibility=if(current.visible)View.VISIBLE else View.GONE
                choice.setMode(current.selected,false);choice.setAvailable(current.available)
                reason.text=current.reason?.let {
                    if(current.selected)"Сохранено «Вкл» · недоступно: $it"+(if(current.canDisable)" Можно выключить."else"")else it
                }.orEmpty()
                reason.visibility=if(current.reason==null)View.GONE else View.VISIBLE
                choice.contentDescription=CsqttDirectTunSettings.TITLE+if(current.reason!=null)". Недоступно: ${current.reason}"else""
            }
            directTunControlsRefresh=refresh;refresh()
        }
    }
    private fun autoBsChoice():LinearLayout {
        lateinit var choice:ModeSwitch
        choice=ModeSwitch(this,prefs.getBoolean(BsDetectionMonitor.KEY,false),java.util.function.Consumer {enabled->
            setBsDetection(enabled)
            choice.setMode(prefs.getBoolean(BsDetectionMonitor.KEY,false),true)
        },listOf("Вкл","Выкл"),listOf("",""),true)
        choice.tag="auto-bs-switch";choice.contentDescription="Автоопределение белых списков"
        choice.setAvailable(!working())
        autoControlsRefresh={choice.setMode(prefs.getBoolean(BsDetectionMonitor.KEY,false),false);choice.setAvailable(!working())}
        val detectionInterval=AutoControlsUi.interval(this,AutoCheckIntervals.Kind.DETECTION).apply {
            setOnClickListener {BsMethodsUi.popup(this@MainActivity,it)}
        }
        val selectionInterval=AutoControlsUi.interval(this,AutoCheckIntervals.Kind.SELECTION)
        val policy=AutoControlsUi.policy(this)
        selectionPolicyRefresh={
            AutoControlsUi.refreshInterval(this,detectionInterval,AutoCheckIntervals.Kind.DETECTION)
            AutoControlsUi.refreshInterval(this,selectionInterval,AutoCheckIntervals.Kind.SELECTION)
            AutoControlsUi.refreshPolicy(this,policy,true)
        }
        val control=LinearLayout(this).apply {
            gravity=Gravity.CENTER;isBaselineAligned=false;tag="auto-selection-control"
            addView(button("i",false).apply {
                tag="auto-bs-selection-help";DropdownStyle.apply(this@MainActivity,this);contentDescription="Справка об автовыборе"
                setOnClickListener {alert("Автовыбор",BsAutoSelectionPolicy.HELP)}
            },LinearLayout.LayoutParams(dp(48),dp(48)))
            addView(text("Автовыбор",13,Loft.INK).apply {tag="auto-selection-title";gravity=Gravity.CENTER;includeFontPadding=false;setSingleLine(true);setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);minimumWidth=0},LinearLayout.LayoutParams(0,dp(48),1f))
            addView(selectionInterval,LinearLayout.LayoutParams(dp(48),dp(48)))
            addView(policy,LinearLayout.LayoutParams(dp(48),dp(48)))
            addView(AutoToleranceUi.button(this@MainActivity),LinearLayout.LayoutParams(dp(72),dp(48)))
        }
        return LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;tag="unified-auto-selection"
            val detector=LinearLayout(this@MainActivity).apply {
                gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false;setPadding(0,0,0,0);minimumWidth=dp(148)
                addView(choice,LinearLayout.LayoutParams(0,dp(48),1f))
                addView(detectionInterval,LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginStart=dp(4)})
            }
            if(!tvUi||TvUi.showAutoBs(this@MainActivity))addView(connectionOptionRow("Автоопределение БС","auto-bs-control",detector).apply {
                if(contentWidthDp()-220 < 110*resources.configuration.fontScale) {
                    (getChildAt(0) as TextView).apply {text="Автоопределение\nБС";maxLines=2}
                }
                (getChildAt(0) as TextView).gravity=Gravity.CENTER
                contentDescription="Автоопределение ограничений сети и переход VPN ↔ БС"
            },LinearLayout.LayoutParams(-1,dp(48)))
            if(contentWidthDp()-64 < 216+76*resources.configuration.fontScale) {
                val details=LinearLayout(this@MainActivity).apply {gravity=Gravity.CENTER;isBaselineAligned=false}
                while(control.childCount>2) {
                    val child=control.getChildAt(2);control.removeViewAt(2)
                    details.addView(child,LinearLayout.LayoutParams(0,dp(48),1f))
                }
                addView(control,LinearLayout.LayoutParams(-1,dp(48)))
                addView(details,LinearLayout.LayoutParams(-1,dp(48)))
            }else addView(control,LinearLayout.LayoutParams(-1,dp(48)))
        }
    }
    private fun whiteLists()=home(whitelists=true)
    internal fun toggleConnection()=toggleConnection(null)
    private fun toggleConnection(requestedWhitelists:Boolean?) {
        if(dashboardLayout())expressiveSwipe.cancelWarmUp()
        // A preparing or retained blackhole TUN is still ours: power means STOP, never START.
        if(directStopAvailable()){stopConnection();updateHomeControl();return}
        if(working())return
        if(active())stopConnection() else prepareConnection(false,requestedWhitelists=requestedWhitelists)
        updateHomeControl()
    }
    internal fun toggleOrbitServer(id:String){
        if(working()){toast("Дождитесь окончания текущей операции");return}
        if(active()&&McrfVpnService.selectedId==id){toggleConnection();return}
        select(id)
        if(!active()&&selected==id&&!automatic){
            val entry=findSelected()?:return
            prepareConnection(false,requestedWhitelists=entry.whitelists,preferredServerId=entry.id)
            updateHomeControl()
        }
    }
    private fun toggleEdgeConnection(whitelists:Boolean,wanted:Boolean) {
        if(mergedConnections()){
            if(!wanted&&directStopAvailable())stopConnection()
            else if(!working()&&!McrfVpnService.cleanupPending()){
                if(!wanted&&active())stopConnection()
                if(wanted&&!active()){
                    val entries=catalogue.entries()
                    val last=listOf(BsAutoSelectionPolicy.last(prefs,connectionSectionWhitelists()),
                        BsAutoSelectionPolicy.last(prefs,!connectionSectionWhitelists()))
                    val target=findSelected()?:last.firstNotNullOfOrNull {id->entries.firstOrNull {it.id==id}}
                    if(target==null)toast("Сначала выберите сервер")
                    else prepareConnection(false,requestedWhitelists=target.whitelists,preferredServerId=target.id)
                }
            }
            updateHomeControl()
            return
        }
        if(whitelists&&!wanted&&directStopAvailable()){stopConnection();updateHomeControl();return}
        val runningWhitelists=catalogue.entries().firstOrNull {it.id==McrfVpnService.selectedId}?.whitelists==true
        val available=!working()&&!McrfVpnService.cleanupPending()&&
            (!whitelists||UsageFeatures.whitelists(UsageFeaturesUi.selected(this))||active()&&runningWhitelists)
        when(EdgeConnectionState.action(whitelists,wanted,active(),runningWhitelists,available)) {
            EdgeConnectionState.Action.START->{
                navigate(if(whitelists)ClientSettingsNavigation.WHITELISTS else "Главная")
                // The normal section-scoped validation/selection/consent path owns the start.
                // A sidebar toggle must not reuse a hidden server from the other pool.
                if(whitelists&&ConnectionSections.entries(catalogue.entries(),true).isEmpty())toast("Добавь подключение в «Белых списках»")
                else prepareConnection(false,requestedWhitelists=whitelists)
            }
            EdgeConnectionState.Action.STOP->stopConnection()
            EdgeConnectionState.Action.SWITCH->{
                // An explicit opposite-section ON chooses the fastest target-pool server,
                // not the saved (possibly unrelated) selection or marked automatic pool.
                // Resolve it BEFORE touching the live connection: an empty pool is a no-op.
                val target=SectionConnectSelection.choose(catalogue.entries(),"",whitelists,catalogue.probes())
                if(target==null)toast("В разделе «${if(whitelists)ClientSettingsNavigation.WHITELISTS else "VPN"}» пока нет серверов")
                else select(target.id) // Same exact STOP acknowledgement/retirement/consent path as a row tap.
            }
            EdgeConnectionState.Action.NONE->Unit
        }
        updateHomeControl()
    }
    fun setBsDetection(enabled:Boolean):Boolean {
        if(enabled&&catalogue.entries().none {AutoSelection.eligible(it,AutoSelection.BS_ENGINES)}){
            alert("Автоопределение БС","Сначала добавьте поддерживаемый сервер БС.");return false
        }
        if(enabled&&ClientPrimarySelection.selected(this)=="steer"){
            alert("Автоопределение БС","Для этих транспортов БС выберите sing-box в «Обновлениях и движках». Текущее подключение не изменено.");return false
        }
        prefs.edit().putBoolean(BsDetectionMonitor.KEY,enabled).apply()
        McrfQuickTile.refresh(this)
        miniature?.updateAutoDetection();autoControlsRefresh?.invoke()
        return true
    }
    private var pendingRulesTile=0
    private var rulesTileDeadline=0L
    private fun drainRulesTile() {
        if(pendingRulesTile==0)return
        if(SystemClock.elapsedRealtime()>rulesTileDeadline){pendingRulesTile=0;return}
        if(working()||onboardingVisible||McrfVpnService.cleanupPending()||ConnectionPresentation.pending(McrfVpnService.status))return
        pendingRulesTile--
        selectRoutingGroup(RoutingGroups.next(routing.snapshot()))
    }
    private fun handleQuickTile():Boolean {
        if(loading)return false
        val command=QuickTileCommand.consume(this,intent)?:return false
        if(tvUi)return false
        if(command=="anubis"){navigate(ClientSettingsNavigation.ANUBIS);return true}
        if(command=="rules") {
            pendingRulesTile=(pendingRulesTile+1).coerceAtMost(16)
            rulesTileDeadline=SystemClock.elapsedRealtime()+60_000
            drainRulesTile();return true
        }
        if(working()){toast("Дождитесь завершения текущего действия");return true}
        when(command) {
            "launcher-vpn"->{
                if(active())stopConnection() else prepareConnection(false,requestedWhitelists=false)
            }
            "launcher-auto-selection"->{
                val enabled=AutoControlsUi.mode(this)!=BsAutoSelectionPolicy.OFF
                AutoControlsUi.toggle(this,!enabled)
                refreshAutoSelectionUi()
                toast(if(enabled)"Автовыбор серверов выключен" else "Автовыбор серверов включён")
            }
            "vpn","bs"->{val bs=command=="bs"
                val target=SectionConnectSelection.choose(catalogue.entries(),BsAutoSelectionPolicy.last(prefs,bs),bs,catalogue.probes())
                if(target==null)toast(if(bs)"В разделе БС пока нет серверов"else "В разделе VPN пока нет серверов")
                else prepareConnection(false,requestedWhitelists=bs,preferredServerId=target.id)}
            "auto-bs"->{setBsDetection(!prefs.getBoolean(BsDetectionMonitor.KEY,false));updateHomeControl()}
        }
        McrfQuickTile.refresh(this)
        return true
    }
    private fun resumeWantedOnLaunch(){
        if(resumeAttempted)return
        resumeAttempted=true
        val behavior=try{ClientBehaviorStore.load(this)}catch(_:Exception){return}
        if (!SafeModeStore(this).enabled() && behavior.shouldReconnect(
                prefs.getBoolean("wantedRunning", false), savedConfig.isNotBlank(), active(),
                prefs.getBoolean("tun", true), prefs.getBoolean(McrfVpnService.RECOVERY_USER_STOPPED, false)
            ) { VpnService.prepare(this) == null } && !EngineUpdates.installationPending(this)) {
            launchConnection(resume = true)
        }
    }
    internal fun attachOrbitFooter(footer:View){
        viewport.addView(footer,FrameLayout.LayoutParams(-1,dp(48),Gravity.BOTTOM).apply {
            leftMargin=dp(14);rightMargin=dp(14);bottomMargin=dp(4)
            if(isEdgePanelPinned()) {
                if(EdgePanelAppearance.left(prefs))leftMargin+=dp(pinnedEdgeWidthDp())
                else rightMargin+=dp(pinnedEdgeWidthDp())
            }
        })
        miniature?.bringToFront()
    }
    private fun updateMiniature(animate:Boolean) {
        miniature?.apply {visibility=if(hasVisibleItems())View.VISIBLE else View.GONE;alpha=1f}
        updateCompactConnection()
    }
    private fun updateCompactConnection(){
        val bar=compactConnection?:return
        val header=compactConnectionHeader?:return
        val scroll=activeScroll?:return
        compactConnectionShown=HomeScrollState.minimized(header.bottom,scroll.scrollY,compactConnectionShown,dp(8))
        bar.visibility=if(compactConnectionShown)View.VISIBLE else View.GONE
        // The compact row has its own space: server labels and actions never draw beneath it.
        val scrollParams=scroll.layoutParams as FrameLayout.LayoutParams
        val inset=if(compactConnectionShown)dp(60)else 0
        if(scrollParams.topMargin!=inset){scrollParams.topMargin=inset;scroll.layoutParams=scrollParams}
    }
    fun setConnectionControlsHidden(hidden:Boolean) {
        val edit=prefs.edit().putBoolean(ConnectionControlsDock.HIDDEN,hidden)
        if(hidden)edit.putBoolean(EdgePanelAppearance.HIDDEN,false)
        edit.apply();refreshEdgeMenu()
        connectionDock?.content?.findViewWithTag<View>("connection-controls-hide")?.apply {
            rotation=if(hidden)180f else 0f
            contentDescription=if(hidden)"Вернуть управление на экран"else"Свернуть управление в боковое меню"
        }
        connectionDock?.changed(hidden,miniature)
    }
    fun openConnectionControls(anchor:View) {
        if(ConnectionAppearance.isConnection(current))connectionDock?.open(anchor)
        else {navigate(lastConnectionPage);page.post {miniature?.let {connectionDock?.open(it)}}}
    }
    fun refreshEdgeMenu(){miniature?.applyAppearance();updateMiniature(false)}
    private fun connectionTargetView(alignStart:Boolean=false)=LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL;visibility=View.GONE
        connectionTarget=text("",12,Loft.INK).apply {
            gravity=if(alignStart)Gravity.START else Gravity.CENTER;tag="home-connection-target";maxLines=2;ellipsize=TextUtils.TruncateAt.END
            if(HomeUiTheme.concept!=null){maxLines=Int.MAX_VALUE;ellipsize=null}
            setPadding(dp(8),dp(2),dp(8),dp(2));accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also {addView(it,LinearLayout.LayoutParams(-1,-2))}
        connectionAddress=text("",12,Loft.MUTED).apply {
            gravity=if(alignStart)Gravity.START else Gravity.CENTER;tag="home-connection-ip";setSingleLine(true);ellipsize=TextUtils.TruncateAt.MIDDLE
            if(HomeUiTheme.concept!=null){setSingleLine(false);maxLines=Int.MAX_VALUE;ellipsize=null}
            setPadding(dp(8),dp(2),dp(8),dp(2))
        }.also {addView(it,LinearLayout.LayoutParams(-1,-2))}
    }
    private fun connectionStatusRow(caption:TextView,alignStart:Boolean=false)=LinearLayout(this).apply {
        tag="connection-status-row"
        // This is a visual status row, not aligned text columns. Baseline
        // measurement must not feed a center-gravity caption's previous bounds
        // back into the next wrap-content height when its siblings appear/hide.
        isBaselineAligned=false
        if(navigationPosition()==BottomNavigationStyle.BOTTOM)
            setPadding(0,dp(4),0,0)
        gravity=Gravity.CENTER_VERTICAL or if(alignStart)Gravity.START else Gravity.CENTER_HORIZONTAL
        fun LinearLayout.addCaption() {
            val style=ConnectionIndicator.selected(this@MainActivity)
            if(style!=ConnectionIndicator.NONE){
                connectionIndicator=ConnectionIndicatorView(this@MainActivity,style).apply {
                    tag="connection-status-indicator";visibility=View.GONE
                }.also {addView(it,LinearLayout.LayoutParams(dp(21),dp(21)).apply {marginEnd=dp(5)})}
            }
            addView(caption,LinearLayout.LayoutParams(-2,-2))
        }
        if(orbitEnabled()){
            orientation=LinearLayout.VERTICAL
            addView(LinearLayout(this@MainActivity).apply {gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false;addCaption()},LinearLayout.LayoutParams(-1,-2))
        }else addCaption()
        val tint=if(Loft.dark)0xffe3a0b3.toInt()else 0xff801c3b.toInt()
        connectionStreams=text("",12,tint).apply {
            tag="home-turn-streams";visibility=View.GONE;maxLines=1
            compoundDrawablePadding=dp(3)
            setCompoundDrawablesRelative(null,null,icon("bolt",tint).apply {setBounds(0,0,dp(13),dp(13))},null)
        }.also {addView(it,LinearLayout.LayoutParams(-2,-2).apply {
            if(orbitEnabled())topMargin=dp(3) else marginStart=dp(5)
        })}
    }
    private fun updateHomeControl() {
        isolationUpgradeNotice?.visibility=if(McrfVpnService.vpnOwnerIsolationUpgradePending())View.VISIBLE else View.GONE
        val connected=ConnectionPresentation.connected(McrfVpnService.status)
        page.findViewWithTag<TerminalGlobe>("terminal-globe")?.takeIf {
            it.shouldRefresh(SystemClock.uptimeMillis(),
                if(connected)McrfVpnService.selectedId else findSelected()?.id,
                probing(),connectionSectionWhitelists(),connected)
        }?.let {globe->
            val features=UsageFeaturesUi.selected(this)
            val entries=catalogue.entries().filter {entry->
                val sectionVisible=if(entry.whitelists)UsageFeatures.whitelists(features) else UsageFeatures.visible("Главная",features)
                sectionVisible&&(mergedConnections()||ConnectionSections.belongs(entry,connectionSectionWhitelists()))&&UsageFeatures.connection(entry,features)
            }
            val subscriptionHidden=try {catalogue.materialServerGroups()
                .filter {it.subscription?.optBoolean("hidden")==true}.flatMap {it.entries}.mapTo(hashSetOf()) {it.id}
            }catch(_:Exception){SubscriptionGrouping.hiddenEntryIds(entries,catalogue.subscriptions())}
            val hidden=ServerVisibility.hidden(this)+subscriptionHidden
            globe.refresh(ServerVisibility.visible(entries,hidden),connected)
        }
        autoControlsRefresh?.invoke()
        directTunControlsRefresh?.invoke()
        page.findViewWithTag<ConceptServerArt>("concept-server-art")?.update(
            if(connected)McrfVpnService.selectedId else findSelected()?.id,connected)
        expressiveWallpaperDrawable?.updateSaturation(
            ExpressiveWallpaper.saturation(prefs.getBoolean(ExpressiveWallpaper.GRAYSCALE_OFFLINE,false),connected),
            DashboardUi.motionEnabled(this)
        )
        val wifiPaused=McrfVpnService.wifiPaused()
        val stopping=McrfVpnService.cleanupPending()
        val directPending=McrfVpnService.directTunWorking()
        val pending = stopping||busy||serverSwitch.target!=null||directPending||ConnectionPresentation.pending(McrfVpnService.status)
        val directPaused=McrfVpnService.directTunActive()&&!pending&&!connected
        val retainedFailure=LastConnectionFailure.detail()
        val failed=!pending&&!connected&&(directPaused||connectionPreparationError!=null||retainedFailure!=null||ConnectionPresentation.failed(McrfVpnService.status))
        val challenge=CarrierChallenge.pendingManual()
        val shownVpn=if(active()||pending)prefs.getBoolean("tun",true)else UsageFeatures.preferredVpn(UsageFeaturesUi.selected(this),prefs.getBoolean("tun",true))
        val powerEnabled=!stopping&&(!working()||directStopAvailable())
        (connect as? ToggleConnectionButton)?.state(connected,pending,powerEnabled,active(),failed)
        (connect as? RoundConnectionButton)?.state(connected,pending,powerEnabled,active(),failed)
        (connect as? ForgeConnectionButton)?.state(connected,pending,powerEnabled,active(),failed,stopping,TrafficState.current)
        (connect as? Button)?.takeIf {it.tag=="concept-connection-action"}?.apply {
            val label=when {
                stopping->"Отключение…"
                pending->"Подключение…"
                connected||active()->"Отключиться"
                else->"Подключиться"
            }
            if(text.toString()!=label)text=label
            isEnabled=powerEnabled
        }
        if(directStopAvailable())connect?.contentDescription=if(directPending)"Отключить · подготовка прямого TUN"else"Отключить · прямой TUN"
        modeSwitch?.setAvailable(!working()&&!stopping)
        val runningWhitelists=catalogue.entries().firstOrNull {it.id==McrfVpnService.selectedId}?.whitelists==true
        val pendingSection=if(directPending)true else serverSwitch.target?.whitelists
            ?:if(ConnectionPresentation.pending(McrfVpnService.status))McrfVpnService.pendingWhitelists else if(busy)pendingConnectionWhitelists else null
        miniature?.updateConnection(active(),pending,powerEnabled,shownVpn,runningWhitelists||directPaused,pendingSection)
        if(!pending||connected&&!busy)pendingConnectionWhitelists=null
        miniature?.updateTelegram()
        miniature?.updateAutoDetection()
        val failure=ConnectionPresentation.cleanFailure(ClientEvents.redact(connectionPreparationError?:retainedFailure?:ConnectionPresentation.failureDetail(McrfVpnService.status)))
        val orbitFlood=orbitEnabled()&&(failure.contains("VK Flood",ignoreCase=true)||failure.contains(VkCredentialLimit.NETWORK_MESSAGE))
        val orbitPinging=orbitEnabled()&&!stopping&&(probing()||pending&&McrfVpnService.connectionStep=="server_ping")
        val runningEntry=catalogue.entries().firstOrNull {it.id==McrfVpnService.selectedId}
        page.findViewWithTag<ConceptConnectionSummary>("concept-connection-summary")?.update(
            if(connected)runningEntry else findSelected(),connected,TrafficState.current)
        val cycleOrbit=orbitEnabled()&&connected&&!pending&&!orbitPinging&&!wifiPaused&&challenge==null&&runningEntry!=null
        val caption=when {
            stopping->"Остановка движка…"
            orbitPinging->"Проверяем пинг серверов…"
            pending->ConnectionPresentation.progressLabel(McrfVpnService.status,McrfVpnService.connectionStep)
            orbitFlood->"VK Flood"
            directPaused->"VPN приостановлен"
            connected->if(prefs.getBoolean("tun",true))"VPN подключён"else"Прокси подключён"
            failed->"Ошибка подключения"
            else->"Отключено"
        }
        if(!cycleOrbit)(status as? ConnectionCaptionView)?.label(caption)
        if(dashboardLayout()) {
            val connecting=directPending||serverSwitch.target!=null||busy&&pendingConnectionWhitelists!=null||
                ConnectionPresentation.pending(McrfVpnService.status)
            val phase=ExpressivePowerButton.Phase.from(connected,connecting,stopping,active())
            expressiveHomeState=ExpressiveHomeState(caption,phase,powerEnabled,shownVpn).also {state->
                dashboardConnection?.let(state::show)
            }
        }
        connectionHint?.text = if(stopping)"Ждём завершения очистки"else ""
        if(failed)connectionHint?.text=failure+"\nОткрыть логи"
        if(!failed)csqttGenerationPrompt=null
        if(failed&&failure.contains("Не удалось определить поколение CSQTT")){
            val entry=catalogue.entries().firstOrNull {it.id==McrfVpnService.selectedId}
                ?:findSelected()?.takeUnless {automatic}
            val profile=entry?.carrier
            if(entry!=null&&profile!=null&&CsqttGenerations.automatic(profile)&&
                csqttGenerationPrompt!=entry.id&&!isFinishing&&!isDestroyed){
                val choices=CsqttGenerations.generationChoices.filterKeys {it!=CsqttGenerations.AUTO}.entries.toList()
                if(choices.isNotEmpty()){
                    csqttGenerationPrompt=entry.id
                    ThemedDialogBuilder(this).setTitle("Не удалось определить поколение CSQTT")
                        .setItems(choices.map {it.value}.toTypedArray()){_,index->
                            runAfterSuccess({
                                val current=requireNotNull(catalogue.entries().firstOrNull {it.id==entry.id}) {"Сервер уже удалён."}
                                val edits=ConnectionEdits.snapshot(current)
                                catalogue.edit(entry.id,edits.put("csqttVersion",choices[index].key))
                                "Поколение CSQTT сохранено"
                            },false,Runnable {render()})
                        }.setNegativeButton("Отмена",null).show()
                }
            }
        }
        if(directPaused)connectionHint?.text="Трафик заблокирован · выключите тест или отключите VPN"
        connectionHint?.apply {maxLines=if(failed)Int.MAX_VALUE else 3;ellipsize=if(failed)null else TextUtils.TruncateAt.END;accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE}
        if(wifiPaused&&!pending&&!orbitPinging){status?.text="БС на паузе · Wi-Fi";connectionHint?.text="Wi-Fi напрямую · нажмите, чтобы отменить автовозврат БС"}
        if(!orbitPinging&&challenge!=null&&(current==ClientSettingsNavigation.WHITELISTS||orbitEnabled()&&connectionSectionWhitelists())){
            status?.text="Нужна проверка VK";connectionHint?.text="Открыть капчу · осталось ${challenge.remainingMillis()/1000} с"
        }
        val phase=ConnectionProgressState.resolve(McrfVpnService.status,McrfVpnService.connectionStep,pending,connected,failed,stopping,wifiPaused&&!pending,challenge!=null&&current==ClientSettingsNavigation.WHITELISTS)
        connectionProgress?.state(phase)
        (status as? ConnectionCaptionView)?.setLoadingShimmer(AppearanceMotion.pixelLoading(this)&&phase.moving)
        connectionIndicator?.let {it.visibility=if(it.showForConnectionPhase(phase,pending,stopping))View.VISIBLE else View.GONE}
        connectionHint?.setTextColor(if(failed)Loft.ERROR else Loft.MUTED)
        if(challenge!=null)connectionHint?.setTextColor(Loft.ACCENT)
        connectionHint?.visibility=if(connectionHint?.text.isNullOrBlank())View.GONE else View.VISIBLE
        status?.setTextColor(if(!orbitPinging&&(failed||orbitFlood&&!pending))Loft.ERROR else if(connected){if(Loft.dark)0xff56d5a2.toInt()else 0xff075d46.toInt()} else Loft.INK)
        val snapshot = TrafficState.current
        compactConnection?.state(connected,pending,powerEnabled,active(),failed,McrfVpnService.status,
            snapshot.streams.takeIf {connected&&!pending&&snapshot.turn&&it>=0&&snapshot.server==runningEntry?.name})
        val runningName=runningEntry?.let(ServerDisplay::name)
        connectionTarget?.apply {
            maxLines=if(HomeUiTheme.concept!=null)Int.MAX_VALUE else 1
            text=ConnectionPresentation.target(connected,false,runningName,runningEntry?.host,runningEntry?.whitelists)
            if(connected){
                val label=if(prefs.getBoolean("tun",true))"VPN подключён"else"Прокси подключён"
                if(connect is ToggleConnectionButton){
                    connectionProgress?.connected(label,runningName,runningEntry?.host)
                    text=""
                }else if(HomeUiTheme.concept==null&&!prefs.getBoolean(ConnectionAppearance.COMPACT,true)){
                    (status as? ConnectionCaptionView)?.connected(label,runningName,runningEntry?.host)
                    text=""
                }else text=runningName.orEmpty()
                connectionHint?.visibility=View.GONE
            }else connectionHint?.visibility=if(connectionHint?.text.isNullOrBlank())View.GONE else View.VISIBLE
            visibility=if(text.isEmpty())View.GONE else View.VISIBLE
            (parent as? View)?.visibility=visibility
            if(!orbitEnabled())connectionAddress?.apply {text=if(connected&&connect !is ToggleConnectionButton&&(HomeUiTheme.concept!=null||prefs.getBoolean(ConnectionAppearance.COMPACT,true)))runningEntry?.host?.filterNot(Char::isISOControl).orEmpty()else "";visibility=if(text.isEmpty())View.GONE else View.VISIBLE}
        }
        val visibleBs=current==ClientSettingsNavigation.WHITELISTS
        selectedServer?.text=if(connected&&runningEntry!=null&&ConnectionSections.belongs(runningEntry,visibleBs))runningEntry.name else findSelected()?.takeIf {ConnectionSections.belongs(it,visibleBs)}?.name?:"Сервер не выбран"
        connectionStreams?.apply {
            val show=connected&&!pending&&snapshot.turn&&snapshot.streams>=0&&snapshot.server==runningEntry?.name
            text=if(show)snapshot.streams.toString()else ""
            contentDescription=if(show)TrafficState.streamLabel(snapshot)else null
            visibility=if(show)View.VISIBLE else View.GONE
        }
        if(cycleOrbit&&runningEntry!=null){
            val route=orbitRoutingLabel?.invoke(runningEntry.id).orEmpty()
            (status as? ConnectionCaptionView)?.orbitCaption(runningEntry.id,caption,
                ServerDisplay.name(runningEntry),route,connectionStreams)
        }
        modeHint?.text = if (shownVpn) "Системный VPN" else if(active()&&McrfVpnService.localProxyPort>0) "Только прокси · 127.0.0.1:${McrfVpnService.localProxyPort}" else "Только локальный прокси"
    }
    internal fun changeMode(vpn:Boolean)=changeMode(vpn,null)
    private fun changeMode(vpn:Boolean,requestedWhitelists:Boolean?) {
        if (working() || prefs.getBoolean("tun", true) == vpn) return
        if(McrfVpnService.directTunActive()){toast("Сначала выключите тест прямого TUN или отключите VPN");return}
        if(!mergedConnections()&&active()&&catalogue.entries().firstOrNull {it.id==McrfVpnService.selectedId}?.let {
            !ConnectionSections.belongs(it,requestedWhitelists?:connectionSectionWhitelists())
        }==true){toast("Сначала отключи соединение в другом разделе");return}
        if(McrfVpnService.cleanupPending()){toast("Дождись остановки движка");return}
        fun change() {
            if (active() && vpn) { VpnService.prepare(this)?.let { startActivityForResult(it, 5); return } }
            prefs.edit().putBoolean("tun", vpn).apply(); tun?.isChecked = vpn; modeSwitch?.setMode(vpn, true); updateHomeControl(); if (active()) prepareConnection(false,requestedWhitelists=requestedWhitelists)
        }
        if (active()) ThemedDialogBuilder(this).setTitle("Сменить режим?").setMessage("Соединение будет переподключено в режиме «${if (vpn) "VPN" else "Только прокси"}».")
            .setNegativeButton("Отмена", null).setPositiveButton("Переключить") { _, _ -> change() }.show() else change()
    }
    private fun inviteSettingsButton()=iconButton("mail","Инвайт").apply {
        tag="settings-invite"
        tooltipText="Инвайт"
        setOnClickListener {navigate(ClientSettingsNavigation.INVITE)}
    }
    private fun engineRecoveryButton()=iconButton("bug","Лаги").apply {
        tag="settings-engine-recovery";tooltipText="Устранить зависание"
        setOnClickListener {
            ThemedDialogBuilder(this@MainActivity).setTitle("Что-то зависло?")
                .setMessage("Если движок занят, зависло подключение, обновление или удаление, остановите процессы MCRF и повторите действие. VPN, прокси и замеры отключатся.")
                .setNegativeButton("Закрыть",null)
                .setPositiveButton("Остановить процессы"){_,_->stopProcessesForEngineRemoval()}.show()
        }
    }

    private fun settings(page:LinearLayout=this.page) {
        val features=UsageFeaturesUi.selected(this)
        val (mode,_)=settingsExperience()
        if(helpExpertTarget==current&&ExperienceModeStore(this).load()==ExperienceMode.SIMPLE)
            page.addView(button("Вернуться в простой режим",false).apply {tag="help-return-simple";setOnClickListener {helpExpertTarget=null;render()}},space(0,12))
        val search=editor("Поиск по настройкам").apply {setSingleLine(true);tag="settings-search"}
        val searchField=if(dashboardLayout())AppearanceSettingsUi.expressiveSearchField(this,search)else SmartHelpUi.searchField(this,search)
        val toolbar=if(dashboardLayout())LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(searchField,LinearLayout.LayoutParams(0,-2,1f))
            addView(engineRecoveryButton(),LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginStart=dp(8)})
            addView(inviteSettingsButton(),LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginStart=dp(8)})
        }else searchField
        page.addView(toolbar,space(0,12))
        page.addView(SmartHelpUi.results(this,search,includeSettings=true,close={
            if(search.hasFocus())getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(search.windowToken,0)
        }),space(0,12))
        val options=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        page.addView(options)
        fun link(target:String,detail:String,group:ExpressiveSettingsGroup?=null) {
            if(!UsageFeatures.visible(target,features)||!ClientSettingsNavigation.visible(target,mode)||
                tvUi&&!TvUi.settingsVisible(this,target))return
            val row=SettingsUiNodes(this).actionRow(target,detail,"arrow","Открыть: $target"){
                navigate(target)
            }.apply {tag="settings-page-$target";if(HomeUiTheme.concept!=null)background=null}
            if(group==null){
                options.addView(row,space(0,if(HomeUiTheme.concept!=null)0 else 12))
                if(HomeUiTheme.concept!=null)options.addView(View(this).apply {setBackgroundColor(Loft.LINE)},LinearLayout.LayoutParams(-1,dp(if(HomeUiTheme.concept==HomeUiTheme.Concept.BRUTALIST)2 else 1)))
            }else group.addRow(row)
        }
        fun leading(group:ExpressiveSettingsGroup?=null) {
            ClientSettingsNavigation.rootLeading.filterNot {
                dashboardLayout()&&it==ClientSettingsNavigation.APPEARANCE ||
                    !tvUi&&mode==ExperienceMode.SIMPLE&&it==ClientSettingsNavigation.DEPLOY
            }.forEach {target->link(target,when(target) {
                ClientSettingsNavigation.APPEARANCE->if(tvUi)"AMOLED с фоном и шрифты"else"Цвета светлой и тёмной темы"
                else->"Установка и управление сервером · SSH и панели"
            },group)}
        }
        val behavior=if(tvUi)"Автозапуск, переподключение и уведомления"else"Переподключение, уведомления и батарея"
        val vpn="IPv6, локальные сети и прокси на телефоне"
        val updates="Версия ${BuildConfig.VERSION_NAME} · ${if(mode==ExperienceMode.EXPERT)"приложение и движки"else"обновление приложения"}"
        val advanced="TUN, TLS, Multiplex, QUIC, дополнительные DNS и прокси"
        if(dashboardLayout()) {
            val connection=ExpressiveSettingsGroup(this,"expressive-connection-settings").apply {
                link(ClientSettingsNavigation.VPN,vpn,this)
                link(ClientSettingsNavigation.BEHAVIOR,behavior,this)
                if(mode==ExperienceMode.SIMPLE)link(ClientSettingsNavigation.DIAGNOSTICS,"Проверить подключение",this)
                link(ClientSettingsNavigation.ADVANCED,advanced,this)
                updateRows()
            }
            val application=ExpressiveSettingsGroup(this,"expressive-application-settings").apply {
                leading(this)
                link(ClientSettingsNavigation.UPDATES,updates,this)
                updateRows()
            }
            options.addView(connection,space(0,16))
            options.addView(application,space(0,16))
        }else {
            fun conceptGroup(title:String) {
                val concept=HomeUiTheme.concept?:return
                options.addView(text(title,if(concept==HomeUiTheme.Concept.BRUTALIST)15 else 13,
                    if(concept==HomeUiTheme.Concept.BRUTALIST)Loft.onAccent() else Loft.INK).apply {
                    isAccessibilityHeading=true;setTypeface(typeface,android.graphics.Typeface.BOLD)
                    if(concept==HomeUiTheme.Concept.BRUTALIST){setBackgroundColor(Loft.ACCENT);setPadding(dp(8),dp(6),dp(8),dp(6))}
                },space(16,6))
            }
            conceptGroup("Оформление")
            leading()
            conceptGroup("Соединение")
            link(ClientSettingsNavigation.BEHAVIOR,behavior)
            link(ClientSettingsNavigation.VPN,vpn)
            if(mode==ExperienceMode.SIMPLE)link(ClientSettingsNavigation.DIAGNOSTICS,"Проверить подключение")
            conceptGroup("Приложение")
            link(ClientSettingsNavigation.UPDATES,updates)
            link(ClientSettingsNavigation.ADVANCED,advanced)
        }
        search.addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {
                val visibility=if(s.isNullOrBlank())View.VISIBLE else View.GONE
                if(options.visibility!=visibility)options.visibility=visibility
            }
            override fun afterTextChanged(s:android.text.Editable?)=Unit
        })
        divider(options,0,16)
        if(!tvUi&&mode==ExperienceMode.SIMPLE)options.addView(text(ExperienceModeStore.SAVED_COPY,12,Loft.MUTED),space(0,12))
        if(mode==ExperienceMode.EXPERT||!tvUi){
            val backup = card().apply {tag="backup-settings"}
            backup.addView(text("Бэкап и восстановление",16,Loft.INK))
            fun backupAction(label:String,description:String,action:()->Unit)=button(label,false).apply {
                contentDescription=description
                tooltipText=description
                StandardButtons.compact(this@MainActivity,this)
                setSingleLine(true)
                setHorizontallyScrolling(false)
                isAllCaps=false
                setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                setPaddingRelative(dp(2),0,dp(2),0)
                setOnClickListener {action()}
            }
            backup.addView(LinearLayout(this).apply {
                tag = "backup-actions"
                isBaselineAligned = false
                val actions=buildList {
                    if(mode==ExperienceMode.EXPERT)add(backupAction("Создать","Создать бэкап"){BackupUi(this@MainActivity).export()}.apply {tag="backup-create"})
                    add(backupAction(if(mode==ExperienceMode.EXPERT)"Открыть"else"Восстановить","Восстановить бэкап"){BackupUi(this@MainActivity).chooseRestore()}.apply {tag="backup-restore"})
                    add(backupAction("Share","Передать или получить конфигурацию"){ConfigShareUi.open(this@MainActivity)}.apply {tag="config-share"})
                    if(mode==ExperienceMode.EXPERT)add(backupAction("Сброс","Восстановить настройки по умолчанию"){BackupUi(this@MainActivity).resetDefaults()}.apply {tag="backup-reset"})
                }
                actions.forEachIndexed { index, action ->
                    addView(action,LinearLayout.LayoutParams(0,dp(48),1f).apply {if(index>0)marginStart=dp(4)})
                }
            },space(10,0))
            options.addView(backup,space(0,16))
        }
        if(tvUi)options.addView(card().apply {
            addView(text("Дополнительные функции",16,Loft.INK),space(0,6))
            fun featureSwitch(label:String,key:String) {
                addView(android.widget.Switch(this@MainActivity).apply {
                    text=label
                    tag=key
                    tune(this)
                    setTextColor(Loft.INK)
                    minHeight=dp(48)
                    isChecked=prefs.getBoolean(key,false)
                    setOnCheckedChangeListener {_,enabled->
                        prefs.edit().putBoolean(key,enabled).apply()
                        if(key==TvUi.SHOW_AUTO_BS&&!enabled)setBsDetection(false)
                    }
                },space(0,4))
            }
            featureSwitch("Показывать автоопределение БС",TvUi.SHOW_AUTO_BS)
            featureSwitch("Показывать VK Turn",TvUi.SHOW_VK_TURN)
        },space(0,12))
        if(!tvUi)options.addView(text("Сообщество MCRF в Telegram ↗",13,Loft.ACCENT).apply {
            tag="mcrf-community-settings";minimumHeight=dp(48)
            gravity=Gravity.CENTER;setPadding(dp(4),dp(8),dp(4),dp(8))
            background=null;isFocusable=true
            setOnClickListener {McrfCommunityLink.open(this@MainActivity)}
        },space(0,if(dashboardLayout())96 else 12))
    }
    private fun settingsPage(name:String) {
        val (mode,_)=settingsExperience()
        if(helpExpertTarget==name&&ExperienceModeStore(this).load()==ExperienceMode.SIMPLE)
            page.addView(button("Вернуться в простой режим",false).apply {
                tag="help-return-simple";setOnClickListener {helpExpertTarget=null;navigate(ClientSettingsNavigation.ROOT)}
            },space(0,12))
        if(!ClientSettingsNavigation.visible(name,mode)) {
            page.addView(text(ExperienceModeStore.SAVED_COPY,14,Loft.INK),space(0,12))
            if(!tvUi)page.addView(button("Перейти в экспертный режим",false).apply {setOnClickListener {navigate(ClientSettingsNavigation.EXPERIENCE)}},space(0,12))
            return
        }
        when(name) {
            ClientSettingsNavigation.INVITE -> page.addView(InviteCodeUi(this){kinds->engineImport.showEngines(kinds)}.view(),space(0,16))
            ClientSettingsNavigation.DEPLOY -> deployment()
            ClientSettingsNavigation.MINIMALISM -> page.addView(UsageFeaturesUi.settings(this),space(0,16))
            ClientSettingsNavigation.APPEARANCE -> page.addView(UserThemeColorsUi.view(this),space(0,16))
            ClientSettingsNavigation.ADVANCED -> {
                page.addView(SettingsSectionUi.build(this,"advanced-settings","Расширенные настройки") {
                val page=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
                val features=UsageFeaturesUi.selected(this)
                fun family(title:String){page.addView(text(title,14,Loft.ACCENT).apply {setAccessibilityHeading(true);setPadding(dp(12),dp(12),dp(12),dp(8));background=Loft.fieldBackground(this@MainActivity)},space(4,8))}
                if(UsageFeatures.visible(ClientSettingsNavigation.XRAY,features)) {
                    family("Основное ядро · безопасность и транспорт")
                    page.addView(SettingsSectionUi.build(this,"advanced-core","Основное ядро") {CoreTuningUi(this).advancedView()},space(0,16))
                    family("Отдельные модули · Xray и TLS")
                    page.addView(SettingsSectionUi.build(this,"advanced-xray","Параметры Xray") {OptionalCoreUi(this).advancedXrayView()},space(0,16))
                }
                if(UsageFeatures.visible(ClientSettingsNavigation.TLS,features))page.addView(SettingsSectionUi.build(this,"advanced-tls","Параметры TLS") {OptionalCoreUi(this).advancedTlsView()},space(0,16))
                family("VPN и прокси · интерфейсы и локальная сеть")
                page.addView(SettingsSectionUi.build(this,"advanced-tun","VPN и прокси") {ClientTunUi(this).advancedView()},space(0,16))
                family("DNS · ответы и разрешение доменов")
                page.addView(SettingsSectionUi.build(this,"advanced-dns","Параметры DNS") {AdvancedDnsEditor(this,routing).advancedView()},space(0,16))
                family("Базы GeoIP и GeoSite")
                page.addView(SettingsSectionUi.build(this,"advanced-geo","Базы GeoIP и GeoSite") {
                    LinearLayout(this).apply {
                        orientation=LinearLayout.VERTICAL
                        addView(GeoDataEditor(this@MainActivity,routing).build(),space(0,12))
                        addView(GeoDataEditor(this@MainActivity,routing).advancedView())
                    }
                },space(0,16))
                page
                },space(0,16))
            }
            ClientSettingsNavigation.DNS -> {settingsDns();page.addView(AdvancedDnsEditor(this,routing).build(),space(0,16))}
            ClientSettingsNavigation.BEHAVIOR -> page.addView(ClientBehaviorUi.build(this),space(0,16))
            ClientSettingsNavigation.VPN -> page.addView(ClientTunUi(this).view(),space(0,16))
            ClientSettingsNavigation.GEO -> page.addView(GeoDataEditor(this,routing).build(),space(0,16))
            ClientSettingsNavigation.VK -> {
                val host=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="vk-turn-settings-host"}
                val owner=page
                val controller=AndroidDeployUi(this,AndroidDeployStore(this),AndroidDeployUi.backend(this)){importDialog(it)}
                deployUi=controller
                host.addView(captchaChoice(findSelected()?.takeIf {ConnectionSections.belongs(it,true)}),space(0,12))
                val extras=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
                host.addView(controller.vkSettings {
                    if(current!=ClientSettingsNavigation.VK||page!==owner||deployUi!==controller||!host.isAttachedToWindow)return@vkSettings
                    // Fill the existing host after its first frame, without render()/fade.
                    if(mode==ExperienceMode.EXPERT) {
                        extras.addView(VkTurnUi.serverSettings(this),space(0,16));extras.addView(BsWifiUi.view(this),space(0,16));extras.addView(WdttMasqueUi.view(this),space(0,16))
                    } else if(!tvUi)extras.addView(text("Автопауза БС в Wi-Fi может отключать системный VPN: трафик пойдёт напрямую. Имя Wi-Fi можно подделать. Удержание CPU увеличивает расход батареи. ${ExperienceModeStore.SAVED_COPY}",12,Loft.MUTED),space(0,12))
                },space(0,16))
                host.addView(extras)
                if(!tvUi&&returnToDeployVk)host.addView(button("Вернуться к настройке SWG",false).apply {tag="androidDeploy.returnFromVk";setOnClickListener {returnToDeployVk=false;navigate("Автодеплой")}},space(0,12))
                page.addView(host)
            }
            ClientSettingsNavigation.UPDATES -> {
                page.addView(EngineUpdateAppUi.view(this),space(0,12))
                page.addView(EngineUpdateInventoryUi.view(this,primaryHost,simple=mode==ExperienceMode.SIMPLE),space(0,12))
                if(mode==ExperienceMode.EXPERT&&UsageFeatures.Feature.OPENFLUX in UsageFeaturesUi.selected(this))page.addView(EngineUpdateUi.view(this),space(0,12))
            }
        }
    }
    internal fun showWarpTools()=settingsExperience().first==ExperienceMode.EXPERT&&UsageFeatures.Feature.WARP in UsageFeaturesUi.selected(this)
    internal fun quickSettingsDestinationVisible(page:String)=
        ClientSettingsNavigation.canonical(page)!=ClientSettingsNavigation.canonical(current)&&
            ClientSettingsNavigation.visible(page,settingsExperience().first)&&
            UsageFeatures.visible(page,UsageFeaturesUi.selected(this))
    private fun settingsExperience():Pair<ExperienceMode,ConditionProfile?> {
        if(tvUi)return ExperienceMode.SIMPLE to null
        if(helpExpertTarget==current)return ExperienceMode.EXPERT to null
        val base=runCatching {ExperienceModeStore(this).load()}.getOrDefault(ExperienceMode.EXPERT)
        return base to null
    }
    private fun schedule() {
        try {
            val profiles=ConditionProfilesUi.view(this){render()}
            val scroll=activeScroll
            val position=scrollPositions[ClientSettingsNavigation.SCHEDULE]?:0
            // The generic first-frame restoration runs while profiles still show
            // their loading label. Restore again when the asynchronous body arrives.
            if(position>0&&scroll!=null&&profiles is ViewGroup)profiles.setOnHierarchyChangeListener(object:ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewRemoved(parent:View?,child:View?)=Unit
                override fun onChildViewAdded(parent:View?,child:View?) {
                    if(child !is ViewGroup)return
                    profiles.setOnHierarchyChangeListener(null)
                    scroll.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener {
                        override fun onPreDraw():Boolean {
                            scroll.viewTreeObserver.removeOnPreDrawListener(this)
                            if(activeScroll===scroll&&current==ClientSettingsNavigation.SCHEDULE)scroll.scrollTo(0,position)
                            return true
                        }
                    })
                }
            })
            page.addView(profiles,space(0,16))
        }
        catch(_:Exception){page.addView(text("Не удалось прочитать профили. Данные не изменены.",14,Loft.ERROR),space(0,12))}
    }
    fun proxyLinks():LinearLayout {
        var proxyAuth=LocalProxySettings.value(this)
        return LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            tag="local-proxy-links"
            addView(LinearLayout(this@MainActivity).apply {
                listOf("socks5" to "SOCKS5","http" to "HTTP").forEachIndexed {index,(scheme,label)->
                    addView(button(label,false).apply {
                        tag="copy-proxy-$scheme";textSize=12f;contentDescription="Скопировать $label прокси"
                        setCompoundDrawablesWithIntrinsicBounds(icon("copy",Loft.MUTED),null,null,null);compoundDrawablePadding=dp(6)
                        setOnClickListener {
                            val setting=ClientTunStore(this@MainActivity).load()
                            if(!setting.mixedEnabled){alert("Прокси","Включите локальный прокси на этой странице.");return@setOnClickListener}
                            if(setting.randomPort&&!active()){alert("Прокси","При случайном порте сначала включите подключение, затем скопируйте фактический адрес.");return@setOnClickListener}
                            val number=if(active()&&McrfVpnService.localProxyPort>0)McrfVpnService.localProxyPort else setting.mixedPort
                            val clip=AndroidDeployClipboard.sensitive(LocalProxyConfig.link(scheme,number,LocalProxySettings.value(this@MainActivity)),"MCRF · $label")
                            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip);toast("Ссылка $label скопирована")
                        }
                    },LinearLayout.LayoutParams(0,-2,1f).apply {if(index==0)rightMargin=dp(6)else leftMargin=dp(6)})
                }
            },space(0,12))
            val auth=Switch(this@MainActivity).apply {tag="proxy-auth";text="Авторизация локального прокси";tune(this);isChecked=proxyAuth.getBoolean("enabled")}
            var restoring=false
            auth.setOnCheckedChangeListener {_,enabled->if(!restoring){
                if(active()){restoring=true;auth.isChecked=proxyAuth.getBoolean("enabled");restoring=false;alert("Прокси","Сначала отключите соединение.")}
                else try{val next=JSONObject(proxyAuth.toString()).put("enabled",enabled);ClientTunStore(this@MainActivity).saveAuth(next);proxyAuth=next}
                catch(_:Exception){restoring=true;auth.isChecked=proxyAuth.getBoolean("enabled");restoring=false;alert("Прокси","Авторизация несовместима с текущими параметрами системного HTTP-прокси или раздачи.")}
            }}
            addView(auth,space(0,6))
            addView(LinearLayout(this@MainActivity).apply {tag="proxy-auth-actions";gravity=Gravity.CENTER_VERTICAL
                for((index,pair)in listOf("username" to "Логин","password" to "Пароль").withIndex()){val(key,label)=pair;addView(button(label,false).apply {
                    tag="proxy-copy-$key";contentDescription="Скопировать $label";setSingleLine(true);textSize=12f
                    setCompoundDrawablesWithIntrinsicBounds(icon("copy",Loft.ACCENT),null,null,null);compoundDrawablePadding=dp(4)
                    setOnClickListener {try{getSystemService(ClipboardManager::class.java).setPrimaryClip(AndroidDeployClipboard.sensitive(ClientTunStore(this@MainActivity).auth().getString(key),"MCRF · $label"));toast("Скопировано")}catch(_:Exception){alert("Прокси","Не удалось скопировать данные")}}
                },LinearLayout.LayoutParams(0,dp(48),1f).apply {if(index==0)rightMargin=dp(6)})}
                addView(iconButton("refresh","Изменить логин и пароль").apply {tag="proxy-edit-auth";setOnClickListener {LocalProxyAuthUi.edit(this@MainActivity)}},LinearLayout.LayoutParams(dp(48),dp(48)).apply {leftMargin=dp(6)})
            },space(0,8))
            addView(text("Логин и пароль общие для обоих прокси. Скопированные ссылки HTTP/SOCKS5 могут содержать их — не публикуйте ссылки.",12,Loft.MUTED),space(0,8))
        }
    }
    private fun settingsDns() {
        val editing = try { val snapshot=routing.snapshotWithGeneration();DnsEditor(this,snapshot.first.getJSONObject("globalDns"),anchorPrefix="dns-settings") to snapshot.second } catch (_: Exception) { page.addView(text("Не удалось прочитать настройки DNS. Бэкап и остальные настройки доступны ниже.", 14, Loft.ERROR)); null }
        val dns=editing?.first
        if(dns!=null){
        val generation=requireNotNull(editing).second
        val dnsStatus = text("Сохраняется автоматически · применяется при подключении.", 11, Loft.MUTED)
        val card = card().apply {tag="dns-settings";setPadding(dp(14),dp(12),dp(14),dp(12))}
        card.addView(text("DNS трафика VPN", 16, Loft.INK))
        card.addView(dns.view, space(6,6))
        val dnsViaProxy=Switch(this).apply {
            tag="dns-via-proxy"
            text="Отправлять DNS через прокси"
            tune(this)
            minHeight=dp(48)
        }
        val dnsViaProxyHelp=text("",11,Loft.MUTED)
        fun showDnsMode(enabled:Boolean) {
            dnsViaProxyHelp.text=if(enabled)
                "DNS для прокси идёт через выбранный выход. Системный DNS применяется для прямых маршрутов и начального разрешения адресов. Если для прокси выбран системный DNS, используется Cloudflare DoH. Пользовательский DNS-JSON и FakeIP временно отключены. Для некоторых движков потребуется сменить движок."
            else "Для JSON-профиля используется его DNS."
        }
        dnsViaProxy.isEnabled=false
        card.addView(dnsViaProxy,space(4,0))
        card.addView(dnsViaProxyHelp,space(0,6))
        card.addView(dnsStatus)
        page.addView(card,space(0,12))
        worker.execute {
            val saved=runCatching {ClientBehaviorStore.load(this).dnsViaProxy}
            ui {
                saved.onSuccess {enabled->
                    dnsViaProxy.isChecked=enabled
                    showDnsMode(enabled)
                    dnsViaProxy.isEnabled=true
                    dnsViaProxy.setOnCheckedChangeListener listener@{_,checked->
                        if(!dnsViaProxy.isEnabled)return@listener
                        dnsViaProxy.isEnabled=false
                        worker.execute {
                            val result=runCatching {ClientBehaviorStore.setDnsViaProxy(this,checked)}
                            ui {
                                if(result.isSuccess) {
                                    showDnsMode(checked)
                                    dnsStatus.text="Сохранено · применится при следующем подключении"
                                    dnsStatus.setTextColor(Loft.MUTED)
                                } else {
                                    // Reset while disabled so the listener does not retry the write.
                                    dnsViaProxy.isChecked=!checked
                                    dnsStatus.text="Не удалось сохранить режим DNS."
                                    dnsStatus.setTextColor(Loft.ERROR)
                                }
                                dnsViaProxy.isEnabled=true
                            }
                        }
                    }
                }.onFailure {
                    dnsViaProxyHelp.text="Не удалось прочитать режим DNS."
                    dnsViaProxyHelp.setTextColor(Loft.ERROR)
                }
            }
        }
        var revision = 0L
        val dnsDraft = ClientSettingsDnsDraft(dns.value())
        val saveDns = Runnable {
            val setting = try { dns.value() } catch (error: Exception) { dnsStatus.text = error.message ?: "Проверь адрес DNS"; dnsStatus.setTextColor(Loft.ERROR); return@Runnable }
            if (!dnsDraft.changed(setting)) return@Runnable
            val requested = revision
            worker.execute {
                try {
                    DnsConfig.build(setting,"chosen","bootstrap")
                    routing.editInGeneration(generation){it.put("globalDns",JSONObject(setting.toString()))};dnsDraft.saved(setting)
                    ui { if (revision == requested) { dnsStatus.text = "DNS сохранён · применится при следующем подключении"; dnsStatus.setTextColor(Loft.MUTED) } }
                } catch (error: Exception) {
                    val detail=EditorSaveFailure.describe(error,EditorSaveFailure.Phase.SAVE)
                    ClientEvents.record(this,"DNS",detail)
                    ui { if(revision==requested){dnsStatus.text=detail;dnsStatus.setTextColor(Loft.ERROR)} }
                }
            }
        }
        dns.onChange { revision++; handler.removeCallbacks(saveDns); handler.postDelayed(saveDns, 350) }
        pendingSettingsSave = saveDns
        }
    }
    private fun batteryPrompt() {
        if (BuildConfig.DEBUG && intent.getBooleanExtra("test_no_prompts", false)) return
        val power = getSystemService(PowerManager::class.java)
        val needsRuntimeNotificationPermission=Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
        val notifications=getSystemService(android.app.NotificationManager::class.java)
        val needsNotifications=needsRuntimeNotificationPermission||!notifications.areNotificationsEnabled()||notifications.getNotificationChannel("vpn")?.importance==android.app.NotificationManager.IMPORTANCE_NONE
        val installation=packageManager.getPackageInfo(packageName,0).firstInstallTime
        if(needsRuntimeNotificationPermission&&prefs.getLong("notificationPermissionInstallation",-1)!=installation){
            prefs.edit().putLong("notificationPermissionInstallation",installation).apply()
            requestNotificationAccess()
            return
        }
        if (prefs.getLong("backgroundAdviceInstallation",-1)==installation) return
        val needsBattery=!power.isIgnoringBatteryOptimizations(packageName)
        prefs.edit().putBoolean("connectionSetupShown",true).putLong("backgroundAdviceInstallation",installation).apply()
        if(!needsNotifications&&!needsBattery)return
        onboardingVisible=true
        ThemedDialogBuilder(this).setTitle("Соединение в фоне")
            .setMessage("Уведомление показывает состояние и позволяет остановить подключение. Работа без ограничений батареи помогает Android не прерывать VPN. Настройки необязательны и доступны позже: Настройки → Подключение и работа в фоне. Постоянный wakelock не используется.")
            .setNegativeButton("Позже",null)
            .setPositiveButton("Настроить") {_,_->
                if(needsBattery)batterySettings()
                else if(needsNotifications)requestNotificationAccess()
            }.setOnDismissListener {onboardingVisible=false}.show()
    }
    fun requestNotificationAccess() {
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            onboardingVisible=true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),2)
        }
        else try{startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName))}
        catch(_:ActivityNotFoundException){alert("Уведомления","Android → Приложения → MCRF → Уведомления.")}
    }
    fun openBackgroundSettings() = batterySettings()
    override fun onRequestPermissionsResult(request:Int,permissions:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(request,permissions,results)
        if(request==TrafficCapturePage.NOTIFICATIONS){trafficCapturePage?.onRequestPermissionsResult(request,results);return}
        if(request==RuAppTunnelNotice.PERMISSION_REQUEST){if(!isFinishing&&!isDestroyed)render();return}
        if(request==BsWifiUi.PERMISSION_REQUEST){McrfVpnService.refreshBsEnvironment(this);if(!isFinishing&&!isDestroyed)render();return}
        if(request==2)onboardingVisible=false
        if(request==2&&prefs.getBoolean("backgroundAfterNotifications",false)) {
            prefs.edit().remove("backgroundAfterNotifications").apply()
            if(!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))batterySettings()
        }else if(request==2&&!isFinishing&&!isDestroyed)batteryPrompt()
    }
    override fun onPostResume() {
        super.onPostResume()
        if(current==ClientSettingsNavigation.VK)McrfVpnService.refreshBsEnvironment(this)
    }
    private fun batterySettings() {
        when(ClientBatterySettings.open(this)){
            ClientBatterySettings.Destination.APP_DETAILS->toast("На этом Android открой «Батарея» в карточке MCRF → «Без ограничений».")
            ClientBatterySettings.Destination.UNAVAILABLE->alert("Работа в фоне","Настройки Android → Приложения → MCRF → Батарея → Без ограничений.")
            else->Unit
        }
    }
    private fun journal() {
        LogsPage(this).build(page)
    }
    private fun deployment() {
        deployUi=AndroidDeployUi(this,AndroidDeployStore(this),AndroidDeployUi.backend(this)){importDialog(it)}
        page.addView(deployUi!!.buildPage(),space(0,16))
    }
    private fun recoverWarpSelection() {
        val raw=prefs.getString("warpSelectionJournal",null)?:return
        val next=ClientWarpSelectionJournal.recover(raw,selected,ProfileStore(this,"connections.enc").revision().substringBefore(':'),catalogue.entries().mapTo(hashSetOf()){it.id}) {catalogue.warpReceipt(it)}
        if(next!=null){check(prefs.edit().putString("selected",next).remove("warpSelectionJournal").commit());selected=next;return}
        check(prefs.edit().remove("warpSelectionJournal").commit())
    }
    private fun warp(): WarpController = warpController?:WarpController(this,catalogue,WarpTraceProbe(applicationContext),
        commit={verified,previousId->
            val next=WarpProfile.prepare(verified.server.original,verified.account).id
            val replaceSelection=selected.isEmpty()||selected==previousId
            val operationId=java.util.UUID.randomUUID().toString()
            if(replaceSelection)check(prefs.edit().putString("warpSelectionJournal",ClientWarpSelectionJournal.create(selected,previousId,next,ProfileStore(this,"connections.enc").revision().substringBefore(':'),operationId)).commit())
            val committed=try{catalogue.saveWarp(verified.account,verified.server.original,previousId,operationId)}catch(error:Exception){prefs.edit().remove("warpSelectionJournal").commit();throw error}
            check(committed==next)
            if(replaceSelection){check(prefs.edit().putString("selected",committed).remove("warpSelectionJournal").commit());selected=committed}
            committed
        },remove={id->prefs.edit().remove("warpSelectionJournal").commit();catalogue.remove(id);reconcileSelection(false)},onChanged={if(!isFinishing&&!isDestroyed&&!loading&&current in setOf("WARP","Главная","Маршрутизация"))render()}
    ).also {warpController=it}
    fun openDiagnosticPage() { if (busy) return; current = "Диагностика"; render() }
    private fun diagnostics() {
        page.addView(text("Отдельный профиль sing-box. Использует собственные выходы и маршруты.", 13, Loft.MUTED), space(0, 12))
        tun = Switch(this).apply { text = "Системный VPN"; tune(this); isChecked = prefs.getBoolean("tun", true) }; page.addView(tun, space(0, 12))
        port = number(prefs.getInt("port", 10808)); page.addView(field("Порт прокси", port!!))
        source = editor("JSON-конфигурация").apply { minLines = 10; maxLines = 18; typeface = Typeface.MONOSPACE; textSize = 12f; setText(savedConfig) }; page.addView(source, space(12, 12))
        connect = button("Подключить", true).apply { isEnabled = !working(); setOnClickListener { prepareConnection(true) } }; page.addView(connect, space(0, 10))
        page.addView(button("Остановить", false).apply { setOnClickListener { stopConnection() } }); status = text(McrfVpnService.status, 14, Loft.ACCENT); page.addView(status, space(12, 0))
    }
    fun findSelected() = catalogue.entries().firstOrNull { it.id == selected }
    fun connectionSectionWhitelists():Boolean {
        if(mergedConnections()&&ConnectionAppearance.isConnection(current)){
            val running=if(active())catalogue.entries().firstOrNull {it.id==McrfVpnService.selectedId} else null
            return (running?:findSelected())?.whitelists?: (current==ClientSettingsNavigation.WHITELISTS)
        }
        return current==ClientSettingsNavigation.WHITELISTS||ClientSettingsNavigation.isSettings(current)&&settingsOrigin==ClientSettingsNavigation.WHITELISTS
    }
    fun connectionSectionPolicy()=ConnectionSections.policy(connectionSectionWhitelists())
    fun active() = McrfVpnService.directTunActive()||McrfVpnService.wifiPaused()||McrfVpnService.cleanupPending()||McrfVpnService.status.startsWith("VPN подключён") || McrfVpnService.status.startsWith("Прокси ") || McrfVpnService.status == "Подключение…" || McrfVpnService.status=="Восстановление соединения…" || McrfVpnService.status=="Возвращаемся в VPN…" || McrfVpnService.status.startsWith("Переключаем движок")
    private fun directStopAvailable()=McrfVpnService.directTunActive()&&!McrfVpnService.cleanupPending()
    private fun stopConnection() {serverSwitch.cancel();handler.removeCallbacks(serverSwitchPoll);startService(Intent(this, McrfVpnService::class.java).setAction(McrfVpnService.STOP))}
    private fun prepareConnection(diagnostic: Boolean,trafficChoiceChecked:Boolean=false,requestedWhitelists:Boolean?=null,
                                  preferredServerId:String?=null) {
        if (working()) return
        if(McrfVpnService.directTunActive()){toast("Сначала выключите тест прямого TUN или отключите VPN");return}
        connectionPreparationError=null
        val whitelists=requestedWhitelists?:connectionSectionWhitelists()
        val sectionPolicy=ConnectionSections.policy(whitelists)
        val sectionEntries=ConnectionSections.entries(catalogue.entries(),whitelists)
        if(McrfVpnService.cleanupPending()){toast("Дождись остановки движка");return}
        if(!diagnostic&&catalogue.entries().isNotEmpty()) {
            if(sectionEntries.isEmpty()) {
                toast("В разделе «${if(whitelists)ClientSettingsNavigation.WHITELISTS else "VPN"}» пока нет серверов");return
            }
            if(preferredServerId!=null){
                val entry=sectionEntries.firstOrNull {it.id==preferredServerId}?:run {toast("Выбранный сервер больше недоступен");return}
                if(selected!=entry.id||automatic){
                    if(!prefs.edit().remove("warpSelectionJournal").putString("selected",entry.id).putBoolean("automatic",false).commit()){
                        alert("Подключение","Не удалось сохранить выбранный сервер.");return
                    }
                    selected=entry.id;automatic=false;refreshSelectedServer()
                }
            }else run {
                // The detector's policy is the only user-facing auto choice.
                // Do not resurrect the removed marked-pool switch from old prefs.
                val recent=BsAutoSelectionPolicy.selected(prefs)==BsAutoSelectionPolicy.RECENT
                val manual=BsAutoSelectionPolicy.last(prefs,whitelists)
                val chain=try {FallbackChainStore(this).load()}catch(_:Exception){alert("Автовыбор","Не удалось прочитать последовательность серверов.");return}
                val sequenceEnabled=chain.enabled&&chain.ids(whitelists).isNotEmpty()
                if(!sequenceEnabled&&BsAutoSelectionPolicy.selected(prefs)==BsAutoSelectionPolicy.OFF&&sectionEntries.none {it.id==manual}){
                    alert("Автовыбор выключен","Сначала выберите сервер ${if(whitelists)"БС"else"VPN"} вручную.");return
                }
                val allowed=(if(sequenceEnabled||BsAutoSelectionPolicy.selected(prefs)!=BsAutoSelectionPolicy.OFF)catalogue.autoCandidates(sectionEntries)else sectionEntries).filter {ClientPrimarySelection.selected(this)!="steer"||SteerAutomaticPool.compatible(it)}
                val sequential=if(sequenceEnabled)AutoSelection.sequential(allowed,chain.ids(whitelists))else emptyList()
                if(sequenceEnabled&&sequential.isEmpty()){alert("Автовыбор","Выберите серверы для последовательного подключения в этом разделе.");return}
                val preferred=if(sequenceEnabled)sequential.firstOrNull {it.id==selected}?.id?:sequential.first().id else if(prefs.getBoolean(BsDetectionMonitor.KEY,false)&&BsAutoSelectionPolicy.selected(prefs)!=BsAutoSelectionPolicy.OFF)BsAutoSelectionPolicy.startup(
                    allowed,catalogue.probes(),System.currentTimeMillis(),whitelists,recent,manual)?.id?:selected else if(BsAutoSelectionPolicy.selected(prefs)==BsAutoSelectionPolicy.OFF)manual else selected
                val start=SectionConnectSelection.start(catalogue.entries(),preferred,whitelists,false,false,catalogue.probes())!!
                val entry=start.server
                if(entry.id!=selected||start.automatic!=automatic) {
                    if(!prefs.edit().remove("warpSelectionJournal").putString("selected",entry.id).putBoolean("automatic",start.automatic).commit()) {
                        alert("Подключение","Не удалось сохранить выбранный сервер. Повторите подключение.");return
                    }
                    selected=entry.id;automatic=start.automatic
                    refreshSelectedServer()
                }
            }
        }
        val requestedVpn=UsageFeatures.preferredVpn(UsageFeaturesUi.selected(this),prefs.getBoolean("tun",true))
        if (!diagnostic && findSelected()?.protocol?.let(WgAddonPolicy::isWireGuard)==true &&
            RouteServerPlan.hasChain(routing.snapshot())) {
            val routes=routing.snapshot()
            if(RouteServerPlan.defaultExitId(routes)==null||RouteServerPlan.hasChainedRule(routes)) {
                alert("Сервер выхода", RouteServerPlan.WIREGUARD_CHAIN_UNSUPPORTED)
                return
            }
        }
        val wgExitConfigured=RouteServerPlan.defaultExitId(routing.snapshot())!=null
        val standaloneWgHint=!diagnostic&&WgAddonPolicy.standaloneProfile(findSelected(),requestedVpn,automatic)&&
            (if(wgExitConfigured)ClientPrimarySelection.selected(this)!="singbox" else WgAddonPolicy.standaloneHint(this))
        val nativeBsHint=!diagnostic&&!automatic&&findSelected()?.carrier?.let {profile->
            BsNativeContract.connectionHint(this,profile,requestedVpn)
        }==true
        val optionalRouterEntry=findSelected()?.takeIf {
            !diagnostic&&!automatic&&StandaloneRouterSelection.hint(this,it,requestedVpn)
        }
        fun choosePrimaryForConnection(force:Boolean=false){
            pendingPrimaryConnection={
                prepareConnection(diagnostic,trafficChoiceChecked,whitelists,preferredServerId)
            }
            offerPrimaryChoice(force=force)
        }
        if(!nativeBsHint&&!standaloneWgHint&&optionalRouterEntry==null&&ClientPrimarySelection.selected(this)==null){
            choosePrimaryForConnection();return
        }
        val selectedChain = !diagnostic && ClientPrimarySelection.selected(this)!=null && RouteServerPlan.hasChain(routing.snapshot())
        if(!selectedChain&&!nativeBsHint&&!standaloneWgHint&&optionalRouterEntry==null&&!trafficChoiceChecked&&!prefs.getBoolean(ClientPrimarySelection.DUAL_CONFIRMED,false)) {
            busy=true
            worker.execute {
                val ask=ClientPrimarySelection.needsTrafficChoice(this)
                ui {
                    busy=false
                    if(ask)choosePrimaryForConnection(force=true)
                    else prepareConnection(diagnostic,trafficChoiceChecked=true,requestedWhitelists=whitelists,preferredServerId=preferredServerId)
                }
            }
            return
        }
        if(EngineUpdates.installationPending(this)||EngineUpdateScripts.mutationPending()){
            ThemedDialogBuilder(this).setTitle("Обновление движка")
                .setMessage("Проверьте результат установки Android перед подключением.")
                .setNegativeButton("Закрыть",null)
                .setNeutralButton("Пропустить (если движок установлен)"){_,_->
                    worker.execute {
                        val operation=runCatching { EngineUpdateGate.pending(this) }.getOrNull()
                        val skipped=operation?.let {
                            runCatching { EngineUpdateGate.skipEngineImport(this,it.token,0) }.getOrDefault(false)
                        }==true
                        ui {
                            if(skipped){
                                finishActivity(requireNotNull(operation).requestCode)
                                toast("Обновление пропущено. Можно подключаться.")
                            }else toast("Пропуск доступен только при установленном совместимом движке.")
                        }
                    }
                }
                .setPositiveButton("Проверить установку"){_,_->
                    worker.execute {
                        val ready=runCatching { EngineUpdates.confirmPendingReceipt(this) &&
                            !EngineUpdates.installationPending(this) && !EngineUpdateScripts.mutationPending() }.getOrDefault(false)
                        ui { toast(if(ready) "Проверка завершена. Можно подключаться." else "Android ещё не подтвердил завершение операции.") }
                    }
                }.show()
            return
        }
        if (!diagnostic && !automatic) findSelected()?.takeIf { it.carrier != null }?.let { entry ->
            if(!nativeBsHint&&CarrierPrimaryChoice.required(ClientPrimarySelection.selected(this),entry.protocol)) {
                ThemedDialogBuilder(this).setTitle("Нужен совместимый основной движок")
                    .setMessage(CarrierPrimaryChoice.explanation(entry.protocol))
                    .setNegativeButton("Отмена",null).setPositiveButton("Выбрать движок") {_,_->
                        choosePrimaryForConnection(force=true)
                    }.show()
                return
            }
            val missing=EnginePackages.missingForProfile(this,requireNotNull(entry.carrier))
            if (missing.isNotEmpty()) { engineImport.showEngines(missing); return }
        }
        val vpn = if(diagnostic)tun?.isChecked ?: prefs.getBoolean("tun",true)else UsageFeatures.preferredVpn(UsageFeaturesUi.selected(this),prefs.getBoolean("tun",true))
        val diagnosticPort = try { if (diagnostic) port!!.text.toString().toInt() else null } catch (_: Exception) { alert("Порт", "Некорректный порт прокси."); return }
        val raw = if (diagnostic) source!!.text.toString() else savedConfig
        pendingConnectionWhitelists=whitelists
        busy = true; connect?.isEnabled = false
        connectionStartedNs=ConnectTiming.now()
        val queuedAt=connectionStartedNs
        worker.execute {
            ConnectTiming.mark(this,"ui_queue",queuedAt)
            val prepareAt=ConnectTiming.now()
            try {
                if(optionalRouterEntry!=null) {
                    val state=RoutingConnectionBinding.forManualVpn(routing.snapshot())
                    val generated=ServerImport.build(listOf(optionalRouterEntry),optionalRouterEntry.id,false,60,50,"Cloudflare")
                    DnsConfig.applyGenerated(generated,state.getJSONObject("globalDns"))
                    val cancelled=java.util.function.BooleanSupplier {
                        isDestroyed||isFinishing||automatic||findSelected()?.id!=optionalRouterEntry.id||
                            ClientPrimarySelection.selected(this)!=null
                    }
                    if(StandaloneRouterSelection.preflight(this,optionalRouterEntry,generated,state,cancelled)==null){
                        ui {busy=false;connect?.isEnabled=true;offerPrimaryChoice()}
                        return@execute
                    }
                    check(!cancelled.asBoolean){"Профиль изменился. Повторите подключение."}
                    val number=ClientTunStore(this).load().choosePort()
                    val content=generated.toString();ProfileStore(this).write(content);savedConfig=content
                    check(prefs.edit().putBoolean("tun",vpn).putInt("port",number)
                        .putBoolean("applyRoutes",true).putBoolean("catalogueProfile",true).commit())
                    ui {preparedProxyPort=number;busy=false;connect?.isEnabled=true
                        val consent=if(vpn)VpnService.prepare(this)else null
                        if(consent!=null)startActivityForResult(consent,1)else launchConnection()
                    }
                    return@execute
                }
                val wireGuardProfile=if(diagnostic)WgAddonPolicy.usesWireGuard(JSONObject(raw))
                    else !automatic&&findSelected()?.protocol?.let(WgAddonPolicy::isWireGuard)==true
                val packetEntry=if(diagnostic)null else findSelected()?.takeIf {WgAddonPolicy.standaloneProfile(it,vpn,automatic)}
                val packetRoutes=packetEntry?.let {entry->ProfilePolicyRuntime.routing(this) {
                    ClientPacketSelection.connectionRouting(routing.snapshot(),entry,catalogue.subscriptions(),catalogue.entries())
                }}
                val packetExitId=packetRoutes?.let(RouteServerPlan::defaultExitId)
                val usePacketBackend=packetEntry!=null&&(if(packetExitId!=null)ClientPrimarySelection.selected(this)!="singbox"
                    else WgAddonPolicy.prefersStandalone(this))
                if(packetEntry!=null&&usePacketBackend) {
                    if(EnginePackages.missing(this,setOf(WgAddonPolicy.KIND)).isNotEmpty()) {
                        ui {busy=false;connect?.isEnabled=true;installEngine(WgAddonPolicy.KIND)}
                        return@execute
                    }
                    val state=requireNotNull(packetRoutes)
                    val generated=ServerImport.build(listOf(packetEntry),packetEntry.id,false,60,50,"Cloudflare")
                    DnsConfig.applyGenerated(generated,state.getJSONObject("globalDns"))
                    if(packetExitId==null)ClientPacketSelection.validateConfiguration(this,packetEntry.original,ClientPacketSelection.validationDial(packetEntry.host),state)
                    else OwnedWgChainHop.validateDefaultEntry(this,generated,state,packetEntry,
                        requireNotNull(catalogue.entries().singleOrNull {it.id==packetExitId}) {"Сохранённый сервер выхода не найден."},vpn)
                    val content=generated.toString();ProfileStore(this).write(content);savedConfig=content
                    check(prefs.edit().putBoolean("tun",true).putBoolean("applyRoutes",true).putBoolean("catalogueProfile",true).commit())
                    ui {busy=false;connect?.isEnabled=true;val consent=VpnService.prepare(this);if(consent!=null)startActivityForResult(consent,1)else launchConnection()}
                    return@execute
                }
                val nativeBs=nativeBsHint&&findSelected()?.carrier?.let {profile->
                    BsNativeContract.connectionAvailable(this,profile,vpn)
                }==true
                check(!nativeBsHint||nativeBs){"Модуль БС изменился; повтори подключение."}
                val effectivePrimary=if(nativeBs)BsNativeContract.CHOICE else ClientPrimarySelection.effectiveWireGuardChoice(this,ClientPrimarySelection.requireSelected(this),wireGuardProfile)
                val requiredPrimary=if(nativeBs)null else EngineUpdatePrimary.kindForChoice(effectivePrimary)
                if(requiredPrimary!=null&&EnginePackages.missing(this,setOf(requiredPrimary)).isNotEmpty()) {
                    ui {busy=false;connect?.isEnabled=true;installEngine(requiredPrimary)}
                    return@execute
                }
                if(effectivePrimary==ClientXrayPrimaryIdentity.KIND) {
                    require(!diagnostic&&vpn&&!automatic) {"Xray требует режим VPN и один выбранный профиль."}
                    val entry=findSelected()?:throw IllegalArgumentException("Выберите сервер для Xray.")
                    val state=ProfilePolicyRuntime.routing(this) {
                        SubscriptionRouting.projectPool(routing.snapshot(),listOf(entry.id),catalogue.subscriptions(),catalogue.entries())
                    }
                    val source=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
                    val tunSettings=ClientTunStore(this).load()
                    val number=if(tunSettings.mixedEnabled)tunSettings.choosePort()else tunSettings.mixedPort
                    val prepared=ClientXrayPrimaryRuntime.prepare(this,source,state,true,
                        prefs.getBoolean(VpnOwnerIsolation.KEY,VpnOwnerIsolation.DEFAULT_ENABLED),number)
                    val reserves=PrimaryFallbackPolicy.order(effectivePrimary,prefs.getString(PrimaryFallbackPolicy.ORDER_KEY,"").orEmpty())
                    if(active()||!prefs.getBoolean(PrimaryFallbackPolicy.KEY,false)||reserves.size==1)
                        ClientXrayPrimaryRuntime.preflight(this,prepared)
                    // A fresh start with reserves performs the same native validation in the service before establishing TUN.
                    val content=source.toString()
                    ProfileStore(this).write(content,skipIdentical=true);savedConfig=content
                    check(prefs.edit().putBoolean("tun",true).putBoolean("applyRoutes",true).putBoolean("catalogueProfile",true).putInt("port",number).commit())
                    ui {
                        preparedProxyPort=number;busy=false;connect?.isEnabled=true
                        val consent=VpnService.prepare(this)
                        if(consent!=null)startActivityForResult(consent,1)else launchConnection()
                    }
                    return@execute
                }
                if(effectivePrimary=="steer") {
                    require(!diagnostic&&vpn) {"Steer: нужен режим VPN и сервер из каталога, не отдельный JSON-профиль."}
                    val autoPool=if(automatic)SteerAutomaticPool(ConnectionSections.entries(catalogue.entries(),false),catalogue.autoIds(),System.nanoTime().coerceAtLeast(1))else null
                    var entry=if(autoPool!=null)autoPool.candidates.firstOrNull()
                        ?:throw IllegalArgumentException("Отметь совместимые серверы Steer для автовыбора; другой движок автоматически не выбирается.")
                        else findSelected()?:throw IllegalArgumentException("Выбери сервер для Steer.")
                    require(entry.carrier==null&&entry.configuration==null) {"Steer пока не поддерживает это подключение."}
                    val routingGeneration=routing.generation()
                    val snapshot=ProfilePolicyRuntime.routing(this) {
                        SubscriptionRouting.projectPool(routing.snapshot(),listOf(entry.id),catalogue.subscriptions(),catalogue.entries())
                    }
                    val boundRoutes=RoutingConnectionBinding.prepare(this,if(automatic)snapshot else RoutingConnectionBinding.forManualVpn(snapshot),catalogue.entries(),entry.whitelists,catalogue.probes(),catalogue)
                    val chainExitId=RouteServerPlan.defaultExitId(boundRoutes)
                    if(chainExitId!=null){
                        require(!automatic) { NativeDefaultExit.UNSUPPORTED }
                        val exit=catalogue.entries().singleOrNull {it.id==chainExitId}
                        val generated=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
                        DnsConfig.applyGenerated(generated,boundRoutes.getJSONObject("globalDns"))
                        SteerDefaultExitPlan.preflight(this,generated,boundRoutes,entry,requireNotNull(exit),vpn)
                        val number=ClientTunStore(this).load().choosePort()
                        val content=generated.toString()
                        ProfileStore(this).write(content);savedConfig=content
                        check(prefs.edit().putBoolean("tun",true).putInt("port",number).putBoolean("applyRoutes",true)
                            .putBoolean("catalogueProfile",true).commit())
                        ui {preparedProxyPort=number;busy=false;connect?.isEnabled=true;val consent=VpnService.prepare(this);if(consent!=null)startActivityForResult(consent,1)else launchConnection()}
                        return@execute
                    }
                    if(RouteServerPlan.activeIds(boundRoutes).isNotEmpty()){
                        PresetAssets.requireAvailable(this,boundRoutes)
                        val preparation=NativeRoutePreparation.capture(this,entry,boundRoutes,catalogue.entries())
                        val number=ClientTunStore(this).load().choosePort()
                        preparation.validate(this,true,number,java.util.function.BooleanSupplier {isDestroyed||isFinishing})
                        val content=preparation.source().toString()
                        ProfileStore(this).write(content);savedConfig=content
                        check(prefs.edit().putBoolean("tun",true).putInt("port",number).putBoolean("applyRoutes",true).putBoolean("catalogueProfile",true).commit())
                        ui {preparedProxyPort=number;busy=false;connect?.isEnabled=true;val consent=VpnService.prepare(this);if(consent!=null)startActivityForResult(consent,1)else launchConnection()}
                        return@execute
                    }
                    val result=ClientPrimarySelection.steerSnapshot(this,boundRoutes,vpn,prepareCachedGeo={
                        !isDestroyed&&!isFinishing&&routing.generation()==routingGeneration
                    })
                    require(result.supported) {ClientPrimarySelection.steerFailure(result)}
                    if(CompactProtocolPolicy.eligible(entry))CompactProtocolSession.preflight(this,entry,routing.snapshot())
                    if(!ConnectionStartPolicy.skipTemporarySteerWorker(automatic,RouteServerPlan.activeIds(routing.snapshot()).isNotEmpty())) {
                    val session=ClientPrimaryWorker.connect(this,"steer",System.nanoTime().coerceAtLeast(1),null)
                    try {
                        entry=(autoPool?.candidates?:listOf(entry)).firstOrNull {candidate->
                            val effective=if(CompactProtocolPolicy.eligible(candidate)){
                                val request=CompactProtocolSession.preflight(this,candidate,routing.snapshot())
                                OptionalCoreProcess.check(this,request,java.util.function.BooleanSupplier{isDestroyed||isFinishing})
                                // Validation only. No listener, protocol login, stored
                                // profile rewrite or guessed connectivity proof.
                                CompactProtocolPolicy.effective(candidate,10900,java.util.UUID.randomUUID().toString(),java.util.UUID.randomUUID().toString())
                            }else candidate
                            session.validate(SteerProbePlan.profile(effective),result.settingsJson!!,org.mcrf.engine.spi.v1.Engine.Mode.VPN).supported
                        }?:throw IllegalArgumentException("Steer не поддерживает параметры отмеченных серверов. Отметки и выбор движка не изменены.")
                    }finally{session.close()}
                    }
                    val content=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare").toString()
                    ProfileStore(this).write(content);savedConfig=content
                    check(prefs.edit().putBoolean("tun",true).putBoolean("applyRoutes",true).putBoolean("catalogueProfile",true).commit())
                    ui {busy=false;connect?.isEnabled=true;val consent=VpnService.prepare(this);if(consent!=null)startActivityForResult(consent,1)else launchConnection()}
                    return@execute
                }
                val clientTun=ClientTunStore(this);val tunSettings=clientTun.load();val proxyAuth=clientTun.auth()
                val number=diagnosticPort?:tunSettings.choosePort()
                var content = raw
                if (!diagnostic && catalogue.entries().isEmpty() && prefs.getBoolean("catalogueProfile", false)) throw IllegalArgumentException("Добавь или выбери подключение в разделе «Серверы».")
                val routes = if (diagnostic) null else RoutingConnectionBinding.prepare(this,routing.snapshot().let {
                    if(vpn&&!automatic)RoutingConnectionBinding.forManualVpn(it)else it
                },catalogue.entries(),whitelists,catalogue.probes(),catalogue)
                if (!diagnostic && catalogue.entries().isNotEmpty()) {
                    val boundPrimary=if(RoutingConnectionBinding.enabled(routes!!))(routes.optJSONObject(RoutingConnectionBinding.DEFAULT)?.let{RouteServerPlan.ids(it).firstOrNull()}?:RouteServerPlan.activeIds(routes).firstOrNull())?.let{id->catalogue.entries().firstOrNull{it.id==id}}else null
                    val chosen = boundPrimary?:findSelected()
                    if(nativeBs&&boundPrimary!=null&&boundPrimary.id!=selected) {
                        require(boundPrimary.carrier?.let {BsNativeContract.connectionAvailable(this,it,vpn)}==true) {
                            "БС: привязанный в правилах сервер не поддерживает автономное подключение."
                        }
                    }
                    if (!automatic && chosen?.carrier != null) {
                        NativeCarrier.executable(this, EngineModules.carrierKind(chosen.carrier))
                        NativeCarrier.requireOptions(this,chosen.carrier)
                    }
                    val policy=sectionPolicy
                    val pool = if(boundPrimary!=null)listOf(boundPrimary)else ConnectionSections.entries(if (automatic) catalogue.startupEntries(policy,refresh=true) else catalogue.entries(),whitelists)
                    if (automatic && pool.isEmpty()) throw IllegalArgumentException("В этом разделе нет отмеченных совместимых серверов для автовыбора. Отметь хотя бы один сервер нужного раздела.")
                    val generated = if(boundPrimary==null&&automatic&&policy==AutoSelection.BS_ENGINES) BsPlan.build(pool,prefs.getInt("interval",60),AutoSelectionDeviation.millis(prefs),"Cloudflare")
                        else ServerImport.build(pool, boundPrimary?.id?:selected, boundPrimary==null&&automatic, prefs.getInt("interval", 60), AutoSelectionDeviation.millis(prefs), "Cloudflare")
                    if (automatic || chosen == null || chosen.configuration == null) DnsConfig.applyGenerated(generated, routes!!.getJSONObject("globalDns"))
                    content = generated.toString()
                }
                val routeServers=if(diagnostic)emptyList()else catalogue.entries()
                if(!diagnostic) {
                    val ids=RouteServerPlan.activeIds(routes!!).toSet()
                    val extra=routeServers.filter {it.id in ids}.mapNotNull {it.carrier}
                    val template=if(content.trimStart().startsWith("{"))JSONObject(content)else JSONObject()
                    val effectiveRoutes=ProfilePolicyRuntime.routing(this) {
                        val sourceIds=SubscriptionRouting.sourceIds(template,null,routeServers).ifEmpty {listOfNotNull(findSelected()?.id)}
                        SubscriptionRouting.projectPool(routes,sourceIds,catalogue.subscriptions(),catalogue.entries())
                    }
                    if(nativeBs||ConnectionStartPolicy.servicePrepares(false,ids.isNotEmpty()))PresetAssets.requireAvailable(this,effectiveRoutes)
                    else PresetAssets.requireAvailable(this,routes,effectiveRoutes)
                    ConnectTiming.measure(this,"masque_prepare"){WdttMasqueRegistration.prepare(this,template,extra,java.util.function.BooleanSupplier{isDestroyed||isFinishing})}
                }
                // P049_DEFER_BEGIN: raw profile only; actual worker validates the ONE service-built config.
                if(nativeBs||ConnectionStartPolicy.servicePrepares(diagnostic,routes?.let {RouteServerPlan.activeIds(it).isNotEmpty()}?:false)) {
                    val availability=OptionalCorePlan(ProfileConfig.build(content,vpn,number),OptionalCoreStore(this).load(),CoreTuningStore(this).load())
                    for(item in availability.entries())if(EnginePackages.missing(this,setOf(item.request.kind)).isNotEmpty())throw ClientOptionalCoreRequired(item.request.kind)
                    ConnectTiming.measure(this,"profile_save"){ProfileStore(this).write(content,skipIdentical=true)}
                    savedConfig=content
                    check(prefs.edit().putBoolean("tun",vpn).putInt("port",number).putBoolean("applyRoutes",true).putString("autoPolicy",sectionPolicy)
                        .putBoolean("catalogueProfile",catalogue.entries().isNotEmpty()).commit())
                    ui {preparedProxyPort=number;busy=false;connect?.isEnabled=true;val consent=if(vpn)VpnService.prepare(this)else null;if(consent!=null)startActivityForResult(consent,1)else launchConnection()}
                    return@execute
                }
                // P049_DEFER_END
                var prepared = LocalProxyConfig.apply(ProfileConfig.build(content, vpn, number),proxyAuth); if (!diagnostic) prepared=RouteRules.apply(prepared, routes!!, vpn, PresetAssets.resolve(this,routes),PresetAssets.ipRuleSetTags(this,routes),DirectDnsNetwork.ipv4Only(this),routeServers,dnsViaProxy=ClientBehaviorStore.load(this).dnsViaProxy,singBoxPacketExit=effectivePrimary=="singbox")
                val extensionSettings=OptionalCoreStore(this).load()
                val coreSettings=CoreTuningStore(this).load()
                val engineLease=EngineUpdateGate.acquireUsage(this)?:throw IllegalArgumentException("Завершите обновление движка перед проверкой подключения.")
                try {
                if(!diagnostic)RouteServerSession.check(this,RouteServerPlan(routes!!,routeServers,singBoxPacketExit=effectivePrimary=="singbox"),java.util.function.BooleanSupplier{isDestroyed||isFinishing})
                val plan=OptionalCorePlan(prepared,extensionSettings,coreSettings)
                val bridges=linkedMapOf<String,JSONObject>()
                plan.preflight(java.util.function.BooleanSupplier{isDestroyed||isFinishing}) {entry->
                    val request=entry.request
                    if(EnginePackages.missing(this,setOf(request.kind)).isNotEmpty())throw ClientOptionalCoreRequired(request.kind)
                    OptionalCoreProcess.check(this,request,java.util.function.BooleanSupplier{isDestroyed||isFinishing})
                    bridges[entry.tag]=OptionalCoreConfig.bridgeOutbound(entry.tag,10900+bridges.size,java.util.UUID.randomUUID().toString(),java.util.UUID.randomUUID().toString(),request.kind)
                }
                prepared=CoreTuningConfig.apply(plan.replace(bridges),coreSettings)
                require(vpn||tunSettings.mixedEnabled||tunSettings.customListeners().isNotEmpty()){ "В режиме прокси включите локальный listener." }
                prepared=ClientTunConfig.apply(prepared,tunSettings,proxyAuth,number).config
                ClientPrimarySelection.validateNative(this,prepared.toString(),vpn)
                } finally {engineLease.close()}
                ProfileStore(this).write(content); savedConfig = content
                check(prefs.edit().putBoolean("tun", vpn).putInt("port", number).putBoolean("applyRoutes", !diagnostic)
                    .apply {if(!diagnostic)putString("autoPolicy",sectionPolicy)}
                    .putBoolean("catalogueProfile", !diagnostic && catalogue.entries().isNotEmpty()).commit())
                ui { preparedProxyPort=number;busy = false; connect?.isEnabled = true; val consent = if (vpn) VpnService.prepare(this) else null; if (consent != null) startActivityForResult(consent, 1) else launchConnection() }
            } catch (error: Exception) {
                val primaryFailure=ClientPrimaryPreparationFailure.code(error)
                if(primaryFailure!=null)ClientEvents.record(this,"Движки","Подготовка основного движка: $primaryFailure")
                ClientEvents.record(this,"Подключение","Ошибка до запуска VPN/прокси · подготовка профиля · ${NetworkRecoveryFailure.classify(error).detail}")
                ui { busy = false; connect?.isEnabled = true
                    if(error is ClientOptionalCoreRequired)installEngine(error.kind)
                    else if(error is WdttMasqueConsentRequired)WdttMasqueUi.consent(this)
                    else if(error is PresetAssets.DownloadRequired) {
                        val capturedServer=selected
                        val capturedAutomatic=automatic
                        offerPresetDownload(error) {
                            if(selected==capturedServer&&automatic==capturedAutomatic)
                                prepareConnection(diagnostic,true,whitelists,preferredServerId)
                            else toast("Списки загружены. Повтори подключение для выбранного сервера.")
                        }
                    }
                    else {
                        val message=when {
                            primaryFailure!=null->ClientPrimaryPreparationFailure.message(primaryFailure)
                            error is IllegalArgumentException->error.message.orEmpty()
                            else->"Не удалось сохранить или проверить профиль подключения."
                        }
                        connectionPreparationError=ClientEvents.redact(message).ifBlank {"Не удалось подготовить подключение."}.take(600)
                        ClientEvents.record(this,"Ошибка","Ошибка подключения: $connectionPreparationError")
                        updateHomeControl();alert("Подключение",connectionPreparationError.orEmpty())
                    }
                }
            } finally {ConnectTiming.mark(this,"ui_prepare",prepareAt)}
        }
    }
    private var routingDownloadDialog:AlertDialog?=null
    internal fun offerPresetDownload(request:PresetAssets.DownloadRequired, cancelled:()->Unit={}, resume:()->Unit) {
        if(working()||isFinishing||isDestroyed||routingDownloadDialog?.isShowing==true){cancelled();return}
        val dialog=ThemedDialogBuilder(this).setTitle("Геоданные для маршрутов")
            .setMessage("Для продолжения загрузите:\n${request.names.joinToString("\n")}")
            .setNegativeButton("Отмена",null).setPositiveButton("Загрузить",null).create()
        var completed=false
        routingDownloadDialog=dialog
        dialog.setOnDismissListener {
            if(routingDownloadDialog===dialog)routingDownloadDialog=null
            if(!completed)cancelled()
        }
        dialog.setOnShowListener {
            val download=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            download.setOnClickListener {
                if(working())return@setOnClickListener
                busy=true
                dialog.setCancelable(false)
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=false
                download.isEnabled=false
                dialog.setMessage("Загружаем и проверяем геоданные…")
                fun failed() {
                    busy=false
                    dialog.setMessage("Не удалось загрузить или проверить геоданные. Проверьте подключение к интернету и повторите загрузку.")
                    dialog.setCancelable(true)
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=true
                    download.isEnabled=true
                }
                try {
                    worker.execute {
                        try {
                            PresetAssets.download(applicationContext,request)
                            ui {busy=false;completed=true;dialog.dismiss();resume()}
                        } catch(_:Exception) { ui { failed() } }
                    }
                } catch(_:java.util.concurrent.RejectedExecutionException) { failed() }
            }
        }
        dialog.show()
    }
    private var connectionStartedNs=0L
    private fun launchConnection(resume: Boolean = false) {
        if(EngineUpdates.installationPending(this)||EngineUpdateScripts.mutationPending()){toast("Завершите обновление движка перед подключением");return}
        connectionPreparationError=null
        val launch=Intent(this, McrfVpnService::class.java).setAction(McrfVpnService.START).putExtra("tun", prefs.getBoolean("tun", true)).putExtra("port", prefs.getInt("port", 10808)).putExtra("applyRoutes", prefs.getBoolean("applyRoutes", true))
        if (resume) launch.putExtra(McrfVpnService.RESUME_REQUEST, true)
        launch.putExtra(ConnectTiming.EXTRA,connectionStartedNs);connectionStartedNs=0
        launch.putExtra("pendingWhitelists",pendingConnectionWhitelists?:findSelected()?.whitelists?:false)
        launch.putExtra(McrfVpnService.MANUAL_VPN,!automatic)
        launch.putExtra(McrfVpnService.REQUESTED_PROFILE,selected)
        preparedProxyPort?.let {launch.putExtra("preparedProxyPort",it)};preparedProxyPort=null
        startForegroundService(launch)
    }
    private fun refreshSelectedServer() {
        selectedServer?.text=findSelected()?.takeIf {ConnectionSections.belongs(it,false)}?.name?:"VPN-сервер не выбран"
        autoControlsRefresh?.invoke();captchaControlsRefresh?.invoke();pageRefresh?.invoke();updateHomeControl()
        refreshAutoSelectionUi()
    }
    fun select(id: String) {
        if(working())return
        val entry=catalogue.entries().firstOrNull {it.id==id}?:return
        val action=ServerTapPolicy.action(selected,automatic,id,active(),McrfVpnService.selectedId)
        if(action.save) {
            if(!prefs.edit().remove("warpSelectionJournal").putString("selected",id).putBoolean("automatic",false).commit()) {
                alert("Подключение","Не удалось сохранить выбранный сервер.");return
            }
            selected=id;automatic=false
            LastConnectionFailure.clear()
        }
        BsAutoSelectionPolicy.remember(prefs,entry)
        refreshSelectedServer()
        if(action.reconnect) {
            val request=serverSwitch.request(id,entry.whitelists,SystemClock.elapsedRealtime())
            startService(Intent(this,McrfVpnService::class.java).setAction(McrfVpnService.STOP).putExtra(ServerSwitchTransition.EXTRA,request.token))
            handler.post(serverSwitchPoll)
            updateHomeControl()
        }
    }
    fun selectRoutingGroup(id:String) {
        if(working()||McrfVpnService.cleanupPending()||ConnectionPresentation.pending(McrfVpnService.status))return
        if(RoutingGroups.active(routing.snapshot())==id)return
        val reconnect=active()
        val generation=routing.generation()
        var saved=false
        var missingEngine:String?=null
        var masqueConsent=false
        var missingPresets:PresetAssets.DownloadRequired?=null
        run(Operation {
            val state=routing.snapshot();RoutingGroups.select(state,id)
            if(reconnect) {
                val primary=ClientPrimarySelection.selected(this)
                val entry=findSelected()
                val bsEntry=entry?.carrier?.let {BsNativeContract.routerTransport(this,it,false)}==true
                val nativeExit=RouteServerPlan.defaultExitId(state)?.takeIf {exitId->
                    (primary==null||primary==ClientPrimaryCorePolicy.Core.STEER.id||
                        bsEntry&&(primary!="singbox"||catalogue.entries().any {
                            it.id==exitId&&RouteServerPlan.wireGuardExitEligible(it)
                        })||primary!="singbox"&&entry?.protocol?.let(WgAddonPolicy::isWireGuard)==true)&&
                        !RouteServerPlan.hasChainedRule(state)
                }
                val plan=RouteServerPlan(state,catalogue.entries(),nativeExitId=nativeExit,
                    xrayPrimary=primary==ClientXrayPrimaryIdentity.KIND&&nativeExit==null,singBoxPacketExit=primary=="singbox",
                    xrayPacketExit=primary==ClientXrayPrimaryIdentity.KIND&&nativeExit==null)
                try {
                    PresetAssets.requireActive(this,state)
                    RouteServerSession.check(this,plan,java.util.function.BooleanSupplier{isDestroyed||isFinishing})
                    if(plan.entries.any {it.carrier?.optBoolean("rt_masque")==true}) {
                        if(!WdttMasqueStore.accepted(this))throw WdttMasqueConsentRequired()
                        require(WdttMasqueStore.load(this)!=null) {"Для первой подготовки MASQUE отключите MCRF и подключитесь заново. Активная группа правил не изменена."}
                    }
                }catch(error:PresetAssets.DownloadRequired){missingPresets=error;return@Operation ""}
                catch(error:ClientOptionalCoreRequired){missingEngine=error.kind;return@Operation ""}
                catch(_:WdttMasqueConsentRequired){masqueConsent=true;return@Operation ""}
            }
            routing.save(state)
            saved=true
            "Группа правил переключена"
        },true,Runnable {
            missingPresets?.let {request->
                pendingRulesTile=0
                offerPresetDownload(request) {
                    if(routing.generation()==generation)selectRoutingGroup(id)
                    else toast("Списки загружены. Выбери группу маршрутов повторно.")
                }
                return@Runnable
            }
            missingEngine?.let {pendingRulesTile=0;installEngine(it);return@Runnable}
            if(masqueConsent){pendingRulesTile=0;WdttMasqueUi.consent(this);return@Runnable}
            if(saved)McrfQuickTile.refresh(this)
            if(saved&&reconnect&&active()) {
                startService(Intent(this,McrfVpnService::class.java).setAction(McrfVpnService.RELOAD_ROUTES))
            }
        })
    }
    fun setAutomatic(value: Boolean):Boolean {
        if(active()&&catalogue.entries().firstOrNull {it.id==McrfVpnService.selectedId}?.let { !ConnectionSections.belongs(it,connectionSectionWhitelists()) }==true){toast("Сначала отключи соединение в другом разделе");return false}
        automatic = value; prefs.edit().remove("warpSelectionJournal").putBoolean("automatic", value).apply()
        if (!value) {
            ProbeCoordinator.cancel(this)
            McrfVpnService.selectedId.takeIf { id -> active() && catalogue.entries().any { it.id == id } }?.let {
                selected = it; prefs.edit().putString("selected", it).apply()
            }
            if (active()) startService(Intent(this, McrfVpnService::class.java).setAction(McrfVpnService.AUTO_OFF))
        }
        return true
    }
    fun reconcileSelection(firstIfEmpty: Boolean) { val previous = selected.isNotEmpty(); if (findSelected() == null) selected = ""; if (firstIfEmpty && !previous && selected.isEmpty()) selected = catalogue.entries().firstOrNull()?.id.orEmpty(); prefs.edit().remove("warpSelectionJournal").putString("selected", selected).apply() }
    internal fun importTvProfile(profile: TvTransferredProfile) {
        if (!working()) engineImport.showTvProfile(profile)
    }
    fun importDialog(initial: String = "") {
        if(working())return
        val transfer = initial.trim()
        if (ConfigShare.isShareLink(transfer)) {
            ConfigShareUi.accept(this, transfer)
            return
        }
        if (BackupRestoreLink.isRestoreLink(transfer)) {
            BackupUi(this).restoreLink(transfer)
            return
        }
        if (KaringBackupLink.matches(transfer)) {
            engineImport.showKaringBackup(transfer)
            return
        }
        if(CompatibilityImportEncrypted.isEncrypted(transfer)) {
            CompatibilityImportUi.importEncrypted(this,transfer){importDialog(it)};return
        }
        engineImport.show(initial)
    }
    fun installEngine(kind:String){if(!working())engineImport.showEngine(kind)}
    fun installPrimaryEngine(kind:String){
        if(working())return
        pendingPrimaryInstallKind=kind
        check(prefs.edit().putString("pendingPrimaryInstallKind",kind).commit())
        engineImport.showEngine(kind)
    }
    fun engineInstallConfirmed(kind:String?){
        if(kind==null||pendingPrimaryInstallKind!=kind)return
        pendingPrimaryInstallKind=null
        check(prefs.edit().remove("pendingPrimaryInstallKind").commit())
        if(ClientPrimarySelection.selected(this)==null)primaryHost.selectValidated(EngineUpdatePrimary.choiceId(kind))
    }
    @JvmOverloads fun startBulkEngineRemoval(kinds:Collection<String>,completed:(()->Unit)?=null){
        if(working()||bulkEngineRemovalRequest!=0)return
        bulkEngineRemovalCompleted=completed
        bulkEngineRemoval.clear();bulkEngineRemoval.addAll(kinds.distinctBy(EngineStorage::removalPackageId))
        continueBulkEngineRemoval()
    }
    fun stopProcessesForEngineRemoval(){
        engineImport.cancelForProcessRecovery()
        stopOwnedEngineProcesses()
        val started=SystemClock.elapsedRealtime()
        val check=object:Runnable{override fun run(){
            if(isFinishing||isDestroyed)return
            val released=try{!EngineUpdateGate.blocksUsage(this@MainActivity)}catch(_:Exception){false}
            if(!active()&&!McrfVpnService.cleanupPending()&&ProbeCoordinator.measurements==null&&!EngineProcessRecovery.running()&&!EngineProcessRecovery.failure()&&released){engineImport.resumed();toast("Процессы движков остановлены. Можно повторить действие.");render();return}
            if(SystemClock.elapsedRealtime()-started>=20_000){alert("Остановка процессов","Не все процессы освободились. Если открыта системная установка или удаление, завершите её и повторите. Остальные процессы продолжают останавливаться.");return}
            handler.postDelayed(this,250)
        }}
        handler.post(check);toast("Завершаем процессы движков…")
    }
    fun stopOwnedEngineProcesses(){
        serverSwitch.cancel();handler.removeCallbacks(serverSwitchPoll)
        ProbeCoordinator.cancel(this)
        telegram.setEnabled(false)
        startService(Intent(this,McrfVpnService::class.java).setAction(McrfVpnService.STOP))
        EngineProcessRecovery.request(applicationContext)
    }
    private fun continueBulkEngineRemoval(){
        while(bulkEngineRemoval.isNotEmpty()){
            val kind=bulkEngineRemoval.removeFirst()
            val request=EngineStorage.launchRemoval(this,kind)
            if(request!=null){bulkEngineRemovalRequest=request;return}
        }
        bulkEngineRemovalRequest=0
        render();toast("Окна удаления движков закрыты")
        val completed=bulkEngineRemovalCompleted;bulkEngineRemovalCompleted=null;completed?.invoke()
    }
    fun canOfferEngineUpdates()=!(BuildConfig.DEBUG&&intent.getBooleanExtra("test_no_prompts",false))&&!working()&&!isFinishing&&!isDestroyed&&hasWindowFocus()&&engineImport.state==null&&!onboardingVisible&&primaryChooser?.isShowing!=true&&carrierChallengeDialog?.isShowing!=true&&!EngineUpdates.installationPending(this)
    fun updateInstalledEngines(assets:List<EnginePackage>,completed:()->Unit={}){
        prepareEngineUpdates(assets,emptyList(),completed)
    }
    internal fun replaceUniversalEngineApks(replacements:List<EngineStartupPolicy.AbiReplacement>,completed:()->Unit) {
        prepareEngineUpdates(replacements.map { it.asset },replacements,completed)
    }
    private fun prepareEngineUpdates(assets:List<EnginePackage>,replacements:List<EngineStartupPolicy.AbiReplacement>,completed:()->Unit){
        if(working()||engineImport.state!=null){completed();return}
        worker.execute {
            try {
                val installed=EngineStartupUpdates.installed(applicationContext,replacements.isNotEmpty())
                val eligible=if(replacements.isEmpty())assets else replacements.filter { installed[it.asset.engine]==it.installed }.map { it.asset }
                val remaining=EngineStartupPolicy.stillNeeded(eligible,installed)
                    .filterNot {EnginePackages.installed(applicationContext,it)}
                runOnUiThread {try {if(!isFinishing&&!isDestroyed&&!working()&&engineImport.state==null){if(remaining.isEmpty())toast("Нет обновлений для установленных движков")else engineImport.showUpdates(remaining,replacements.isNotEmpty())}}finally {completed()}}
            } catch(_:Exception) {
                runOnUiThread {try {if(!isFinishing&&!isDestroyed)alert("Обновления движков","Не удалось повторно проверить установленные движки. Пакеты не изменены; открой приложение повторно.")}finally {completed()}}
            }
        }
    }
    override fun onNewIntent(incoming: Intent) {
        super.onNewIntent(incoming);setIntent(incoming)
        if(incoming.getBooleanExtra(TrafficCapturePage.OPEN,false)){
            incoming.removeExtra(TrafficCapturePage.OPEN);openTrafficCapture();return
        }
        if(!RuAppTunnelNotice.handle(this)&&!handleQuickTile()){receiveConfigLink(incoming);openPendingLink()}
    }
    private fun receiveConfigLink(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val input = incoming.dataString
        val link = if (ConfigShareUi.isTransferLink(input) || KaringBackupLink.matches(input)) input else ImportLink.config(input)
        incoming.data = null
        if (link == null) { if (!loading) alert("Импорт", "Не удалось прочитать ссылку подключения."); return }
        pendingConfigLink = link
    }
    private fun openPendingLink() {
        if (working() || engineImport.state != null) return
        val value = pendingConfigLink ?: return
        pendingConfigLink = null
        if (ConfigShareUi.isTransferLink(value) || KaringBackupLink.matches(value)) {
            importDialog(value)
        } else {
            current = "Главная"; render(); engineImport.show(value, true)
        }
    }
    fun refreshSubscriptions() = run(Operation {
        val changes=SubscriptionUpdates.refresh(this,catalogue)
        reconcileSelection(false)
        changes.summary()
    })
    fun protocols(): AlertDialog? = try {
        ProtocolsSheet.show(this,false,primaryHost)
    } catch (_: Exception) { alert("Протоколы", "Не удалось открыть таблицу протоколов."); null }
    fun interface Operation { @Throws(Exception::class) fun run(): String }
    internal fun readSubscriptionInterval(loaded: (Int?) -> Unit) {
        if (isFinishing || isDestroyed) return
        try {
            presentationWorker.execute {
                val interval = try { SubscriptionOptionsStore.load(applicationContext).intervalMinutes }
                catch (_: Exception) { null }
                ui { if (!isFinishing && !isDestroyed) loaded(interval) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            if (!isFinishing && !isDestroyed) loaded(null)
        }
    }
    /** Read-only UI preparation must not globally disable navigation/editors. */
    @JvmOverloads fun readPresentation(operation:Operation,completed:Runnable?=null){
        if(isFinishing||isDestroyed){completed?.run();return}
        try{presentationWorker.execute {
            try{val message=operation.run();ui {if(!isFinishing&&!isDestroyed){completed?.run();toast(message)}}}
            catch(error:Exception){ui {if(!isFinishing&&!isDestroyed){completed?.run();if(error !is java.util.concurrent.CancellationException)alert("Приложения","Не удалось загрузить список приложений. Попробуй ещё раз.")}}}
        }}catch(_:java.util.concurrent.RejectedExecutionException){completed?.run()}
    }
    @JvmOverloads fun run(operation: Operation, rebuild: Boolean = true, completed: Runnable? = null, rebuildOnFailure: Boolean = true) {
        if (isFinishing || isDestroyed) { completed?.run(); return }
        if (working()) { completed?.run(); return }; busy = true
        try { worker.execute { try { val message = operation.run(); ui { busy = false; if (rebuild) render(); completed?.run(); toast(message) } }
            catch (error: Exception) { ui { busy = false; if (rebuildOnFailure) render(); completed?.run(); if (error is java.util.concurrent.CancellationException) toast(error.message.orEmpty()) else alert("Настройки", if (error is IllegalArgumentException) error.message.orEmpty() else "Не удалось завершить операцию. Обновите раздел и проверьте текущие данные перед повтором.") } } } }
        catch (_: java.util.concurrent.RejectedExecutionException) {
            busy = false; completed?.run()
            if (!isFinishing && !isDestroyed) toast("Операция не запущена. Откройте раздел повторно.")
        }
    }
    /** Keep editor drafts on failure or busy rejection; cleanup still runs on every completion. */
    fun runAfterSuccess(operation: Operation, rebuild: Boolean, onSuccess: Runnable, completed: Runnable? = null) {
        val outcome = OperationSuccessGate()
        run(Operation { outcome.execute { operation.run() } }, rebuild, Runnable {
            outcome.complete({ onSuccess.run() }, { completed?.run() })
        })
    }
    // Pool persistence must block competing edits, not masquerade as a VPN connection.
    private var poolSaveBusy=false
    fun saveAutoMark(id:String,value:Boolean,completed:Runnable):Boolean {
        if(working())return false
        poolSaveBusy=true
        worker.execute {
            try {catalogue.setAuto(id,value);ui {poolSaveBusy=false;completed.run();updateHomeControl()}}
            catch(error:Exception){ui {poolSaveBusy=false;completed.run();updateHomeControl();alert("Автовыбор",if(error is IllegalArgumentException)error.message.orEmpty()else"Не удалось сохранить отметку. Предыдущая настройка сохранена.")}}
        }
        return true
    }
    fun working() = busy || loading || poolSaveBusy || serverSwitch.target!=null || McrfVpnService.directTunWorking()
    fun probing()=probeBusy||ProbeCoordinator.measurements!=null
    fun measureServers(operation:Operation, structureChanged: () -> Boolean = { false }){
        if(loading||probing())return
        probeBusy=true
        updateHomeControl()
        probeWorker.execute {try{
            val message=operation.run();ui {probeBusy=false;if(structureChanged())render()else pageRefresh?.invoke();updateHomeControl();toast(message)}
        }catch(error:Exception){ui {probeBusy=false;if(structureChanged())render()else pageRefresh?.invoke();updateHomeControl();if(error is java.util.concurrent.CancellationException)toast("Замер остановлен")else alert("Замер серверов",if(error is IllegalArgumentException)error.message.orEmpty()else"Не удалось проверить серверы. Предыдущие результаты сохранены.")}}}
    }
    private fun ui(block: () -> Unit) { runOnUiThread { if (!isFinishing && !isDestroyed) block() } }
    fun toast(message: String) {
        if(message.isNotBlank())
            Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
    }
    internal fun shareConnection(entry: ServerImport.Server) {
        ServerShareUi.show(this, entry.id)
    }

    fun share(label: String, value: String) { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, label).putExtra(Intent.EXTRA_TEXT, value), "Поделиться")) }
    fun saveBackupDocument(file: java.io.File) {
        pendingBackupPath = file.absolutePath
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_TITLE, "MCRF-${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())}.mcrfbackup"), 7)
    }
    fun showQr(label: String, value: String) {
        try {
            val matrix = QrCodec.encode(value, 512)
            val pixels = IntArray(512*512) { i -> if (matrix[i%512, i/512]) Color.BLACK else Color.WHITE }
            val bitmap = Bitmap.createBitmap(pixels, 512, 512, Bitmap.Config.ARGB_8888)
            val view = ImageView(this).apply { setImageBitmap(bitmap); adjustViewBounds = true; setPadding(dp(16), dp(16), dp(16), dp(16)); contentDescription = "QR-код $label" }
            ThemedDialogBuilder(this).setTitle(label).setView(view).setNegativeButton("Закрыть", null).setPositiveButton("Поделиться ссылкой") { _, _ -> share(label, value) }.create().apply {
                setOnDismissListener { view.setImageDrawable(null); bitmap.recycle() }; show()
            }
        } catch (_: Exception) { alert("QR-код", "Подключение слишком длинное для QR. Поделись ссылкой или файлом.") }
    }
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if(request==VkUpgradeNotice.LOGIN_REQUEST){
            if(result==RESULT_OK)deployUi?.vkLoginReturned()
            VkUpgradeNotice.loginReturned(this,result==RESULT_OK)
            return
        }
        if(request == VkRelayLoginActivity.REQUEST) {
            if(result == RESULT_OK) {
                deployUi?.vkLoginReturned()
                if(::engineImport.isInitialized) engineImport.vkLoginReturned()
            }
            return
        }
        if(request==TrafficCapturePage.VPN||request==TrafficCapturePage.EXPORT){trafficCapturePage?.onActivityResult(request,result,data);return}
        if(request==ExpressiveWallpaper.REQUEST){
            if(result==RESULT_OK)data?.data?.let {uri->
                runAfterSuccess(Operation {ExpressiveWallpaper.import(this,uri);""},false,Runnable {
                    prefs.edit().putBoolean(ExpressiveWallpaper.ENABLED,true).apply()
                    refreshWallpaperAppearance()
                })
            }
            return
        }
        if(request==AnubisModuleInstall.REQUEST){
            AnubisModuleInstall.returned()
            if(current==ClientSettingsNavigation.ANUBIS)render()
            return
        }
        if(request==ShizukuInstall.REQUEST){
            if(result==RESULT_OK&&current==ClientSettingsNavigation.ANUBIS)ManagedAppFreezeUi.resumeSetup(this)
            return
        }
        val fontScope=AppTypography.Scope.entries.firstOrNull {it.request==request}
        if(fontScope!=null){
            val key=AppTypography.CUSTOM
            if(result==RESULT_OK)data?.data?.let {uri->
                runAfterSuccess(Operation {AppTypography.importFont(this,fontScope,key,uri);""},false,Runnable {
                    prefs.edit().putString(fontScope.key,key).apply()
                    applyUserThemeColors()
                })
            }
            return
        }
        if(EngineUpdateMigrationUi.returned(this,request,result))return
        if(BsEngineMigration.returned(this,request,result))return
        if(request==bulkEngineRemovalRequest&&request!=0){
            worker.execute {runCatching {EngineUpdates.applyInstallerResult(applicationContext,request,result)};ui {bulkEngineRemovalRequest=0;continueBulkEngineRemoval()}}
        }else if (request == 9 || request == 10 || EngineUpdateGate.isInstallerRequest(request)) engineImport.returned(request,result,data)
        if (request == 1 && result == RESULT_OK) launchConnection()
        if (request == 5 && result == RESULT_OK) { prefs.edit().putBoolean("tun", true).apply(); render(); prepareConnection(false) }
        if (request == 6 && result == RESULT_OK) data?.getStringExtra("qr")?.let { importDialog(it) }
        if (request == 7) {
            val file = BackupUi.cached(this, pendingBackupPath); pendingBackupPath = null
            if (file != null && result == RESULT_OK && data?.data != null) { val uri = data.data!!; run(Operation {
                try { val output = contentResolver.openOutputStream(uri, "wt") ?: throw IllegalArgumentException("Не удалось сохранить бэкап.")
                    output.use { destination -> file.inputStream().use { it.copyTo(destination) } }; "Бэкап сохранён" } finally { file.delete() }
            }, false) } else file?.delete()
        }
        if (request == 8 && result == RESULT_OK && data?.data != null) BackupUi(this).restore(data.data!!)
        if (request == 3 && result == RESULT_OK && data?.data != null) { val uri = data.data!!; var imported = ""; run(Operation { imported = contentResolver.openInputStream(uri)?.use(ImportIO::readText) ?: throw IllegalArgumentException("Не удалось прочитать файл."); "Файл прочитан" }, false, Runnable { if (imported.isNotBlank()) importDialog(imported) }) }
    }
    internal fun removeExpressiveWallpaper() {
        runAfterSuccess(Operation {ExpressiveWallpaper.remove(this);""},false,Runnable {
            prefs.edit().remove(ExpressiveWallpaper.ENABLED).apply()
            expressiveWallpaperSettingsExpanded=false
            refreshWallpaperAppearance()
        })
    }
    override fun onSaveInstanceState(state: Bundle) {
        state.putString("trafficCaptureOrigin",trafficCaptureOrigin)
        state.putBoolean("trafficCaptureFromAssistant",trafficCaptureFromAssistant)
        if(current==TrafficCapturePage.TITLE)trafficCapturePage?.let {capture->
            state.putBundle("trafficCapturePage",Bundle().also(capture::save))
        }
        state.putString("helpExpertTarget",helpExpertTarget); state.putString("lastSettingsPage",lastSettingsPage);state.putString("page", current);state.putString("connectionPage",lastConnectionPage); state.putString("settingsOrigin",settingsOrigin);state.putString("advancedOrigin",advancedOrigin);state.putBoolean("settingsDirectEntry",settingsDirectEntry);state.putBoolean("returnToDeployVk",returnToDeployVk);state.putString("selectedDeployRecipe",selectedDeployRecipe); state.putInt("scroll", activeScroll?.scrollY ?: 0); state.putString("backupPath", pendingBackupPath);state.putString("constructorDraft",layoutEditor.snapshot());super.onSaveInstanceState(state) }
    private fun screenState():ScreenState {activeScroll?.let {scrollPositions[current]=it.scrollY};return ScreenState(current,scrollPositions.toMap(),engineImport.state,pendingConfigLink,settingsOrigin,settingsDirectEntry,lastConnectionPage,advancedOrigin)}
    override fun onRetainNonConfigurationInstance(): Any = screenState()
    override fun startActivityForResult(intent:Intent,requestCode:Int,options:Bundle?) {
        recentsDeparture.launched()
        try {super.startActivityForResult(intent,requestCode,options)}catch(error:Exception){recentsDeparture.launchFailed();throw error}
    }
    override fun onUserLeaveHint(){recentsDeparture.userLeave();super.onUserLeaveHint()}
    override fun onResume() { super.onResume();trafficCapturePage?.resume();resourceMonitor.onResume();val appearanceChanged=applyForegroundAppearance();if(::engineImport.isInitialized)engineImport.resumed();TelemetryCadence.resumed(this);handler.removeCallbacks(recentsPrivacyCheck);recentsDeparture.resumed();animationResumed=true;(connect as? ForgeConnectionButton)?.resumeAnimation(true); if(!tvUi)telegram.bind();catalogueRefreshRequested=true;handler.removeCallbacks(refresh);handler.post(refresh);EngineUpdates.recover(this);if(!tvUi)ClientBehaviorUi.applyRecents(this);if(!loading&&!appearanceChanged&&current==ClientSettingsNavigation.ANUBIS)render();if(!loading&&!appearanceChanged&&current==ClientSettingsNavigation.UPDATES&&!working())render() else if(!loading&&!appearanceChanged&&ClientSettingsNavigation.isSettings(current))pageRefresh?.invoke() }
    override fun onPause() {expressiveSwipe.cancelGesture();trafficCapturePage?.pause();resourceMonitor.onPause();if(::engineImport.isInitialized)engineImport.paused();TelemetryCadence.paused(this);if(!tvUi)ClientBehaviorUi.applyRecents(this);recentsDeparture.paused();animationResumed=false;(connect as? ForgeConnectionButton)?.resumeAnimation(false); telegram.unbind();pendingSettingsSave?.let { handler.removeCallbacks(it); it.run() }; handler.removeCallbacks(refresh); super.onPause();handler.postDelayed(recentsPrivacyCheck,250) }
    override fun onStop() {
        super.onStop()
        resourceMonitor.onStop()
        serviceTestsUi?.close(); serviceTestsUi=null
        serviceDiagnosticsUi?.close(); serviceDiagnosticsUi=null
        RandomAppearance.foreground.stopped(isChangingConfigurations)
        finishHiddenUiIfLeaving()
    }
    private fun applyForegroundAppearance():Boolean{
        try {
            if(UserThemeColorsUi.randomizeForeground(this)){
                activeScroll?.let {scrollPositions[current]=it.scrollY}
                if(!loading)applyUserThemeColors()else {
                    UserThemeColorsUi.configure(this);Loft.apply(Loft.dark)
                    window.setBackgroundDrawable(Loft.rootBackground(this))
                    // Refresh the retained bar's palette even while the loading
                    // shell is kept (no extra render or catalogue work).
                    if(bottomNavigation!=null)updateBottomNavigation()
                }
                return true
            }
        }catch(error:Exception){toast(error.message?:"Не удалось обновить оформление")}
        return false
    }
    private fun finishHiddenUiIfLeaving() {
        if(tvUi)return
        val hidden=try{ClientBehaviorStore.load(this).hideRecents}catch(_:Exception){false}
        if(recentsDeparture.removeUi(hidden,isChangingConfigurations,isFinishing,isInMultiWindowMode)) {
            // RecentTasks keeps the top excluded task. Finish ONLY its UI after a
            // background pause as well (Samsung Overview can omit userLeaveHint).
            // The foreground VPN service has stopWithTask=false. Own pickers and
            // configuration changes remain protected; resume cancels delayed work.
            // Keep navigation in process memory, never rewrite profiles/preferences.
            hiddenScreenState=screenState()
            finishAndRemoveTask()
        }
    }
    override fun onDestroy() {
        trafficCapturePage?.close()
        expressiveSwipe.reset()
        expressiveWallpaperDrawable?.stopAnimation()
        if(android.os.Build.VERSION.SDK_INT>=33)systemBackCallback?.let {onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)}
        systemBackCallback=null
        connectionDock?.close();connectionDock=null
        resourceMonitor.close()
        experienceChooser?.dismiss();experienceChooser=null
        communityUpdateDialog?.setOnDismissListener(null);communityUpdateDialog?.dismiss();communityUpdateDialog=null
        serviceTestsUi?.close(); serviceTestsUi=null
        serviceDiagnosticsUi?.close(); serviceDiagnosticsUi=null
        AppUpdateInstallUi.close(this)
        serverSwitch.cancel();handler.removeCallbacks(serverSwitchPoll)
        presentationWorker.shutdownNow()
        startupAccessPending=null;startupAccessWorker.shutdownNow()
        // An unchosen prompt is not a solved/cancelled challenge. A replacement
        // Activity may offer it again; never retain a window from the old owner.
        carrierChallengePromptId?.let {id->
            if(id.startsWith("openflux:"))OpenFluxVerificationRequests.registry.reopenAfterRecreate(id.removePrefix("openflux:"))
            else CarrierChallenge.get(id)?.opened=false
        }
        carrierChallengeDialog?.dismiss();carrierChallengeDialog=null;carrierChallengePromptId=null
        routingScreenCache.clear();warpController?.detach();warpController=null;deployUi?.detach();deployUi=null;ProbeCoordinator.unobserve(probeRefresh);handler.removeCallbacksAndMessages(null);worker.shutdown();probeWorker.shutdown();super.onDestroy()
    }
    fun alert(title: String, message: String) { if (!isFinishing && !isDestroyed) ThemedDialogBuilder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show() }
    fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    fun text(value: String, size: Int, color: Int) = TextView(this).apply { text = value; textSize = size.toFloat(); setTextColor(color); includeFontPadding = false }
    fun flat(color: Int, radius: Int, stroke: Int) = GradientDrawable().apply {
        val concept=HomeUiTheme.concept
        setColor(if(concept==null&&(color==Loft.SURFACE||color==Loft.FIELD))Loft.translucent(color)else color)
        cornerRadius=dp(if(radius==0)0 else concept?.corners?:radius).toFloat()
        if(stroke!=0)setStroke(dp(concept?.border?:1),stroke)
    }
    fun icon(name: String, color: Int): Drawable = if(name in setOf("chain","globe","apps","direct"))RouteEditorIcon(name,color,resources.displayMetrics.density)else Loft.Icon(name, color, resources.displayMetrics.density)
    fun iconButton(name: String, description: String, glyphSize:Int=22): Button {
        val glyph = icon(name, Loft.MUTED)
        return styleButton(object : Button(this) { override fun onDraw(canvas: Canvas) { super.onDraw(canvas); val size = dp(glyphSize); val x = (width-size)/2; val y = (height-size)/2; glyph.setBounds(x, y, x+size, y+size); glyph.alpha = if (isEnabled) 255 else 85; glyph.draw(canvas) } }, "", false).apply {
            contentDescription = description; setPadding(0, 0, 0, 0); background = RippleDrawable(ColorStateList.valueOf(Loft.ripple()), flat(Color.TRANSPARENT, 14, 0), flat(Color.WHITE, 14, 0)) }
    }
    fun button(label: String, accent: Boolean) = if(label=="i")iconButton("info","Справка",20)else styleButton(Button(this), label, accent)
    private fun styleButton(button: Button, label: String, accent: Boolean) = StandardButtons.style(this,button,label,accent)
    fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = if(dashboardLayout())DashboardUi.cardSurface(this@MainActivity)
            else Loft.glass(this@MainActivity)
    }
    internal fun adaptWallpaperText(label:TextView,preferred:Int) {
        if(!dashboardLayout()||expressiveWallpaperDrawable==null)return
        val rootPosition=IntArray(2)
        val labelPosition=IntArray(2)
        val sampledBounds=android.graphics.Rect()
        var sampledWallpaper:ExpressiveWallpaper.Backdrop?=null
        var sampledRevision=-1
        val listener=android.view.ViewTreeObserver.OnPreDrawListener {
            val wallpaper=expressiveWallpaperDrawable
            if(wallpaper!=null&&label.isShown&&label.width>0&&label.height>0){
                shell.getLocationInWindow(rootPosition)
                label.getLocationInWindow(labelPosition)
                val left=labelPosition[0]-rootPosition[0]+label.totalPaddingLeft
                val top=labelPosition[1]-rootPosition[1]+label.totalPaddingTop
                val textWidth=label.layout?.let {layout->
                    (0 until layout.lineCount).maxOfOrNull(layout::getLineWidth)?.toInt()
                }?:label.width
                val right=(left+textWidth).coerceAtMost(labelPosition[0]-rootPosition[0]+label.width-label.totalPaddingRight)
                val bottom=labelPosition[1]-rootPosition[1]+label.height-label.totalPaddingBottom
                if(bottom>0&&top<shell.height&&
                    (wallpaper!==sampledWallpaper||wallpaper.sampleRevision!=sampledRevision||
                        sampledBounds.left!=left||sampledBounds.top!=top||sampledBounds.right!=right||sampledBounds.bottom!=bottom)){
                    sampledWallpaper=wallpaper
                    sampledRevision=wallpaper.sampleRevision
                    sampledBounds.set(left,top,right,bottom)
                    val choice=wallpaper.textInk(preferred,left,top,right,bottom)
                    if(label.currentTextColor!=choice)label.setTextColor(choice)
                    val shadow=if(android.graphics.Color.luminance(choice)>.4f)android.graphics.Color.BLACK else android.graphics.Color.WHITE
                    if(label.shadowColor!=shadow)label.setShadowLayer(dp(2).toFloat(),0f,0f,shadow)
                }
            }
            true
        }
        label.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view:View){view.viewTreeObserver.addOnPreDrawListener(listener)}
            override fun onViewDetachedFromWindow(view:View){view.viewTreeObserver.removeOnPreDrawListener(listener)}
        })
        if(label.isAttachedToWindow)label.viewTreeObserver.addOnPreDrawListener(listener)
    }
    internal fun materialHeadingColor(accent:Boolean):Int {
        val surface=Loft.dialogSurface()
        val foreground=if(accent)Loft.ACCENT else Loft.INK
        if(UserThemeColors.contrast(foreground,surface)>=7.0)return foreground
        val neutral=if(Loft.dark)Color.WHITE else Color.BLACK
        for(step in 1..10){
            val color=Loft.mix(foreground,neutral,step/10f)
            if(UserThemeColors.contrast(color,surface)>=7.0)return color
        }
        return neutral
    }
    internal fun settingsHeadingColor(fallback:Int=Loft.INK):Int =
        if(dashboardLayout()&&ClientSettingsNavigation.isSettings(current))materialHeadingColor(true) else fallback
    fun section(parent:LinearLayout,label:String) {
        parent.addView(text(label,10,settingsHeadingColor(Loft.MUTED)).apply {
            letterSpacing=.1f
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            if(dashboardLayout()&&ClientSettingsNavigation.isSettings(current)&&parent.background==null)
                adaptWallpaperText(this,currentTextColor)
        },space(0,12))
    }
    fun divider(parent: LinearLayout, top: Int, bottom: Int) { parent.addView(View(this).apply { setBackgroundColor(Loft.LINE) }, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(top); bottomMargin = dp(bottom) }) }
    fun tune(control: Switch) {
        if(tvUi)control.setPaddingRelative(dp(10),control.paddingTop,dp(10),control.paddingBottom)
        control.setTextColor(Loft.INK)
        control.textSize=14f
        control.minHeight=dp(48)
        control.switchPadding=dp(12)
        if(dashboardLayout())DashboardUi.styleSwitch(control)else {
            val states=arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf())
            control.thumbTintList=ColorStateList(states,intArrayOf(Loft.ACCENT,Loft.MUTED))
            control.trackTintList=ColorStateList(states,intArrayOf(Loft.mix(Loft.SURFACE,Loft.ACCENT,.38f),Loft.LINE))
        }
    }
    fun editor(hint: String) = EditText(this).apply { this.hint = hint; setHintTextColor(Loft.MUTED); setTextColor(Loft.INK); textSize = 14f; gravity = Gravity.TOP; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; typeface=Typeface.create("sans-serif",Typeface.NORMAL);includeFontPadding=false; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS; setPadding(dp(12), dp(12), dp(12), dp(12)); background = if(dashboardLayout())CompactUi.choiceBackground(this@MainActivity)else flat(Loft.FIELD,12,Loft.LINE); minimumHeight = dp(48) }
    fun number(value: Int) = editor("").apply { setSingleLine(true); inputType = InputType.TYPE_CLASS_NUMBER; setText(value.toString()) }
    fun field(label: String, control: View) = LinearLayout(this).apply {
        if(control is Spinner){
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false;minimumHeight=dp(48)
            addView(text(label,13,Loft.INK).apply {gravity=Gravity.CENTER_VERTICAL;maxLines=2},LinearLayout.LayoutParams(0,-2,1f).apply {marginEnd=dp(8)})
            addView(control,LinearLayout.LayoutParams(0,dp(48),1.2f))
        }else {orientation=LinearLayout.VERTICAL;addView(text(label,12,Loft.MUTED));addView(control,space(8,16))}
    }
    fun space(top: Int, bottom: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top); bottomMargin = dp(bottom) }
    fun spinnerAdapter(labels: Array<String>): ArrayAdapter<String> = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, labels) {
        private fun style(view: View, dropdown: Boolean) = (view as TextView).apply { setTextColor(Loft.INK); textSize = 13f; minHeight = dp(48); gravity = Gravity.CENTER; maxLines = 2; includeFontPadding=false;ellipsize = TextUtils.TruncateAt.END;setPadding(0,0,0,0); if (dropdown) { setPadding(dp(12), dp(8), dp(12), dp(8)); setBackgroundColor(Loft.SURFACE) } }
        override fun getView(position: Int, previous: View?, parent: ViewGroup) =
            style(super.getView(position, previous, parent), false).also(AppTypography::applyTree)
        override fun getDropDownView(position: Int, previous: View?, parent: ViewGroup) =
            style(super.getDropDownView(position, previous, parent), true).also(AppTypography::applyTree)
    }
    fun picker(labels: Array<String>, index: Int):Spinner = object:Spinner(this,Spinner.MODE_DROPDOWN){
        private var choices:android.widget.PopupWindow?=null
        override fun performClick():Boolean {
            if(!isEnabled)return false
            choices?.dismiss()
            val current=adapter?:return false
            val items=(0 until current.count).map {DropdownPopup.Item(current.getItem(it).toString())}
            choices=if(dashboardLayout())ExpressiveContextMenu.show(this@MainActivity,this,null,items,selectedItemPosition){setSelection(it)}
            else DropdownPopup.show(this@MainActivity,this,null,items,selectedItemPosition){setSelection(it)}
            return true
        }
        override fun onDetachedFromWindow(){choices?.dismiss();choices=null;super.onDetachedFromWindow()}
    }.apply {adapter=spinnerAdapter(labels);setSelection(max(0,index));minimumHeight=dp(48);setPadding(dp(8),0,dp(28),0);background=LayerDrawable(arrayOf(if(dashboardLayout())CompactUi.choiceBackground(this@MainActivity)else DropdownStyle.decoration(this@MainActivity),Chevron()));setPopupBackgroundDrawable(Loft.popupBackground(this@MainActivity))}
    fun selectedListener(selected: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener { override fun onNothingSelected(parent: AdapterView<*>?) = Unit; override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = selected(position) }
    private inner class Chevron : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(canvas: Canvas) { val x = (bounds.right-dp(18)).toFloat(); val y = bounds.exactCenterY(); paint.color = Loft.MUTED; paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(2).toFloat(); paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND; canvas.drawPath(Path().apply { moveTo(x-dp(4), y-dp(2)); lineTo(x, y+dp(2)); lineTo(x+dp(4), y-dp(2)) }, paint) }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }; override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }; override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
