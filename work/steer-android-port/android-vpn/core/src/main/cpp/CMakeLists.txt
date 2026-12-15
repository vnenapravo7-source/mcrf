cmake_minimum_required(VERSION 3.22)
project(steer_vpn C)
if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()
set(CMAKE_C_STANDARD 11)
get_filename_component(STEER "${CMAKE_CURRENT_LIST_DIR}/../../../../.." ABSOLUTE)
set(TESTS "${STEER}/android-vpn/tests")
set(TUN "${STEER}/src/tunnel")
# Soong's inventory supplies the core and its include directories.
set(SOURCES)
set(INCLUDES "${CMAKE_CURRENT_LIST_DIR}" "${STEER}/src/proto/proxy" "${STEER}/src/proto/quic")
file(STRINGS "${STEER}/Android.bp" BP_LINES REGEX "^[ ]*\"src/.*[.]c\"")
foreach(LINE IN LISTS BP_LINES)
    string(REGEX MATCH "src/[^\"]+[.]c" SOURCE "${LINE}")
    if(SOURCE AND NOT SOURCE MATCHES "^src/(client|daemon)/main[.]c$")
        list(APPEND SOURCES "${STEER}/${SOURCE}")
        get_filename_component(DIR "${STEER}/${SOURCE}" DIRECTORY)
        list(APPEND INCLUDES "${DIR}")
    endif()
endforeach()
list(REMOVE_DUPLICATES SOURCES)
list(REMOVE_DUPLICATES INCLUDES)
foreach(F pxwire pxsub pxdial pxtrojan pxss pxsocks pxhttp pxvmess)
    list(APPEND SOURCES "${STEER}/src/proto/proxy/${F}.c")
endforeach()
list(APPEND SOURCES "${STEER}/src/proto/quic/quic.c" "${STEER}/src/proto/quic/qcssl.c")

enable_testing()
find_package(Threads REQUIRED)
function(host_test NAME)
    add_executable(${NAME} EXCLUDE_FROM_ALL ${ARGN})
    target_include_directories(${NAME} PRIVATE ${INCLUDES})
    target_compile_options(${NAME} PRIVATE -UNDEBUG -Wall -Wextra -ffunction-sections -fdata-sections)
    target_link_options(${NAME} PRIVATE -Wl,--gc-sections)
    target_link_libraries(${NAME} PRIVATE Threads::Threads)
    add_test(NAME ${NAME} COMMAND ${NAME})
    set_tests_properties(${NAME} PROPERTIES TIMEOUT 20)
endfunction()
host_test(ip6_packet_test ip6_packet_test.c ip6_packet.c)
host_test(host_probe_policy_test "${TESTS}/host_probe_policy_test.c")
host_test(host_route_relay_test "${TESTS}/host_route_relay_test.c" route_relay.c)
host_test(host_routing_test "${TESTS}/host_routing_test.c" hostdial.c)
host_test(host_api_test "${TESTS}/host_api_test.c" "${TUN}/tun.c" "${STEER}/src/proto/transport/trdial.c"
    "${STEER}/src/platform/platform.c" "${STEER}/src/platform/android.c" "${STEER}/src/platform/openwrt.c" "${STEER}/src/profile/profile.c")
host_test(host_tcp_test "${TESTS}/host_tcp_test.c" host_tun.c hostdial.c route_relay.c
    "${TUN}/tun.c" "${TUN}/rtx.c" "${TUN}/stack.c"
    "${STEER}/src/proto/proxy/pxsocks.c" "${STEER}/src/proto/proxy/pxwire.c"
    "${STEER}/src/proto/proxy/pxdial.c" "${STEER}/src/proto/transport/trdial.c"
    "${STEER}/src/proto/transport/trvenc.c" "${STEER}/src/proto/transport/trupgrade.c"
    "${STEER}/src/proto/tls/tls13.c" "${STEER}/src/proto/tls/h2.c"
    "${STEER}/src/proto/transport/transport.c" "${STEER}/src/platform/platform.c"
    "${STEER}/src/platform/android.c" "${STEER}/src/platform/openwrt.c" "${STEER}/src/profile/profile.c")
target_compile_definitions(host_tcp_test PRIVATE STEER_HSDL_TEST)
host_test(host_udp_stack_test "${TESTS}/host_udp_stack_test.c" host_stack.c host_tun.c route_relay.c hostdial.c
    "${TUN}/tun.c" "${TUN}/rtx.c" "${TUN}/stack.c" "${STEER}/src/lib/run.c"
    "${STEER}/src/platform/platform.c" "${STEER}/src/platform/android.c" "${STEER}/src/platform/openwrt.c"
    "${STEER}/src/profile/profile.c")
host_test(host_dualstack_flow_test "${TESTS}/host_dualstack_flow_test.c" "${TUN}/tun.c" ip6_packet.c)
host_test(host_dualstack_wire_test "${TESTS}/host_dualstack_wire_test.c"
    "${STEER}/src/proto/vless/vless_proto.c" "${STEER}/src/proto/proxy/pxwire.c")
add_custom_target(host_tests DEPENDS host_dualstack_flow_test host_dualstack_wire_test
    host_udp_stack_test ip6_packet_test host_probe_policy_test host_route_relay_test
    host_routing_test host_api_test host_tcp_test)
option(STEER_TEST_LOCAL_IO "Use local read/write test doubles for restricted hosts" OFF)
if(STEER_TEST_LOCAL_IO AND NOT ANDROID)
    foreach(T host_route_relay_test host_routing_test host_tcp_test host_udp_stack_test)
        target_sources(${T} PRIVATE "${TESTS}/local_io.c")
        target_compile_definitions(${T} PRIVATE STEER_TEST_LOCAL_IO)
        target_link_options(${T} PRIVATE -Wl,--wrap=socketpair,--wrap=getsockopt,--wrap=getsockname,--wrap=send,--wrap=recv)
    endforeach()
    target_compile_definitions(host_api_test PRIVATE STEER_TEST_LOCAL_IO)
endif()
option(STEER_HOST_ONLY "Offline wrapper tests without JNI or external libraries" OFF)
if(STEER_HOST_ONLY)
    return()
endif()
include(FetchContent)
set(wolfssl_archive "https://github.com/wolfSSL/wolfssl/archive/refs/tags/v5.9.4-stable.tar.gz")
set(ngtcp2_archive "https://github.com/ngtcp2/ngtcp2/releases/download/v1.25.0/ngtcp2-1.25.0.tar.xz")
if(DEFINED STEER_ARCHIVES)
    set(wolfssl_archive "${STEER_ARCHIVES}/v5.9.4-stable.tar.gz")
    set(ngtcp2_archive "${STEER_ARCHIVES}/ngtcp2-1.25.0.tar.xz")
    if(NOT EXISTS "${wolfssl_archive}" OR NOT EXISTS "${ngtcp2_archive}")
        message(FATAL_ERROR "Frozen native source archives missing; no network fallback")
    endif()
endif()
FetchContent_Declare(wolfssl
    URL "${wolfssl_archive}"
    URL_HASH SHA256=7256bfc89b183a75183806c7debfa203443873b0b4a562e1b80d68e01b45ac57)
FetchContent_GetProperties(wolfssl)
if(NOT wolfssl_POPULATED)
    FetchContent_Populate(wolfssl)
endif()
if(WIN32 OR CMAKE_HOST_WIN32)
    find_package(Git REQUIRED)
    get_filename_component(GIT_BIN "${GIT_EXECUTABLE}" DIRECTORY)
endif()
find_program(STEER_PATCH patch HINTS "${GIT_BIN}/../usr/bin" REQUIRED NO_CMAKE_FIND_ROOT_PATH)
FetchContent_Declare(ngtcp2
    URL "${ngtcp2_archive}"
    URL_HASH SHA256=2a34d2484ba17847a5d11965704e9dd0fac4c6d8efc75ffe1ec7de66d8c6b6fb
    PATCH_COMMAND "${STEER_PATCH}" -l -p1 -i "${STEER}/build/ngtcp2/patches/0001-brutal-congestion-control.patch"
    COMMAND "${STEER_PATCH}" -l -p1 -i "${STEER}/build/ngtcp2/patches/0002-set-cc-brutal.patch"
    COMMAND "${STEER_PATCH}" -l -p1 -i "${STEER}/build/ngtcp2/patches/0003-v1-only-version-information.patch")
FetchContent_GetProperties(ngtcp2)
if(NOT ngtcp2_POPULATED)
    FetchContent_Populate(ngtcp2)
endif()
file(GLOB NG_FILES "${ngtcp2_SOURCE_DIR}/lib/*.c")
add_library(ngtcp2_android STATIC ${NG_FILES} "${ngtcp2_SOURCE_DIR}/crypto/shared.c" "${ngtcp2_SOURCE_DIR}/crypto/wolfssl/wolfssl.c")
set(NG_INCLUDES "${STEER}/build/ngtcp2" "${STEER}/build/ngtcp2/include" "${ngtcp2_SOURCE_DIR}/lib"
    "${ngtcp2_SOURCE_DIR}/lib/includes" "${ngtcp2_SOURCE_DIR}/crypto" "${ngtcp2_SOURCE_DIR}/crypto/includes")
target_include_directories(ngtcp2_android PRIVATE ${NG_INCLUDES} "${STEER}/build/wolfssl" "${wolfssl_SOURCE_DIR}")
target_compile_definitions(ngtcp2_android PRIVATE HAVE_CONFIG_H NGTCP2_STATICLIB WOLFSSL_USER_SETTINGS)
target_compile_options(ngtcp2_android PRIVATE -O2 -ffunction-sections -fdata-sections -fvisibility=hidden)

file(STRINGS "${STEER}/build/wolfssl/Android.bp" WOLF_LINES REGEX "^[ ]*\".*[.]c\"")
foreach(LINE IN LISTS WOLF_LINES)
    string(REGEX MATCH "[^\"]+[.]c" SOURCE "${LINE}")
    list(APPEND WOLF_FILES "${wolfssl_SOURCE_DIR}/${SOURCE}")
endforeach()
add_library(steer_vpn SHARED bridge.c hostdial.c host_tun.c host_stack.c probe.c route_relay.c ${SOURCES} ${WOLF_FILES})
target_include_directories(steer_vpn PRIVATE ${INCLUDES} "${STEER}/build/wolfssl" "${wolfssl_SOURCE_DIR}" ${NG_INCLUDES})
target_compile_definitions(steer_vpn PRIVATE HAVE_CONFIG_H NGTCP2_STATICLIB WOLFSSL_USER_SETTINGS
    STEER_DEFAULT_PLATFORM=android STEER_VERSION="2.5.0")
target_compile_options(steer_vpn PRIVATE -O2 -ffunction-sections -fdata-sections -fvisibility=hidden)
target_link_options(steer_vpn PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined)
target_link_libraries(steer_vpn PRIVATE ngtcp2_android Threads::Threads dl m)
if(ANDROID)
    target_link_libraries(steer_vpn PRIVATE log)
else()
    find_package(JNI REQUIRED COMPONENTS JVM)
    target_include_directories(steer_vpn PRIVATE ${JNI_INCLUDE_DIRS})
    set_target_properties(ngtcp2_android PROPERTIES POSITION_INDEPENDENT_CODE ON)
endif()

# Only the standalone fixture provides its own trust roots.
set(PROBE_SOURCES ${SOURCES})
list(FILTER PROBE_SOURCES EXCLUDE REGEX "/roots[.]c$")
add_executable(host_probe_tls_test EXCLUDE_FROM_ALL "${TESTS}/host_probe_tls_test.c"
    probe.c ${PROBE_SOURCES} ${WOLF_FILES})
target_include_directories(host_probe_tls_test PRIVATE ${INCLUDES} "${STEER}/build/wolfssl" "${wolfssl_SOURCE_DIR}" ${NG_INCLUDES})
target_compile_definitions(host_probe_tls_test PRIVATE HAVE_CONFIG_H NGTCP2_STATICLIB WOLFSSL_USER_SETTINGS
    STEER_DEFAULT_PLATFORM=android STEER_VERSION="2.5.0")
target_compile_options(host_probe_tls_test PRIVATE -UNDEBUG -O2 -ffunction-sections -fdata-sections)
target_link_options(host_probe_tls_test PRIVATE -Wl,--gc-sections)
target_link_libraries(host_probe_tls_test PRIVATE ngtcp2_android Threads::Threads dl m)
if(ANDROID)
    target_link_libraries(host_probe_tls_test PRIVATE log)
endif()
