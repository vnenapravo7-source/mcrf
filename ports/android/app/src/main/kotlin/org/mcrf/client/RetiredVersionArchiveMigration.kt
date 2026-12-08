package org.mcrf.client

import android.content.Context

internal object RetiredVersionArchiveMigration {
    fun run(context:Context) {
        val installation=context.packageManager.getPackageInfo(context.packageName,0)
        val state=context.getSharedPreferences("RetiredVersionArchiveMigration",Context.MODE_PRIVATE)
        val first=installation.firstInstallTime
        if(!RetiredVersionArchiveCleanup.eligible(first,installation.lastUpdateTime,state.getLong("completedInstallation",-1L)))return
        val packages=(listOf(context.packageName,EngineModules.LEGACY)+EngineModules.allKinds.map(EngineModules::packageName)).toSet()
        if(RetiredVersionArchiveCleanup.remove(context.noBackupFilesDir,packages)) {
            check(state.edit().putLong("completedInstallation",first).commit())
        }else ClientEvents.record(context,"Хранилище","Очистка прежних архивов APK завершена не полностью; повторим при следующем запуске. Профили и история настроек не затронуты.")
    }
}
