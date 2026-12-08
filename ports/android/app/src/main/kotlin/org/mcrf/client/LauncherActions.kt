package org.mcrf.client

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Bundle

/** Launcher-issued intents reach a private trampoline; public extras cannot toggle settings. */
internal object LauncherActions {
    const val VPN="org.mcrf.client.launcher.TOGGLE_VPN"
    const val AUTO_SELECTION="org.mcrf.client.launcher.TOGGLE_AUTO_SELECTION"
    const val AUTO_BS="org.mcrf.client.launcher.TOGGLE_AUTO_BS"
    fun command(action:String?)=when(action){
        VPN->"launcher-vpn"
        AUTO_SELECTION->"launcher-auto-selection"
        AUTO_BS->"auto-bs"
        else->null
    }
    fun refresh(context:Context){
        try{publish(context)}catch(error:Exception){android.util.Log.w("MCRF","Launcher actions unavailable: ${error.javaClass.simpleName}")}
    }
    private fun shortcutIcon(context:Context, image:Int):Icon {
        val bitmap=android.graphics.Bitmap.createBitmap(96,96,android.graphics.Bitmap.Config.ARGB_8888)
        val canvas=android.graphics.Canvas(bitmap)
        val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {color=0xff27344a.toInt()}
        canvas.drawCircle(48f,48f,47f,paint)
        context.getDrawable(image)?.mutate()?.apply {
            setTint(android.graphics.Color.WHITE)
            setBounds(22,22,74,74)
            draw(canvas)
        }
        return Icon.createWithBitmap(bitmap)
    }
    fun publish(context:Context){
        val manager=context.getSystemService(ShortcutManager::class.java)?:return
        val activity=android.content.ComponentName(context.packageName,LauncherIcons.current(context).alias)
        val specs=listOf(
            Triple(VPN,"Переключить VPN",R.drawable.qs_vpn),
            Triple(AUTO_SELECTION,"Автовыбор серверов",R.drawable.qs_rules),
            Triple(AUTO_BS,"Автоопределение БС",R.drawable.qs_auto_bs)
        )
        val shortcuts=specs.mapIndexed {rank,(action,title,image)->
            ShortcutInfo.Builder(context,action).setActivity(activity).setRank(rank)
                .setShortLabel(title).setLongLabel("Переключить ${if(action==AUTO_SELECTION)"автовыбор серверов" else if(action==AUTO_BS)"автоопределение БС" else "VPN"}")
                .setIcon(shortcutIcon(context,image))
                .setIntent(Intent(context,LauncherActionActivity::class.java).setAction(action)).build()
        }
        // Preserve unrelated dynamic/pinned application-launch shortcuts.
        check(manager.addDynamicShortcuts(shortcuts)){"Launcher shortcut update rejected"}
    }
}

class LauncherActionActivity:Activity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        try{
            if(state==null)LauncherActions.command(intent.action)?.let {command->
                val ticket=QuickTileCommand.issue(this,command)
                startActivity(Intent(this,MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(QuickTileCommand.EXTRA,ticket))
            }
        }finally{finish()}
    }
}
