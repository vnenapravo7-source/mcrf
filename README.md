<div align="center">

[![MCRF — VPN и прокси для Android](docs/wiki/intro0.png)](https://vnenapravo7-source.github.io/mcrf-wiki/)

[![MCRF Wiki](https://img.shields.io/badge/MCRF_Wiki-CCBCFF?style=for-the-badge&logo=readme&logoColor=171521)](https://vnenapravo7-source.github.io/mcrf-wiki/) [![Android](https://img.shields.io/badge/Android_2.1.1-88E9DB?style=for-the-badge&logo=android&logoColor=171521)](https://github.com/vnenapravo7-source/mcrf/releases/tag/android-v2.1.1)


[![Все файлы](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fraw.githubusercontent.com%2Fvnenapravo7-source%2Fmcrf%2Fmain%2F.github%2Fdownload-counts.json&query=%24.total&label=downloads%20total&color=555&style=flat-square)](https://github.com/vnenapravo7-source/mcrf/releases)
[![Android](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fraw.githubusercontent.com%2Fvnenapravo7-source%2Fmcrf%2Fmain%2F.github%2Fdownload-counts.json&query=%24.android&label=downloads%20Android&color=88E9DB&style=flat-square)](https://github.com/vnenapravo7-source/mcrf/releases)
[![Движки](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fraw.githubusercontent.com%2Fvnenapravo7-source%2Fmcrf%2Fmain%2F.github%2Fdownload-counts.json&query=%24.engines&label=downloads%20engines&color=CCBCFF&style=flat-square)](https://github.com/vnenapravo7-source/mcrf/releases/tag/android-engines-v2.0.0)

</div>

## [![MCRF Wiki](docs/wiki/intro1.png)](https://vnenapravo7-source.github.io/mcrf-wiki/)

Откройте инструкцию и попробуйте действия в интерактивном демо. Изменения в демо остаются в браузере.

| Задача | Открыть в вики |
| :--- | :--- |
| Подключиться впервые | [Первый запуск](https://vnenapravo7-source.github.io/mcrf-wiki/#home) · [Добавить подписку](https://vnenapravo7-source.github.io/mcrf-wiki/#topic-2) |
| Проверить, куда пойдёт трафик | [Схема маршрутизации](https://vnenapravo7-source.github.io/mcrf-wiki/#routes) · [Правила и расписание](https://vnenapravo7-source.github.io/mcrf-wiki/#topic-7) |
| Настроить приложение | [DNS](https://vnenapravo7-source.github.io/mcrf-wiki/#topic-8) · [Оформление](https://vnenapravo7-source.github.io/mcrf-wiki/#topic-9) |
| Установка движка не завершается | [Проверка и ручная загрузка](https://vnenapravo7-source.github.io/mcrf-wiki/#topic-80) |
| Подключиться с компьютера | [Руководство для Windows](https://vnenapravo7-source.github.io/mcrf-wiki/#topic-14) |

## ![Скачать](docs/wiki/intro2.png)

| Платформа | Версия |
| --- | --- |
| Android 10+ | [2.1.1](https://github.com/vnenapravo7-source/mcrf/releases/tag/android-v2.1.1) · [ARM64](https://github.com/vnenapravo7-source/mcrf/releases/download/android-v2.1.1/arm64-v8a-release.apk) · [ARMv7](https://github.com/vnenapravo7-source/mcrf/releases/download/android-v2.1.1/armeabi-v7a-release.apk) · [x86_64](https://github.com/vnenapravo7-source/mcrf/releases/download/android-v2.1.1/androidApp-x86_64-release.apk) · [SHA-256](https://github.com/vnenapravo7-source/mcrf/releases/download/android-v2.1.1/SHA256SUMS.txt) |
| iOS | В разработке |


Для большинства современных телефонов подходит **ARM64**; **ARMv7** — для 32-битных устройств, **x86_64** — для соответствующих Android-устройств и эмуляторов. В MCRF 2.1.1 доступны три основных движка — sing-box, Steer и Xray. [Описание релиза 2.1.1](https://github.com/vnenapravo7-source/mcrf/releases/tag/android-v2.1.1). Дополнительные движки загружаются по мере необходимости под архитектуру устройства. [Опубликованный каталог движков](https://github.com/vnenapravo7-source/mcrf/releases/tag/android-engines-v2.0.0).


### ![Движки и протоколы](docs/wiki/intro3.png)

Размеры указаны для APK ARM64 в десятичных МБ. Xray и Steer доступны для ARM64 и x86_64.

| Движок | Протоколы и назначение | Размер, МБ |
| --- | --- | --- |
| [sing-box-lx](https://github.com/Leadaxe/sing-box-lx)<br><sub>Кастомная сборка MCRF, модуль 23</sub> | VLESS / REALITY, VMess, Trojan, Shadowsocks, Hysteria / Hysteria 2<br>TUIC, AnyTLS, NaiveProxy, SSH, HTTP / HTTPS, SOCKS5, WireGuard / AmneziaWG | 30,4 |
| [Steer 0.3.3](https://github.com/splify2/steer)<br><sub>Доработанный порт MCRF, модуль 18</sub> | VLESS / REALITY, VMess, Trojan, Shadowsocks, Hysteria 2<br>HTTP / HTTPS, SOCKS4 / 4a / 5 | 10,4 |
| **Xray**<br><sub>Основной движок, модуль 9</sub> | VLESS / REALITY, XHTTP, VMess, Trojan, Shadowsocks, HTTP / SOCKS; полные профили Xray | 20,3 |
| [Компактный WireGuard / AmneziaWG](ports/android/transports/wg-backend/)<br><sub>Модуль MCRF на базе wireguard-go</sub> | WireGuard, AmneziaWG 3.0 / 3.1 | 3,5 |
| [Telegram-прокси через WebSocket](https://github.com/y0sy4/telegram-proxy)<br><sub>Сторонний, адаптирован для MCRF</sub> | SOCKS5 → WebSocket для Telegram | 4,3 |
| **Общий пакет MCRF для белых списков**<br><sub>Модуль 41: общий исполняемый модуль и транспортная библиотека</sub> | CSQTT 2.0 / 2.1.5 / 2.1.9; панель SWG 2.5.1 / 2.5.2 / 2.5.3; QWDTT | 11,1 |
| [Отдельный пакет WDTT](ports/android/transports/transport-lock.json)<br><sub>Модуль 14; остальные БС-варианты входят в общий пакет</sub> | WDTT | 7,1 |
| [OpenFlux 0.17.1](https://github.com/p1neappleXpress/OpenFlux)<br><sub>Модуль из оригинального репозитория; JS-транспорты обновляются из [OpenFluxTransports](https://github.com/p1neappleXpress/OpenFluxTransports)</sub> | Зашифрованный Session/Direct и документные транспорты; транспорт FluxFast через протокол пользовательских датаграмм | — |
| [DNSTT](ports/android/transports/dnstt/) / [VayDNS](https://github.com/net2share/vaydns) / [SlipStream](https://github.com/EndPositive/slipstream)<br><sub>Отдельные адаптированные модули</sub> | Туннели системы доменных имён; VayDNS 0.2.8; SlipStream — совместимый модуль Mygod/slipstream-rust 0.1.1 | DNSTT: 5,8<br>VayDNS: 5,7<br>SlipStream: 7,6 |
| [MasterDnsVPN](https://github.com/masterking32/MasterDnsVPN) / [SSTP](https://github.com/ttrroyy/qThroneMobile/tree/8463d3397b0a8522f92811f5c0698679ab8efc77/carriers/sstp)<br><sub>Отдельные адаптированные модули</sub> | Туннель системы доменных имён / защищённый туннель SSTP | 4,0 / 5,4 |
| [Дополнительные протоколы — установочный пакет для Android, ARM64](https://github.com/vnenapravo7-source/mcrf/releases/download/engines-2026-10-13-1/mcrf-engine-protocols-arm64-v8a-release.apk)<br><sub>Отдельный пакет MCRF</sub> | TUIC, AnyTLS, NaiveProxy, SSH | 21,1 |
| [TLScore](https://github.com/throneproj/sing-box) | VLESS, VMess, Trojan, HTTP / SOCKS и обход фильтрации TLS | 15,3 |
| [WarpScout](https://github.com/vernette/warpscout)<br><sub>Сторонний</sub> | Поиск WARP-подключений | 7,0 |


## ![Возможности](docs/wiki/intro4.png)

- **Протоколы и автономные движки:** VLESS, VMess, Trojan, Shadowsocks, Hysteria 2, WG/AWG, прокси и БС-транспорты — CSQTT, WDTT, QWDTT, OLCRTC, OpenFlux и другие. Каждый движок работает независимо.
- **Облегчённый пакет БС:** одна установка для CSQTT 2.0 / 2.1.5 / 2.1.9, SWG 2.5.1–2.5.3 и QWDTT с автоопределением поколения. Автоматическое переключение между VPN и БС. Отнесение серверов к БС по протоколу, вручную или по фрагменту названия.
- **Anubis:** включение и отключение VPN для выбранных приложений, заморозка приложений через Shizuku или встроенные инструменты MCRF.
- **Гибкая маршрутизация:** домены, IP, GeoIP/GeoSite и приложения — через VPN, напрямую или в блокировку. Отдельный DNS, готовый список российских приложений и предупреждение об их работе через VPN с настройкой в один клик. Для поддерживаемых профилей доступны отдельные серверы правил; ограничения зависят от движка и профиля.
- **Конфигурации и резервирование:** Happ, Incy, Clash/Mihomo, полные профили Xray/XPNet, современные ссылки VLESS и VMess, резервные цепочки и исключения автовыбора. Для подписки можно выбрать правила MCRF или сервера; при большом импорте — добавить профиль или пропустить.
- **VK:** Vk Teams, аккаунт или правила сервера; сохранённая сессия и выбор подключений, которым разрешено использовать аккаунт.
- **Настраиваемый интерфейс:** AMOLED, Material и другие темы, общее меню «Авто», боковая панель с масштабом 94–133% и блок управления.
- **Разрешения подписок:** User-Agent и передача HWID настраиваются отдельно для каждой подписки.
- **Android TV:** APK под архитектуру устройства, управление пультом и передача подключений с телефона по коду.
- **Контроль и диагностика:** статистика серверов, монитор нагрузки, энергосбережение, лимиты трафика, захват IP, диагностика соединения, восстановление зависшего движка и история изменений.

## ![Версия для ПК](docs/wiki/intro5.png)

[Отдельный репозиторий MCRF для Windows](https://github.com/vnenapravo7-source/mcrf-desktop).

## ![Документация](docs/wiki/intro6.png)

[Android: руководство и скриншоты](docs/ANDROID-GUIDE.md) · [Исходники](docs/DEVELOPMENT.md) · [Сообщить об ошибке](https://github.com/vnenapravo7-source/mcrf/issues)

[Исходники, лицензии и контрольные суммы](https://github.com/vnenapravo7-source/mcrf/releases/tag/android-v2.1.1) приложены к релизу приложения. APK движков находятся в [существующем каталоге движков](https://github.com/vnenapravo7-source/mcrf/releases/tag/android-engines-v2.0.0).
