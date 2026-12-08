package org.mcrf.client

import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/** The simple inventory uses the same worker/native gates as the ordinary chooser. */
internal object PackageAPrimarySelection {
    private val worker=Executors.newSingleThreadExecutor {task->Thread(task,"mcrf-primary-choice").apply {isDaemon=true}}
    private val busy=AtomicBoolean()
    fun host(activity:MainActivity)=object:EngineUpdatePrimaryUi.Host {
        override fun selected()=ClientPrimarySelection.selected(activity)
        override fun confirmationRequired()=!activity.prefs.getBoolean(ClientPrimarySelection.DUAL_CONFIRMED,false)
        override fun validateFullSnapshot(choiceId:String)=emptyList<String>()
        override fun selectValidated(choiceId:String)=choose(activity,choiceId)
        override fun selectValidated(choiceId:String,onSelected:()->Unit)=choose(activity,choiceId,onSelected)
    }
    fun choose(activity:MainActivity,choice:String,onSelected:()->Unit={}) {
        if(activity.working()||!busy.compareAndSet(false,true))return
        worker.execute {
            try {
                require(!activity.active()&&ProbeCoordinator.measurements==null){"Останови соединение и замер перед сменой движка."}
                val routes=RoutingStore(activity).apply {load()}
                val connections=Connections(activity).apply {load()}
                val before=ProfileStore.historySnapshot(activity)
                val selected=connections.entries().firstOrNull {it.id==activity.prefs.getString("selected","")}
                val state=routes.snapshot()
                val wg=selected?.protocol?.let(WgAddonPolicy::isWireGuard)==true
                if(wg)RouteServerPlan.requireNoWireGuardChain(state)
                val effective=ClientPrimarySelection.effectiveWireGuardChoice(activity,choice,wg)
                val steerExitId=RouteServerPlan.defaultExitId(state).takeIf { effective=="steer" }
                val packet=effective=="steer"&&selected?.protocol?.let(WgAddonPolicy::isWireGuard)==true
                val vpn=activity.prefs.getBoolean("tun",true)
                if(choice=="steer"&&!packet&&steerExitId==null)AutomaticSteerGeo.prepare(activity,routes)
                if(effective==ClientXrayPrimaryIdentity.KIND) {
                    val prepared=ClientXrayPrimaryRuntime.prepare(activity,
                        before.getValue("profile.enc").takeIf(String::isNotBlank)?.let(::JSONObject),state,vpn,
                        activity.prefs.getBoolean(VpnOwnerIsolation.KEY,VpnOwnerIsolation.DEFAULT_ENABLED))
                    ClientXrayPrimaryRuntime.preflight(activity,prepared)
                }else if (steerExitId!=null) {
                    val entry=requireNotNull(selected)
                    val exit=connections.entries().singleOrNull {it.id==steerExitId}
                    val source=ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")
                    DnsConfig.applyGenerated(source,state.getJSONObject("globalDns"))
                    SteerDefaultExitPlan.preflight(activity,source,state,entry,requireNotNull(exit),vpn)
                } else if(packet) {
                    require(vpn){"Компактный WG/AWG работает только в режиме VPN."}
                    val entry=requireNotNull(selected)
                    ClientPacketSelection.validateConfiguration(activity,entry.original,ClientPacketSelection.validationDial(entry.host))
                } else if(effective=="steer"&&RouteServerPlan.activeIds(routes.snapshot()).isNotEmpty()) {
                    require(vpn){"Диспетчер Steer требует режим VPN."}
                    NativeRoutePreparation.capture(activity,requireNotNull(selected){"Выбери основной сервер Steer."},routes.snapshot(),connections.entries())
                        .validate(activity,true,activity.prefs.getInt("port",10808),BooleanSupplier {activity.isFinishing||activity.isDestroyed})
                } else {
                    val settings=if(effective=="steer")ClientPrimarySelection.steerSnapshot(activity,routes.snapshot(),vpn,true).let {
                        require(it.supported){ClientPrimarySelection.steerFailure(it)};it.settingsJson
                    } else before.getValue("profile.enc").takeIf {it.isNotBlank()}?.let {
                        ClientPrimarySelection.envelope(ClientPrimarySelection.prepared(activity,it,vpn,activity.prefs.getInt("port",10808)),vpn,ClientBehaviorStore.load(activity).metered)
                    }
                    if(settings!=null&&before.getValue("profile.enc").isNotBlank()) {
                        val session=ClientPrimaryWorker.connect(activity,effective,System.nanoTime().coerceAtLeast(1),null,ClientPrimaryValidationWorkerService::class.java)
                        try {
                            val profile=if(effective=="steer")requireNotNull(selected){"Выбери сервер Steer."}.original else ""
                            val result=session.validate(profile,settings,if(vpn)org.mcrf.engine.spi.v1.Engine.Mode.VPN else org.mcrf.engine.spi.v1.Engine.Mode.PROXY)
                            require(result.supported){"Профиль не поддерживается (${result.code})."}
                        } finally {session.close()}
                    }
                }
                require(!activity.isDestroyed&&!activity.isFinishing&&!activity.active()&&ProbeCoordinator.measurements==null){"Состояние подключения изменилось. Повтори выбор."}
                require(ProfileStore.historySnapshot(activity)==before){"Настройки изменились во время проверки. Повтори выбор."}
                ClientPrimarySelection.select(activity,choice,checkTrafficChoice=steerExitId==null)
                val label=when(choice) {
                    "steer" -> "Steer"
                    ClientXrayPrimaryIdentity.KIND -> "Xray-core"
                    else -> "sing-box"
                }
                activity.runOnUiThread {if(!activity.isDestroyed&&!activity.isFinishing){activity.render();activity.toast("Основной движок: $label");onSelected()}}
            } catch(e:ClientPrimarySelection.DnsModelConsentRequired) {
                activity.runOnUiThread {if(!activity.isDestroyed&&!activity.isFinishing)ThemedDialogBuilder(activity)
                    .setTitle("Модель DNS Steer").setMessage("Разрешить обработку DNS выбранным движком Steer? После подтверждения профиль и маршруты будут проверены перед сменой движка.")
                    .setNegativeButton("Отмена",null).setPositiveButton("Разрешить"){_,_->
                        if(activity.prefs.edit().putBoolean(ClientPrimarySelection.DNS_MODEL_V2_ACCEPTED,true).commit())choose(activity,choice,onSelected)
                    }.show()}
            } catch(e:PresetAssets.DownloadRequired) {
                activity.runOnUiThread {activity.offerPresetDownload(e){choose(activity,choice,onSelected)}}
            } catch(e:Exception) {
                activity.runOnUiThread {if(!activity.isDestroyed&&!activity.isFinishing)ThemedDialogBuilder(activity)
                    .setTitle("Основной движок")
                    .setMessage("Текущий профиль не прошёл проверку: ${ClientEvents.redact(e.message)}\n\nМожно выбрать установленный движок, затем выбрать совместимый сервер. Соединение автоматически не запустится.")
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Выбрать движок"){_,_->selectInstalled(activity,choice,onSelected)}.show()}
            } finally {busy.set(false)}
        }
    }
    /** A preferred engine and a compatible server are independent user choices.
     * Runtime admission still validates the full profile before any connection. */
    private fun selectInstalled(activity:MainActivity,choice:String,onSelected:()->Unit){
        if(!busy.compareAndSet(false,true))return
        worker.execute {
            try {
                require(!activity.isDestroyed&&!activity.isFinishing&&!activity.active()&&ProbeCoordinator.measurements==null){"Останови соединение и замер перед сменой движка."}
                ClientPrimarySelection.select(activity,choice)
                activity.runOnUiThread {if(!activity.isDestroyed&&!activity.isFinishing){activity.render();activity.toast("Движок выбран. Выберите совместимый сервер.");onSelected()}}
            }catch(error:Exception){
                activity.runOnUiThread {if(!activity.isDestroyed&&!activity.isFinishing)activity.alert("Основной движок",ClientEvents.redact(error.message))}
            }finally{busy.set(false)}
        }
    }
}
