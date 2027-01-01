# ZaStoGram's network code in place of Telegram's. Included at the end of ../CMakeLists.txt, which stays Telegram's.
#
# Since 13.5.0 Telegram has no sockets of its own: its Rust engine opens them, and it knows neither WSS, Naive, WARP nor
# our MTProxy. tgnet/ here is the last C++ network code (13.4.6) with everything of ours; Telegram's jni/tgnet and
# jni/zsg_net/TgNetWrapper.cpp stay in the tree untouched and are not compiled. Tools/source_overlay.txt tells when they change.

# mtproxy_core: self-contained MTProxy/FakeTLS policy engine (see mtproxy/README.md).
# Depends only on BoringSSL; PUBLIC-exports jni/ so consumers include it as
# "mtproxy/MtProxyX.h". Java/socket layers link against this, never vice versa.
add_library(mtproxy_core STATIC
        mtproxy/MtProxyAdaptivePolicy.cpp
        mtproxy/MtProxyClientHelloPolicy.cpp
        mtproxy/MtProxyDataPathShaper.cpp
        mtproxy/MtProxyEndpointRecorder.cpp
        mtproxy/MtProxyEndpointPolicy.cpp
        mtproxy/MtProxyFailureEvidence.cpp
        mtproxy/MtProxyHandshakePlan.cpp
        mtproxy/MtProxyHandshakeScheduler.cpp
        mtproxy/MtProxyProbeCoordinator.cpp
        mtproxy/MtProxyProbeLease.cpp
        mtproxy/MtProxyRecoveryPolicy.cpp
        mtproxy/MtProxyRetryAuthority.cpp
        mtproxy/MtProxySecretDomain.cpp
        mtproxy/MtProxySocketPublisher.cpp
        mtproxy/MtProxyServerFlightParser.cpp
        mtproxy/MtProxyStartupTimeline.cpp
        mtproxy/MtProxyTerminalDiagnostic.cpp)
target_compile_options(mtproxy_core PRIVATE
        -Wall -frtti -finline-functions -ffast-math -Oz)
set_target_properties(mtproxy_core PROPERTIES
        ANDROID_ARM_MODE arm)
target_compile_definitions(mtproxy_core PUBLIC
        HAVE_PTHREAD)
target_include_directories(mtproxy_core PUBLIC
        third_party/boringssl/include
        ${CMAKE_CURRENT_SOURCE_DIR})
target_link_libraries(mtproxy_core
        ssl
        crypto)


set_property(TARGET tgnet PROPERTY SOURCES "")
target_sources(tgnet PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/openssl/aes_ige.c
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/ApiScheme.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/BuffersStorage.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/ByteArray.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/ByteStream.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/Connection.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/ConnectionSession.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/ConnectionsManager.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/TLSHello.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/zsg/ConnectionSocket.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/zsg/ConnectionSocketZsg.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/zsg/ConnectionsManagerZsg.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/zsg/ConnectionZsg.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/ConnectionSocketStateMachine.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/wss/WssSocket.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/wss/WssPool.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/pathtest/PathTestProbe.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/pathtest/PathTestJni.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/Datacenter.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/EventObject.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/zsg/FileLog.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/MTProtoScheme.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/NativeByteBuffer.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/Request.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/Timer.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/TLObject.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/ProxyCheckInfo.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/Handshake.cpp
        ${CMAKE_CURRENT_LIST_DIR}/tgnet/Config.cpp)
target_include_directories(tgnet BEFORE PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}
        ${CMAKE_CURRENT_LIST_DIR}/tgnet)
target_include_directories(tgnet PRIVATE
        voip/webrtc)

# Naive transport (fork-only module, see zsg_naive/README.md)
include(zsg_naive/zsg_naive.cmake)

target_link_libraries(tgnet
        mtproxy_core
        zsg_naive_socket
        ssl
        crypto)

get_target_property(ZSG_NATIVE_SOURCES ${NATIVE_LIB} SOURCES)
list(FIND ZSG_NATIVE_SOURCES TgNetWrapper.cpp ZSG_WRAPPER_INDEX)
if(ZSG_WRAPPER_INDEX EQUAL -1)
    message(FATAL_ERROR "zsg_net: TgNetWrapper.cpp is not a source of ${NATIVE_LIB} any more")
endif()
list(REMOVE_ITEM ZSG_NATIVE_SOURCES TgNetWrapper.cpp)
set_property(TARGET ${NATIVE_LIB} PROPERTY SOURCES ${ZSG_NATIVE_SOURCES} ${CMAKE_CURRENT_LIST_DIR}/TgNetWrapper.cpp)
