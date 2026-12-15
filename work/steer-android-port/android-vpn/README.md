# Steer 2.5.0 в Android VPN

В [UPSTREAM_BASE.json](../UPSTREAM_BASE.json) зафиксированы тег, коммит и дерево Steer. Каталоги `src`, `tests`, `build` и файлы `Android.bp`, `LICENSE` уровнем выше скопированы из `git archive v2.5.0`. Запуск `python3 verify_upstream.py` из этого каталога проверяет имена и содержимое всех 1103 файлов. Android-код MCRF хранится отдельно в `android-vpn`.

## Сборка из корня MCRF

Нужны локальный образ `esl-android-build:latest` с JDK 17, Android SDK и sdkmanager, а также доступ к репозиториям зависимостей. Образ устанавливает NDK 27.2.12479018, CMake 3.22.1, Build Tools 36.0.0 и Gradle 9.1.0 для AGP 9.0.1. Платформа компиляции — Android 34, минимальная версия API — 29.

```bash
docker build --network host -t mcrf-steer:2.5.0 work/steer-android-port/android-vpn/docker
docker run --rm --network host \
  -v "$PWD/work/steer-android-port:/port" \
  -v steer-gradle:/root/.gradle -v steer-android:/root/.android \
  mcrf-steer:2.5.0
```

Сценарий запускает тесты Linux, отдельно собирает обе библиотеки через CMake, затем запускает `:module-apk:assembleDebug` и проверяет подпись, ABI, JNI и ресурсы APK. Архивы wolfSSL и ngtcp2 проверяются по SHA-256. Три патча из `build/ngtcp2` применяются только к распакованной зависимости ngtcp2 в каталоге сборки.

Пути внутри `work/steer-android-port/android-vpn/`

- `build/steer/arm64-v8a/libsteer_vpn.so`
- `build/steer/x86_64/libsteer_vpn.so`
- `module-apk/build/outputs/apk/debug/module-apk-debug.apk`

Отладочный APK версии `2.5.0-module-dev.19` подписывается отладочным ключом из тома `steer-android`. Загрузчик MCRF требует одинаковую подпись приложения и модуля. Для проверки на устройстве соберите отладочное приложение тем же ключом. Выпуск с подписью владельца выполняется отдельно.

Для Windows нужны PowerShell 7, Python 3, JDK 17, Git for Windows и те же пакеты SDK. Задайте `ANDROID_HOME` и выберите короткий путь для промежуточных каталогов. Из корня MCRF выполните

```powershell
$dir = 'ports/android/primary-cores/steer'
$line = & "$dir/Prepare-Source.ps1" -BuildRoot $env:TEMP | Select-Object -Last 1
$stage = $line -replace '^P3_STEER_SOURCE=', ''
& "$dir/Build-Native.ps1" -PreparedSource $stage
& "$dir/Complete-Package.ps1" -NativeStage "$stage/native"
```

При наличии заранее загруженных архивов передайте в `Prepare-Source.ps1` параметр `-CodecArchives` с каталогом файлов `v5.9.4-stable.tar.gz` и `ngtcp2-1.25.0.tar.xz`. Готовый APK появится в `$stage/native`. Старые сборки AAR и закрытые ключи для этих команд не нужны.

## Тесты на Linux без SDK

Из `android-vpn` выполните

```bash
cmake -S core/src/main/cpp -B build/host -DSTEER_HOST_ONLY=ON
cmake --build build/host --target host_tests -j4
ctest --test-dir build/host --output-on-failure
```

В песочнице, где доступны только `socketpair`, `read` и `write`, можно добавить `-DSTEER_TEST_LOCAL_IO=ON` при конфигурации. Это тестовый режим с заменой части системных вызовов. Он пропускает проверку TCP/UDP на loopback и не проверяет реальный `shutdown`. В библиотеке и в Docker эти замены отключены.

## Как обрабатывается трафик

- В VpnService нет nft redirect и SO_ORIGINAL_DST, которые Steer использует для TCP. Единственный читатель TUN в `host_tun.c` завершает TCP на локальном участке между ядром Android и обвязкой. Он использует разбор IP, формирование IPv4/IPv6-пакетов и буфер повторной передачи из Steer. Для каждого соединения отдельная пара AF_UNIX SOCK_STREAM связывает его с `steer_route_relay` и выбранным дайлером. Дополнительный локальный сервер для этого не нужен.
- `host_stack.c` передаёт остальные пакеты в `stack_run_fd` через AF_UNIX SOCK_DGRAM. Границы пакетов сохраняются. Апстрим дублирует этот дескриптор без настройки устройства TUN. Тест `host_udp_stack_test` проверяет пересылку UDP в обе стороны и ответ ICMP при отказе фильтра.
- `bridge.c` и `hostdial.c` подключают Java FlowRouter, управляемый DNS и проверку владельца потока. Подготовка внешних сокетов проходит через `transport_set_socket_prepare` и `qc_set_socket_prepare`. При отказе защиты соединение отклоняется. IPv6 требует полного захвата и поддержки в маршрутизаторе. Иначе план задаёт `block_for_captured_apps`.
- Счётчики относятся к полезной нагрузке у TUN. TCP-повторы не учитываются повторно. Для UDP передача в стек учитывается до его решения о фильтрации. Эти числа не подтверждают доставку узлу.

## Ограничения

Локальный TCP рассчитан на упорядоченный поток от ядра Android. Лимит составляет 128 соединений, окно — 32 КиБ, тайм-аут простоя — 5 минут. Пакеты с пропуском требуют повторной передачи. Фрагментированный TCP не поддерживается. После FIN клиента обвязка дочитывает ответ, но общий API дайлеров не передаёт отдельный half-close удалённому серверу. После остановки хост завершает изолированный процесс, поскольку у `stack_run_fd` нет API остановки.

Используются штатные TLS, REALITY и SOCKS5 Steer. Удалены uTLS49, его сжатие сертификатов и частные расширения SOCKS UDP. Профили Hysteria 2 отклоняются при проверке, поскольку их дайлер требует интеграции с циклом событий Steer. HTTP(S) и SOCKS4 как исходящие VPN-узлы без UDP недоступны. Локальный прокси MCRF в режиме VPN требует авторизации. Модуль не объявляет отдельную проверку задержки, роль промежуточного узла в цепочке и режим «Изоляция VPN от приложений». Если включена обязательная изоляция, MCRF отклоняет запуск. На устройстве следует проверить подключение, DNS, правила приложений, отказ защиты сокета, остановку и повторный запуск с новым процессом.
