package org.mcrf.client

import android.content.Intent
import android.widget.LinearLayout

/** An explicit transport/account choice; never starts or restarts a VPN. */
internal object VkUpgradeNotice {
    internal const val LOGIN_REQUEST=6119
    private const val ACKNOWLEDGED="vkExistingCallsUpgrade210Acknowledged"
    private const val LOGIN_PENDING="vkUpgradeScopedLoginPending"

    fun add(activity:MainActivity,parent:LinearLayout,entries:()->List<ServerImport.Server>)=with(activity) {
        if(prefs.getBoolean(ACKNOWLEDGED,false))return@with
        if(VkRelayAccount(AndroidDeployStore(activity)).callEntryMode()!=VkCallEntryPolicy.SERVER)return@with
        @Suppress("DEPRECATION")
        val installed=packageManager.getPackageInfo(packageName,0)
        if(installed.lastUpdateTime<=installed.firstInstallTime||entries().none {VkUpgradeChoice.profile(it)!=null})return@with
        val panel=card().apply {tag="vk-existing-calls-upgrade";setPadding(dp(12),dp(10),dp(12),dp(10))}
        panel.addView(text("Подключение БС",15,Loft.INK),space(0,4))
        panel.addView(text("VK Teams — без аккаунта. VK Calls — со входом. «Игнор» — оставить как есть.",13,Loft.MUTED),space(0,8))
        val row=LinearLayout(activity).apply {orientation=LinearLayout.HORIZONTAL;isBaselineAligned=false;tag="vk-upgrade-actions"}
        fun action(label:String,primary:Boolean=false,click:()->Unit) {
            row.addView(button(label,primary).apply {
                textSize=13f;minimumWidth=0;minWidth=0;minimumHeight=dp(48);minHeight=dp(48)
                setPadding(dp(3),0,dp(3),0);setOnClickListener {click()}
            },LinearLayout.LayoutParams(0,-2,1f).apply {if(row.childCount>0)marginStart=dp(4)})
        }
        action("Vk Teams",true) {scope(activity,true)}
        action("Войти") {startScopedLogin(activity)}
        action("Игнор") {acknowledge(activity)}
        panel.addView(row,LinearLayout.LayoutParams(-1,-2))
        parent.addView(panel,space(8,12))
    }

    fun startScopedLogin(activity:MainActivity,retryCallLogin:Boolean=false) {
        activity.prefs.edit().putBoolean(LOGIN_PENDING,true).apply()
        try {
            activity.startActivityForResult(Intent(activity,VkRelayLoginActivity::class.java)
                .putExtra(VkRelayLoginActivity.SCOPED_EXISTING_CALLS,true)
                .putExtra(VkRelayLoginActivity.RETRY_CALL_LOGIN,retryCallLogin),LOGIN_REQUEST)
        }catch(_:Exception){activity.prefs.edit().remove(LOGIN_PENDING).apply();activity.toast("Не удалось открыть вход VK.")}
    }

    fun loginReturned(activity:MainActivity,success:Boolean) {
        val pending=activity.prefs.getBoolean(LOGIN_PENDING,false)
        activity.prefs.edit().remove(LOGIN_PENDING).apply()
        if(!pending)return
        // Global Account/Teams is already an explicit setting. Server rules
        // require a separate profile choice after login, including in Settings.
        if(success&&VkRelayAccount(AndroidDeployStore(activity)).callEntryMode()==VkCallEntryPolicy.SERVER)
            scope(activity,false)
        else activity.render()
    }

    private fun acknowledge(activity:MainActivity) {
        activity.prefs.edit().putBoolean(ACKNOWLEDGED,true).apply()
        activity.render()
    }

    private fun scope(activity:MainActivity,teams:Boolean) {
        val candidates=activity.catalogue.entries().filter {VkUpgradeChoice.profile(it)!=null}
        if(candidates.isEmpty()){activity.toast("Подходящих подключений больше нет.");return}
        val generation=ProfileStore.generation(activity)
        val title=if(teams)"Переключить на VK Teams" else "Применить вход VK Calls"
        fun apply(chosen:List<ServerImport.Server>) {
            if(chosen.isEmpty()){activity.toast("Выберите подключения.");return}
            val expected=VkUpgradeChoice.capture(chosen)
            activity.runAfterSuccess({
                if(teams)activity.catalogue.switchExistingCallsToTeams(expected,generation)
                else activity.catalogue.grantExistingVkCalls(expected,generation)
                ""
            },true,Runnable {acknowledge(activity);activity.toast("Сохранено. Изменения применятся при следующем подключении.")})
        }
        fun select() {
            val selected=BooleanArray(candidates.size)
            val dialog=ThemedDialogBuilder(activity).setTitle(title)
                .setMultiChoiceItems(candidates.map {DiagnosticsServerLabel.display(it)}.toTypedArray(),selected) {dialog,index,checked->
                    selected[index]=checked
                    (dialog as android.app.AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled=selected.any {it}
                }.setNegativeButton("Отмена",null)
                .setPositiveButton("Применить") {_,_->apply(candidates.filterIndexed {index,_->selected[index]})}.show()
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled=false
        }
        ThemedDialogBuilder(activity).setTitle(title)
            .setItems(arrayOf("Все подходящие QWDTT / WDTT / CSQTT", "Текущее подключение", "Выбрать подключения…")) {_,index->
                when(index) {
                    0->apply(candidates)
                    1->{
                        val id=if(activity.active())McrfVpnService.selectedId else activity.selected
                        val current=candidates.firstOrNull {it.id==id}
                        if(current==null)activity.toast("Активное подключение не поддерживает этот выбор.") else apply(listOf(current))
                    }
                    2->select()
                }
            }.setNegativeButton("Отмена",null).show()
    }
}
