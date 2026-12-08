package org.mcrf.client

/** Presentation only: toggling a draft must never run installation or provisioning. */
object AndroidDeployPresentation {
    fun usesSshKey(savedMode: String?,hasKey: Boolean): Boolean = when(savedMode) {
        "key" -> true
        "password" -> false
        else -> hasKey
    }

    fun action(createConnection: Boolean) =
        if (createConnection) "Установить панель и создать подключения" else "Установить только панель"
    fun action(createConnection:Boolean,recipe:String)=when(recipe){S3BypassProfile.KIND->"Установить сервис S3 Bypass";AndroidDeployOlcDion.RECIPE->"Установить olcRTC DION на VPS";else->action(createConnection)}

    fun confirmation(createConnection: Boolean) =
        if (createConnection) "Будут установлены панель и настроены подключения с выбранными параметрами. При отмене уже выполненные изменения на VPS могут сохраниться."
        else "Будет установлена только панель. Подключения создаваться не будут. При отмене уже выполненные изменения на VPS могут сохраниться."
    fun confirmation(createConnection:Boolean,recipe:String)=if(recipe==AndroidDeployOlcDion.RECIPE)
        "Будет собран закреплённый olcRTC и запущен как отдельная ограниченная systemd-служба для указанной встречи DION. Встречу нужно создать заранее и включить гостевой доступ. Деплой ждёт подтверждения olcRTC /stats link=up, то есть входа сервера в комнату; затем профиль автоматически добавится в MCRF. Создание комнаты, изменение firewall и открытие входящих портов не выполняются. Ключ шифрования хранится в конфиге VPS с доступом только сервисной группы, а в MCRF — в зашифрованном хранилище; ссылка профиля тоже содержит этот ключ. Передачу пользовательского трафика проверит первое подключение в клиенте. Отмена не откатывает уже выполненные изменения VPS."
        else if(recipe==S3BypassProfile.KIND)
        "Будут загружены закреплённые исходники/Go и собран отдельный сервис S3 Bypass на этом VPS. Используются только введённые готовая корзина и ключи. Панель, входящий порт, аккаунт, корзина и политики хранилища не создаются. Ссылка подключения содержит ключи. Отмена не откатывает уже выполненные изменения VPS."
        else confirmation(createConnection)
}
