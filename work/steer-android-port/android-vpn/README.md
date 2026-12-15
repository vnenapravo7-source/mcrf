# Steer 2.5.1 в Android VPN

В [UPSTREAM_BASE.json](../UPSTREAM_BASE.json) зафиксированы тег, коммит и дерево Steer. Каталоги `src`, `tests`, `build` и файлы `Android.bp`, `LICENSE` уровнем выше скопированы из `git archive v2.5.1`. Запуск `python3 verify_upstream.py` из этого каталога проверяет имена и содержимое всех 1104 файлов. Android-код MCRF хранится отдельно в `android-vpn`.

## Сборка из корня MCRF

Нужны локальный образ `esl-android-build:latest` с JDK 17, Android SDK и sdkmanager, а также доступ к репозиториям зависимостей. Образ устанавливает NDK 27.2.12479018, CMake 3.22.1, Build Tools 36.0.0 и Gradle 9.1.0 для AGP 9.0.1. Платформа компиляции — Android 34, минимальная версия API — 29.

```bash
docker build --network host -t mcrf-steer:2.5.1 work/steer-android-port/android-vpn/docker
docker run --rm --network host \
  -v "$PWD/work/steer-android-port:/port" \
  -v steer-gradle:/root/.gradle -v steer-android:/root/.android \
  mcrf-steer:2.5.1
```

Сценарий запускает тесты Linux, отдельно собирает обе библиотеки через CMake, затем запускает `:module-apk:assembleDebug` и проверяет подпись, ABI, JNI и ресурсы APK. Архивы wolfSSL и ngtcp2 проверяются по SHA-256. Три патча из `build/ngtcp2` применяются только к распакованной зависимости ngtcp2 в каталоге сборки.

Пути внутри `work/steer-android-port/android-vpn/`

- `build/steer/arm64-v8a/libsteer_vpn.so`
- `build/steer/x86_64/libsteer_vpn.so`
- `module-apk/build/outputs/apk/debug/module-apk-debug.apk`

Отладочный APK версии `2.5.1-module-dev.20` подписывается отладочным ключом из тома `steer-android`. Загрузчик MCRF требует одинаковую подпись приложения и модуля. Для проверки на устройстве соберите отладочное приложение тем же ключом. Выпуск с подписью владельца выполняется отдельно.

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

В набор входят тесты Steer `hosttcpmatch` (IPv4/IPv6, SACK, потери, FIN/RST, фильтр и смена узла), `hy2match` (ссылки и формат сообщений), `hy2connmatch` (цикл Hysteria 2 с имитацией QUIC). Тест MCRF `host_inloop_test` запускает настоящий стек с эхо-дайлером и проверяет маршрутизацию, локальный DNS, счётчики и остановку потоков.

Для проверки JNI на Linux нужны JDK и оба архива зависимостей. Если они уже загружены сценарием Docker, из `android-vpn` выполните

```bash
cmake -S core/src/main/cpp -B build/jni -DSTEER_ARCHIVES="$PWD/build/steer/archives"
cmake --build build/jni --target steer_vpn -j4
javac --release 17 -d build/jni core/src/main/java/org/steer/core/SteerCore.java tests/HostJniTest.java
java -ea -Djava.library.path=build/jni -cp build/jni HostJniTest
```

## Как обрабатывается трафик

- `bridge.c` передаёт дескриптор из Android VpnService прямо в `stack_run_fd`. Ядро дублирует его и принимает TCP и UDP по IPv4 и IPv6. Исходный дескриптор остаётся у хоста. Флаг `O_NONBLOCK` общий для обеих копий.
- `stack_set_flow_filter` проверяет новые потоки. `hostdial.c` передаёт исходные адреса, порты и протокол маршрутизатору Java. Если действует правило по приложению, решение по UID принимается до подключения. IPv6 требует полного захвата и поддержки в маршрутизаторе.
- Для Hysteria 2 подходят ссылки `hy2://` и `hysteria2://`. Дайлер `DC_INLOOP` ведёт QUIC в цикле рабочего потока Steer. В этом режиме локальный DNS и прямые соединения используют неблокирующие сокеты в том же цикле. Внешние сокеты проходят защиту Android до подключения, включая сокеты QUIC.
- Управляемый DNS MCRF выдаёт адреса из `10.90.0.0/16`. Этот диапазон зарезервирован внутри VPN. Прежний пул `198.19.0.0/16` пересекался с `198.18.0.0/15`, где Steer ищет запись в своём снимке fake-IP ещё до фильтрации TCP. Отдельный пул сохраняет адрес, который нужен Android для поиска владельца сокета.
- Счётчики TX и RX отражают полезную нагрузку, принятую дайлером и переданную обратно стеку. Повторные TCP-пакеты и служебное обрамление UDP не учитываются. Счётчик блокировок отражает отклонённые попытки, включая повторные SYN.
- При остановке фильтр закрывает приём новых потоков, а `stack_nodes_changed` помечает активные сессии для сброса через `stale`. Окончание работы подтверждает хост после завершения изолированного процесса. Следующий запуск требует нового процесса.

## DNS и ограничения

HTTP CONNECT, HTTPS и SOCKS4/4a передают только TCP. Приложения могут обращаться к локальному DNS по UDP и TCP на порту 53. Для общего DNS и правил DNS через эти прокси выбирайте DoH или DoT. При выборе UDP через прокси модуль возвращает `VPN_UDP_REQUIRED` до создания VPN. Обычный UDP-резолвер переходит на TCP только после усечённого ответа. Явное правило DNS с маршрутом `direct` может пользоваться UDP. Модуль сам не меняет маршрут. SOCKS4 поддерживает только назначения IPv4.

Hysteria 2 доступна в режиме VPN. Самостоятельная HTTPS-проба и отдельный сервер маршрутов используют блокирующий интерфейс без цикла Steer и для Hysteria 2 недоступны. Локальный прокси MCRF внутри VPN требует авторизации. Обязательная «Изоляция VPN от приложений» по-прежнему несовместима с этим модулем.

## Проверка сборки и устройства

1. В выводе `docker/build.sh` проверьте обе проверки 1104 файлов, все тесты CTest без `STEER_TEST_LOCAL_IO`, сборку обеих ABI, подпись, JNI и ресурсы APK версии `2.5.1-module-dev.20`.
2. В приложении с той же подписью проверьте Hysteria 2 и один обычный TCP-дайлер, например VLESS. Проверьте передачу TCP и UDP по IPv4 и IPv6, загрузку большого файла, DNS по UDP/TCP на порту 53, DoH и DoT.
3. Проверьте правила `proxy`, `direct` и `block` по домену и приложению, отказ защиты сокета, рост счётчиков и повторный запуск после остановки. Для HTTP(S) и SOCKS4 проверьте успешный запуск с DoH/DoT и отказ с UDP DNS через прокси.
