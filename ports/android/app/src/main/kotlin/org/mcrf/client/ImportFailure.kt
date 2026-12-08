package org.mcrf.client

/** A failed return from an atomic commit is not proof that the catalogue stayed unchanged. */
internal object ImportFailure {
    fun describe(error:Exception,phase:String):String = when {
        error is ChangePreview.Stale->error.message.orEmpty()
        phase=="accepting"->"IMPORT_WRITE_UNCONFIRMED: Не удалось подтвердить запись подключений. Откройте раздел серверов и проверьте текущие данные перед повтором."
        phase=="refreshing"->"Подключения сохранены, но список не удалось перечитать. Открой раздел «Серверы» заново."
        error is IllegalArgumentException->error.message?.takeUnless {it.isBlank()||it=="Failed requirement."}
            ?: "Формат подписки, подключения или правил не поддерживается. Данные не добавлены."
        else->"Не удалось подготовить импорт. Подключения не добавлены."
    }
}
