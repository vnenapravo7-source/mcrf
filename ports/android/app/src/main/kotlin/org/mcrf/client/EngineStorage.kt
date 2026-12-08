package org.mcrf.client

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import java.io.File

object EngineStorage {
    const val LEGACY_REMOVAL_KIND="legacy"
    fun removalPackageId(kind:String)=if(kind==LEGACY_REMOVAL_KIND)EngineModules.LEGACY else EngineModules.packageName(kind)
    fun allRemovalKinds(context:android.content.Context):List<String> = (EngineModules.allKinds.sorted()+LEGACY_REMOVAL_KIND)
        .distinctBy(::removalPackageId).filter {kind->try{context.packageManager.getApplicationInfo(removalPackageId(kind),0);true}catch(_:android.content.pm.PackageManager.NameNotFoundException){false}}
    private fun removalSize(context:android.content.Context,kind:String):Size?=try {
        val id=removalPackageId(kind);val app=context.packageManager.getApplicationInfo(id,0)
        val apks=(listOf(app.sourceDir)+app.splitSourceDirs.orEmpty()).distinct().map(::File)
        val libs=File(app.nativeLibraryDir).listFiles().orEmpty().filter{it.name.endsWith(".so")&&it.isFile}
        Size(id,apks.sumOf{it.length()},libs.sumOf{it.length()},allocated(apks+libs))
    }catch(_:android.content.pm.PackageManager.NameNotFoundException){null}
    data class Size(val packageId:String,val apk:Long,val native:Long,val bytes:Long)
    fun format(context:android.content.Context,bytes:Long)=android.text.format.Formatter.formatShortFileSize(context,bytes)
    fun downloadAsset(kind:String):EnginePackage?=try{EnginePackages.knownAsset(kind,EnginePackage.abi(android.os.Build.SUPPORTED_ABIS.toList(),android.os.Process.is64Bit()))}catch(_:Exception){null}
    fun downloadBytes(kind:String,abi:String,asset:EnginePackage?):Long?=asset?.takeIf {
        BsEngineContract.covers(it.engine,kind) && it.abi==abi &&
            it.bytes in 1..EnginePackage.MAX_BYTES
    }?.bytes
    data class DisplayBytes(val apk:Long?,val device:Long?)
    fun displayBytes(download:Long?,installed:Size?):DisplayBytes=DisplayBytes(
        (if(installed!=null)installed.apk else download)?.takeIf{it>0},
        installed?.bytes?.takeIf{it>0}
    )
    fun description(activity:MainActivity,kind:String):String {
        val installed=size(activity,kind);val download=downloadAsset(kind)
        val facts=displayBytes(download?.bytes,installed)
        val apk=facts.apk?.let{format(activity,it)}?:"после проверки пакета"
        val device=facts.device?.let{format(activity,it)}?:if(installed==null)"не установлен"else"размер уточняется"
        return "APK: $apk\nНа устройстве: $device"
    }
    private fun allocated(files:List<File>):Long {
        val seen=hashSetOf<Pair<Long,Long>>()
        return files.sumOf {file->try{val stat=android.system.Os.stat(file.absolutePath);if(seen.add(stat.st_dev to stat.st_ino))stat.st_blocks*512L else 0L}catch(_:Exception){file.length()}}
    }
    fun mainApplicationBytes(context:android.content.Context):Long?=try{
        val stats=context.getSystemService(android.app.usage.StorageStatsManager::class.java).queryStatsForPackage(context.applicationInfo.storageUuid,context.packageName,android.os.Process.myUserHandle())
        // Android dataBytes already includes cacheBytes; don't add the cache twice.
        stats.appBytes+stats.dataBytes
    }catch(_:Exception){null}
    fun size(activity:MainActivity,kind:String):Size?=try{
        if(kind !in EngineModules.primaryCores+EngineModules.packetCores)EngineModules.executable(activity,kind)
        val plugin=if(kind==ClientXrayPrimaryIdentity.KIND)ClientXrayPrimaryReceipt.displayInfo(activity)
            else EngineModules.installation(activity,kind)
        val apks=(listOf(plugin.sourceDir)+plugin.splitSourceDirs.orEmpty()).distinct().map(::File)
        val libraries=if(plugin.packageName==EngineModules.LEGACY)EngineModules.libraries(kind).map{File(plugin.nativeLibraryDir,it)}
            else File(plugin.nativeLibraryDir).listFiles().orEmpty().filter{it.name.endsWith(".so")&&it.isFile}
        Size(plugin.packageName,apks.sumOf{it.length()},libraries.sumOf{it.length()},allocated(apks+libraries))
    }catch(_:Exception){null}
    fun removableKinds(activity:MainActivity,kinds:Collection<String>)=kinds.filter {kind->size(activity,kind)?.packageId?.let {it!=EngineModules.LEGACY}==true}.distinctBy {size(activity,it)!!.packageId}
    fun launchRemoval(activity:MainActivity,kind:String):Int? {
        val size=if(kind==LEGACY_REMOVAL_KIND)removalSize(activity,kind)else size(activity,kind)?:removalSize(activity,kind)
        if(size==null||size.packageId==EngineModules.LEGACY&&kind!=LEGACY_REMOVAL_KIND)return null
        if(activity.active()||ProbeCoordinator.measurements!=null){activity.alert("Удаление движка","Сначала отключи VPN/прокси и останови замер серверов.");return null}
        // Reconcile a completed installer before reporting the global gate as busy.
        runCatching {EngineUpdates.confirmPendingReceipt(activity)}
        val physicalKind=if(size.packageId==BsEngineContract.PACKAGE)BsEngineContract.KIND else kind
        val lease=EngineUpdateGate.beginMutation(activity,"engine_remove","remove",physicalKind)
            ?:run{activity.alert("Удаление движка","Другая установка или удаление ещё не завершены в Android.");return null}
        return try{
            @Suppress("DEPRECATION") val intent=Intent(Intent.ACTION_UNINSTALL_PACKAGE,Uri.parse("package:${size.packageId}"))
                .putExtra(Intent.EXTRA_RETURN_RESULT,true)
            activity.startActivityForResult(intent,lease.pending.requestCode)
            lease.pending.requestCode
        }catch(error:Exception){EngineUpdateGate.complete(activity,lease.pending.token){true};activity.alert("Удаление движка","Не удалось открыть системное окно удаления.");null}
    }
    fun removeAll(activity:MainActivity,kinds:Collection<String>,label:String){
        val removable=removableKinds(activity,kinds)
        if(removable.isEmpty()){activity.alert("Удаление движков","Установленных отдельных движков в этой группе нет.");return}
        ThemedDialogBuilder(activity).setTitle("Удалить $label?")
            .setMessage("Будут удалены отдельные пакеты: ${removable.size}. Подключения и настройки MCRF сохранятся. Android попросит подтвердить удаление каждого пакета.")
            .setNegativeButton("Отмена",null).setPositiveButton("Удалить"){_,_->activity.startBulkEngineRemoval(removable)}.show()
    }
    fun remove(activity:MainActivity,kind:String){
        val size=size(activity,kind)?:return
        if(size.packageId==EngineModules.LEGACY){activity.alert("Старый пакет","Сначала установи отдельный пакет ${kind.uppercase()}. Общий старый пакет не позволяет удалить только один движок.");return}
        if(activity.active()||ProbeCoordinator.measurements!=null){activity.alert("Удаление движка","Сначала отключи VPN/прокси и останови замер серверов.");return}
        ThemedDialogBuilder(activity).setTitle(if(size.packageId==BsEngineContract.PACKAGE)"Удалить BS Engine целиком?"else"Удалить ${kind.uppercase()}?")
            .setMessage("APK и библиотеки на устройстве: ${format(activity,size.bytes)}.\n\n"+if(size.packageId==BsEngineContract.PACKAGE)"Будут удалены все поколения CSQTT и QWDTT из BS Engine. Подключения сохранятся. Отдельный WDTT останется доступен."else"Остальные движки и сохранённые подключения останутся. Для нового подключения через этот движок потребуется повторная загрузка.")
            .setNegativeButton("Отмена",null).setPositiveButton("Удалить"){_,_->launchRemoval(activity,kind)}.show()
    }
}
