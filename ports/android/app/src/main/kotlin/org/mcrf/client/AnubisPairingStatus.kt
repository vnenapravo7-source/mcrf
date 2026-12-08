package org.mcrf.client

/** Fixed UI messages and stage identifiers; never include pairing codes, nonces or shell commands. */
internal enum class AnubisPairingStage(val progress:String,val failure:String){
    PAIRING("Проверяем код Android. Подождите…","Не удалось проверить код Android. Проверьте порт сопряжения и оставьте окно с кодом открытым в разделённом экране."),
    CONNECTING("Подключаем ADB. Подождите…","Не удалось подключиться к ADB. Проверьте порт подключения; это другой порт, не порт сопряжения."),
    HELPER("ADB подключён. Запускаем Anubis…","ADB подключён, но Anubis не запустился. Повторите запуск без нового кода.")
}
internal class AnubisPairingFailure(val stage:AnubisPairingStage,cause:Throwable):java.io.IOException("ANUBIS_${stage.name}",cause)
