package org.mcrf.client

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import java.io.File
import java.util.UUID

class BackupUi @JvmOverloads constructor(private val activity: MainActivity, private val dialogShown: (AlertDialog) -> Unit = {}) {
    fun resetDefaults() {
        if(activity.active()||ProbeCoordinator.measurements!=null) { activity.alert("Сброс настроек", "Сначала отключите соединение MCRF и остановите замер серверов."); return }
        val scopes = SettingsResetPlan.Choice.entries.toTypedArray()
        val names=scopes.map {it.title}.toTypedArray()
        var picker:AlertDialog?=null
        fun choose(index:Int) {
            val scope = scopes[index]
            val engines=if(scope==SettingsResetPlan.Choice.ALL_WITH_ENGINES)EngineStorage.allRemovalKinds(activity)else emptyList()
            val removal=if(scope!=SettingsResetPlan.Choice.ALL_WITH_ENGINES)""else if(engines.isEmpty())"\n\nОтдельных установленных движков нет."else
                "\n\nAndroid предложит удалить эти пакеты:\n"+engines.joinToString("\n",transform=EngineStorage::removalPackageId)+"\n\nУдаление каждого пакета можно отменить в системном окне."
            ThemedDialogBuilder(activity).setTitle("Сбросить: ${names[index]}?")
                .setMessage(scope.description+removal+"\n\nТекущее состояние будет сохранено в зашифрованной истории для отката.")
                .setNegativeButton("Отмена",null).setPositiveButton(if(scope==SettingsResetPlan.Choice.CONNECTION_DATA)"Удалить"else"Сбросить") { _, _ ->
                    if(!activity.active() && !activity.working()&&ProbeCoordinator.measurements==null) {
                        var done = false
                        activity.run(MainActivity.Operation { BackupDefaults.reset(activity,scope); done = true; "Выбранная область сброшена." },false,Runnable { if(done&&!activity.isDestroyed&&!activity.isFinishing) {
                            if(scope in setOf(SettingsResetPlan.Choice.ALL_SETTINGS,SettingsResetPlan.Choice.ALL_WITH_ENGINES,SettingsResetPlan.Choice.CONNECTION_DATA))ChangePreviewPolicy.disable(activity)
                            if(engines.isEmpty())activity.recreate()else activity.startBulkEngineRemoval(engines){activity.recreate()}
                        } })
                    }
                }.show().also(dialogShown)
        }
        val list=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL;setPadding(activity.dp(16),activity.dp(8),activity.dp(16),activity.dp(8));tag="reset-options"}
        scopes.forEachIndexed {index,choice->
            val row=LinearLayout(activity).apply {isBaselineAligned=false;gravity=android.view.Gravity.CENTER_VERTICAL}
            row.addView(activity.button(choice.title,false).apply {
                tag="reset-option-${choice.name}";setSingleLine(false);maxLines=3;minimumHeight=activity.dp(48)
                setOnClickListener {picker?.dismiss();choose(index)}
            },LinearLayout.LayoutParams(0,-2,1f))
            row.addView(activity.iconButton("info","Что сбросит вариант «${choice.title}»").apply {
                tag="reset-option-info-${choice.name}"
                setOnClickListener {ThemedDialogBuilder(activity).setTitle(choice.title).setMessage(SettingsResetPlan.information(choice)).setPositiveButton("Понятно",null).show().also(dialogShown)}
            },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)).apply {marginStart=activity.dp(8)})
            list.addView(row,activity.space(0,8))
        }
        val scroll=android.widget.ScrollView(activity).apply {defaultFocusHighlightEnabled=false;addView(list)}
        val created=ThemedDialogBuilder(activity).setTitle("Что сбросить?").setView(scroll).setNegativeButton("Отмена",null).create()
        picker=created;created.show();dialogShown(created)
    }
    private fun progress(message:String):AlertDialog=ThemedDialogBuilder(activity).setTitle("Бэкап")
        .setMessage(message).setView(android.widget.ProgressBar(activity)).create().apply {setCancelable(false);show();dialogShown(this)}
    fun export() {
        val dialog=ThemedDialogBuilder(activity,compactActions=true,singleRowActions=true).setTitle("Создать бэкап")
            .setMessage("Сохраните серверы, подписки, маршруты и настройки в файле или скопируйте ключ. Храните бэкап как пароль.")
            .setNeutralButton("Ключ",null)
            .setNegativeButton("Отмена",null).setPositiveButton("Файл",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if(activity.working())return@setOnClickListener
                dialog.dismiss()
                var link:String?=null
                activity.runAfterSuccess(MainActivity.Operation {
                    val bytes=AndroidBackup.export(activity.applicationContext,charArrayOf())
                    try {link=BackupRestoreLink.encode(bytes)} finally {bytes.fill(0)}
                    ""
                },false,Runnable {link?.let {ConfigShareUi.copyKey(activity,it)}},Runnable {link=null})
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if(activity.working())return@setOnClickListener
                dialog.dismiss()
                val pending=progress("Подготавливаем бэкап…")
                var exported:File?=null
                activity.run(MainActivity.Operation {
                    val bytes=AndroidBackup.export(activity.applicationContext,charArrayOf())
                    try {
                        val file=File(activity.cacheDir,"mcrf-backup-${UUID.randomUUID()}.enc")
                        check(file.createNewFile())
                        try {
                            android.system.Os.chmod(file.absolutePath,0x180)
                            file.outputStream().use {it.write(bytes)}
                            exported=file
                        } catch(error:Exception) {
                            file.delete()
                            throw error
                        }
                        "Бэкап подготовлен. Выберите место сохранения."
                    } finally {bytes.fill(0)}
                },false,Runnable {pending.dismiss();exported?.let {activity.saveBackupDocument(it)}})
            }
        }
        dialog.show();dialogShown(dialog)
    }
    fun chooseRestore() {
        if (activity.active()) { activity.alert("Бэкап", "Сначала отключите соединение MCRF. Восстановление заменит текущие подключения и маршруты."); return }
        ThemedDialogBuilder(activity,compactActions=true,singleRowActions=true).setTitle("Восстановить бэкап")
            .setMessage("Откройте файл резервной копии или вставьте ключ.")
            .setNeutralButton("Ключ") {_,_->ConfigShareUi.input(activity,backupOnly=true)}
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Файл") {_,_->activity.startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),8)}
            .show().also(dialogShown)
    }
    fun restore(uri:Uri)=restoreFrom {
        activity.contentResolver.openInputStream(uri)?.use(BackupCodec::read)?:error("Не удалось открыть бэкап.")
    }
    fun restoreLink(link:String) {
        if (activity.active() || activity.probing()) {
            activity.alert("Бэкап", "Сначала отключите соединение MCRF и остановите замеры.")
            return
        }
        restoreFrom {BackupRestoreLink.decode(link)}
    }
    private fun restoreFrom(read:()->ByteArray) {
        if(activity.working()||activity.active())return
        val pending=progress("Читаем и проверяем бэкап…")
        var preview:ChangePreview?=null;var legacy=false
        activity.run(MainActivity.Operation {
            val bytes=read()
            try {legacy=!BackupCodec.isPortable(bytes);if(!legacy)preview=AndroidBackup.prepareRestore(activity.applicationContext,bytes,charArrayOf())}
            finally {bytes.fill(0)}
            if(legacy)"Старый защищённый бэкап не применён."else"Бэкап проверен. Просмотрите изменения."
        },false,Runnable {pending.dismiss();if(legacy)activity.alert("Старый бэкап","Этот файл зашифрован паролем. Создайте новый бэкап без пароля в версии приложения, где он был сохранён. Текущие данные не изменены.")else preview?.let(::showPreview)})
    }
    private fun showPreview(preview:ChangePreview) {
        if(activity.isFinishing||activity.isDestroyed)return
        ChangePreviewUi.show(activity,"Изменения из бэкапа",preview) {
            if(activity.active()){activity.alert("Бэкап","Сначала отключите соединение MCRF.");return@show}
            val pending=progress("Применяем бэкап…");var restored=false
            activity.run(MainActivity.Operation {
                check(!activity.active())
                AndroidBackup.applyRestore(activity.applicationContext,preview);restored=true;"Бэкап восстановлен"
            },false,Runnable {pending.dismiss();if(restored)activity.recreate()})
        }.also(dialogShown)
    }
    companion object {
        @JvmStatic fun cached(context: android.content.Context, path: String?): File? {
            if (path == null) return null
            val file = File(path).canonicalFile
            return file.takeIf { it.parentFile == context.cacheDir.canonicalFile && it.name.matches(Regex("mcrf-backup-[0-9a-f-]{36}\\.enc")) && !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.isFile && it.length() <= BackupCodec.MAX_FILE }
        }
    }
}


