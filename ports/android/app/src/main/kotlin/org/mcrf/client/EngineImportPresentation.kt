package org.mcrf.client

import android.app.Activity
import android.content.pm.PackageInstaller

/** Short copy shared by the native installer dialog and its review preview. */
object EngineImportPresentation {
    fun summary(names:List<String>,total:String,current:String?,received:String?=null):String = buildString {
        append(names.distinct().joinToString(" · "));append("\n");append(total)
        if(names.distinct().size>1&&current!=null)append("\nСейчас: $current")
        append(if(received!=null)"\nЗагружено: $received"else"\nУстановку подтвердите в Android.")
    }
    fun unifiedBs(total: String, savings: String?, hasLegacy: Boolean, received: String? = null): String =
        buildString {
            append("CSQTT и QWDTT теперь в одном движке.")
            append(if (received != null) "\nЗагружено: $received из $total"
                else if (savings != null) "\nПосле удаления старых APK освободится $savings."
                else "\nРазмер загрузки: $total.")
            append(if (hasLegacy) "\nПодтвердите окна Android: установку и каждое удаление."
                else "\nПодтвердите установку в окне Android.")
        }

    fun button(moduleOnly:Boolean)=if(moduleOnly)"Скачать и установить"else"Скачать и добавить"

    // ACTION_INSTALL_PACKAGE returns a terminal Activity result. Only RESULT_OK
    // can still be awaiting PackageManager visibility and exact APK verification.
    internal fun terminalResult(activity: Int, legacy: Int? = null, session: Int? = null, verification: Int? = null): Int = when {
        legacy != null || sessionFailure(session) || verification != null -> Activity.RESULT_FIRST_USER
        activity == Activity.RESULT_OK || activity == Activity.RESULT_CANCELED -> activity
        else -> Activity.RESULT_FIRST_USER
    }

    internal fun androidResult(request:Int, activity:Int, legacy:Int?, session:Int?, verification:Int?):String {
        val summary=when {
            legacy!=null||sessionFailure(session)||verification!=null->"Ошибка установки"
            activity==Activity.RESULT_OK->"Android вернул успех; проверяем установленный APK"
            activity==Activity.RESULT_CANCELED->"Android вернул отмену"
            activity==Activity.RESULT_FIRST_USER->"Ошибка установки"
            else->"Неизвестный результат Android"
        }
        val explanation=when {
            summary=="Ошибка установки" -> rejected(legacy,session,verification)
            activity!=Activity.RESULT_OK -> "Android не передал код причины APK."
            else -> null
        }
        return listOfNotNull(
            summary, explanation, "запрос=$request", "ActivityResult=$activity",
            "INSTALL_RESULT=${legacy ?: "нет"}", "PackageInstaller.STATUS=${session ?: "нет"}",
            "DeveloperVerification=${verification ?: "нет"}"
        ).joinToString(" · ")
    }

    internal fun sessionFailure(status:Int?):Boolean =
        status!=null && status in PackageInstaller.STATUS_FAILURE..PackageInstaller.STATUS_FAILURE_TIMEOUT

    /** Some OEM installers send only the symbolic reason. Keep the code and
     * discard raw status text, which can contain local paths or package details. */
    internal fun legacyStatusMessage(message:String?):Int? {
        val prefix=message?.take(120)?.trimStart()?:return null
        val name=prefix.substringBefore(':').substringBefore(' ')
        return when(name) {
            "INSTALL_FAILED_INVALID_APK" -> -2
            "INSTALL_FAILED_INSUFFICIENT_STORAGE" -> -4
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE" -> -7
            "INSTALL_FAILED_OLDER_SDK" -> -12
            "INSTALL_FAILED_TEST_ONLY" -> -15
            "INSTALL_FAILED_VERIFICATION_TIMEOUT" -> -21
            "INSTALL_FAILED_VERIFICATION_FAILURE" -> -22
            "INSTALL_FAILED_VERSION_DOWNGRADE" -> -25
            "INSTALL_FAILED_USER_RESTRICTED" -> -111
            "INSTALL_FAILED_NO_MATCHING_ABIS" -> -113
            "INSTALL_FAILED_ABORTED" -> -115
            "INSTALL_FAILED_BAD_SIGNATURE" -> -118
            else -> null
        }
    }

    internal fun rejected(status: Int?, session: Int? = null, verification: Int? = null): String =
        verificationReason(verification) ?: legacyReason(status) ?: sessionReason(session)
        ?: "Android отклонил установку APK движка. Подробная причина не передана. Откройте системное сообщение при повторной попытке."

    private fun verificationReason(reason:Int?):String? = when(reason) {
        PackageInstaller.DEVELOPER_VERIFICATION_FAILED_REASON_NETWORK_UNAVAILABLE ->
            "Android не смог проверить разработчика APK из-за отсутствия сети."
        PackageInstaller.DEVELOPER_VERIFICATION_FAILED_REASON_DEVELOPER_BLOCKED ->
            "Служба проверки Android не смогла подтвердить разработчика APK."
        PackageInstaller.DEVELOPER_VERIFICATION_FAILED_REASON_UNKNOWN ->
            "Проверка разработчика APK не завершилась. Android не уточнил причину."
        else -> null
    }

    private fun legacyReason(status:Int?):String? = when(status) {
        -1, -5 -> "На устройстве уже есть пакет, с которым конфликтует этот APK."
        -2, -100 -> "Android не распознал скачанный файл как пригодный к установке APK."
        -3 -> "Android не смог прочитать APK по переданному адресу."
        -23 -> "Android обнаружил, что переданный пакет изменился во время установки."
        -22 -> "Android не разрешил установку после проверки безопасности (код −22). По этому коду конкретная причина не передана. Точное объяснение может быть в окне Android."
        -7 -> "Установленный модуль подписан другим ключом (код −7). Проверьте, откуда он был установлен."
        -4 -> "Android не хватает свободной памяти для установки. Освободите место и повторите."
        -9 -> "На устройстве отсутствует системная библиотека, нужная APK."
        -12 -> "Этому APK движка требуется более новая версия Android."
        -14 -> "Версия Android на устройстве выше максимальной версии, указанной в APK."
        -15 -> "Android распознал APK как тестовый и запретил обычную установку."
        -16, -113 -> "Архитектура APK движка не поддерживается этим устройством."
        -17 -> "На устройстве нет системной функции, которую требует APK."
        -18, -19, -20 -> "Android не смог использовать выбранное хранилище для установки."
        -21 -> "Android не успел завершить проверку безопасности APK. Проверьте подключение к сети и повторите."
        -25 -> "Android уже использует более новую версию этого движка."
        -121 -> "Установленная версия отличается от той, которую Android ожидал заменить."
        -26 -> "Android не разрешает понизить модель разрешений установленного модуля."
        -28 -> "Не хватает одной из обязательных частей APK."
        -101, -105, -106, -107, -108, -109 -> "Android не смог разобрать манифест APK."
        -103, -104, -118 -> "Android обнаружил проблему с подписью APK."
        -110 -> "Внутренняя ошибка установщика Android. Подробная причина не передана."
        -111 -> "В этом профиле Android ограничена установка приложений. Проверьте настройки профиля или обратитесь к администратору устройства."
        -112, -13 -> "APK конфликтует с разрешением или компонентом другого установленного приложения."
        -115 -> "Android прервал установку. Кто её прервал, система не сообщила."
        -119 -> "В Android уже выполняется другая отложенная установка."
        -124 -> "Android требует, чтобы таблица ресурсов APK была без сжатия и правильно выровнена."
        -126, -127 -> "Android отклонил группу разрешений, объявленную в APK."
        -128 -> "Установщик Android не смог активировать пакет."
        -130 -> "Android не принял сертификат общей библиотеки, указанной в APK."
        -131 -> "APK не содержит нативные библиотеки для всех архитектур, которые Android требует от этого пакета."
        else -> null
    }

    private fun sessionReason(status:Int?):String? = when(status) {
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android заблокировал установку проверкой безопасности или политикой устройства. Точная причина не передана."
        PackageInstaller.STATUS_FAILURE_ABORTED -> "Android прервал установку. Кто её прервал, система не сообщила."
        PackageInstaller.STATUS_FAILURE_INVALID -> "Android не принял структуру или подпись APK."
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "APK конфликтует с уже установленным приложением. Точный конфликт не передан."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Android не смог использовать хранилище для установки."
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "APK несовместим с устройством или версией Android."
        PackageInstaller.STATUS_FAILURE_TIMEOUT -> "Установка не завершилась за отведённое Android время."
        else -> null
    }
}
