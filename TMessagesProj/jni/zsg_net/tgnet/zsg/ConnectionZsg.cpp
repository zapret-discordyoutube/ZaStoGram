/*
 * ZaStoGram: the methods of Connection that Telegram does not have, and the counters of the network log.
 */

#include <openssl/rand.h>
#include <stdlib.h>
#include <cstring>
#include <openssl/sha.h>
#include <algorithm>
#include <atomic>
#include "Connection.h"
#include "ConnectionsManager.h"
#include "BuffersStorage.h"
#include "FileLog.h"
#include "Timer.h"
#include "Datacenter.h"
#include "NativeByteBuffer.h"
#include "ByteArray.h"
#include "mtproxy/MtProxyHandshakeScheduler.h"
#include "mtproxy/MtProxyPhaseContract.h"
#include "mtproxy/MtProxyRetryAuthority.h"
#include "ConnectionZsg.h"

namespace NetworkDebugCounters {
std::atomic<uint64_t> partialPackets{0};
std::atomic<uint64_t> partialPacketBytes{0};

void recordPartialPacket(uint32_t readBytes) {
    NetworkDebugCounters::partialPackets.fetch_add(1, std::memory_order_relaxed);
    NetworkDebugCounters::partialPacketBytes.fetch_add(readBytes, std::memory_order_relaxed);
}

bool verboseNetworkDebugEnabled() {
    return NETWORK_DEBUG_LOGS_ENABLED;
}
}

MtProxyRequestClass mtProxyRequestClassForConnectionType(ConnectionType type) {
    switch ((int32_t) type & 0x0000ffff) {
        case ConnectionTypeGeneric:
        case ConnectionTypeTemp:
            return MtProxyRequestClass::Generic;
        case ConnectionTypeGenericMedia:
            return MtProxyRequestClass::Media;
        case ConnectionTypePush:
            return MtProxyRequestClass::Push;
        case ConnectionTypeDownload:
            return MtProxyRequestClass::Download;
        case ConnectionTypeUpload:
            return MtProxyRequestClass::Upload;
        case ConnectionTypeProxy:
            return MtProxyRequestClass::ProxyCheck;
        default:
            return MtProxyRequestClass::ProxyCheck;
    }
}

bool mtProxyDiagnosticNeedsReconnectBackoff(const char *diagnostic) {
    // The phase set is generated from Tools/mtproxy_phase_contract.py
    // (reconnect_backoff=True) into MtProxyPhaseClassification.h.
    return MtProxyPhase::needsReconnectBackoff(diagnostic);
}

MtProxyRetry::TrafficClass mtProxyTrafficClassFor(ConnectionType type) {
    // Backoff base/max per class live in mtproxy/MtProxyRetryAuthority.cpp,
    // the single owner of retry-hold computation.
    switch ((int32_t) type & 0x0000ffff) {
        case ConnectionTypeGeneric:
        case ConnectionTypeTemp:
            return MtProxyRetry::TrafficClass::Generic;
        case ConnectionTypeGenericMedia:
            return MtProxyRetry::TrafficClass::GenericMedia;
        case ConnectionTypePush:
            return MtProxyRetry::TrafficClass::Push;
        case ConnectionTypeDownload:
            return MtProxyRetry::TrafficClass::Download;
        case ConnectionTypeUpload:
            return MtProxyRetry::TrafficClass::Upload;
        default:
            return MtProxyRetry::TrafficClass::Other;
    }
}

std::string Connection::proxyConnectionStageOrigin() {
    return ((int32_t) connectionType & 0x0000ffff) == ConnectionTypeProxy ? "proxy_check" : "active_socket";
}

std::string Connection::proxyConnectionStageSocketRole() {
    switch ((int32_t) connectionType & 0x0000ffff) {
        case ConnectionTypeGeneric:
            return "control_main";
        case ConnectionTypeTemp:
            return "control_secondary";
        case ConnectionTypeGenericMedia:
        case ConnectionTypeDownload:
        case ConnectionTypeUpload:
            return "media_visible";
        case ConnectionTypePush:
            return "background_keepalive";
        case ConnectionTypeProxy:
            return "proxy_check";
        default:
            return "proxy_check";
    }
}

bool Connection::isMtProxyRouteActive() const {
    if (((int32_t) connectionType & 0x0000ffff) == ConnectionTypeProxy) {
        return hasMtProxyOverride();
    }
    const ConnectionsManager &manager = ConnectionsManager::getInstance(currentDatacenter->instanceNum);
    return !manager.proxyAddress.empty() && !manager.proxySecret.empty();
}

bool Connection::isMtProxyReconnectPacingActive() const {
    if (!isMtProxyRouteActive()) {
        return false;
    }
    // The WEB proxy reaches tgnet as a plain MTProxy on a loopback bridge into
    // the WebView carrier. Reconnect holds exist to spare a remote relay under
    // DPI; on loopback they only delay recovery, so the bridge keeps the plain
    // tgnet reconnect timer like any non-MTProxy route.
    if (((int32_t) connectionType & 0x0000ffff) == ConnectionTypeProxy) {
        return !overrideMtProxyOptions.webBridge;
    }
    return !ConnectionsManager::getInstance(currentDatacenter->instanceNum).proxyMtProxyOptions.webBridge;
}

bool Connection::canSendRequestData(const char *reason) {
    // Match tdesktop's transport boundary: MTProxy policy exists only while an
    // MTProxy route is selected. Direct tgnet keeps its original send path and
    // must never inherit proxy write gates or closing-state bookkeeping.
    if (!isMtProxyRouteActive()) {
        if (connectionState == TcpConnectionStageIdle
                || connectionState == TcpConnectionStageReconnecting
                || connectionState == TcpConnectionStageSuspended) {
            connect();
        }
        return !isDisconnected();
    }
    const char *safeReason = reason != nullptr ? reason : "unknown";
    if (connectionState == TcpConnectionStageSuspended) {
        if (LOGS_ENABLED) DEBUG_D("connection(%p, account%u, dc%u, type %d) mtproxy_startup write_gate_closed reason=%s state=%d dead_for_writes=%d", this, currentDatacenter->instanceNum, currentDatacenter->getDatacenterId(), connectionType, safeReason, (int) connectionState, isClosingOrClosedForWrites() ? 1 : 0);
        return false;
    }
    if (connectionState == TcpConnectionStageIdle || connectionState == TcpConnectionStageReconnecting) {
        connect();
    }
    if (isDisconnected() || isClosingOrClosedForWrites()) {
        if (LOGS_ENABLED) DEBUG_D("connection(%p, account%u, dc%u, type %d) mtproxy_startup write_gate_disconnected reason=%s", this, currentDatacenter->instanceNum, currentDatacenter->getDatacenterId(), connectionType, safeReason);
        return false;
    }
    return true;
}

void Connection::notifyConnectionClosedOnce(int32_t reason, const char *source) {
    if (connectionCloseNotified) {
        if (LOGS_ENABLED) DEBUG_D("connection(%p, account%u, dc%u, type %d) mtproxy_startup connection_close_ignored_already_notified source=%s reason=%d", this, currentDatacenter->instanceNum, currentDatacenter->getDatacenterId(), connectionType, source != nullptr ? source : "unknown", reason);
        return;
    }
    connectionCloseNotified = true;
    ConnectionsManager::getInstance(currentDatacenter->instanceNum).onConnectionClosed(this, reason);
}

bool Connection::hasPartialIncomingPacket() {
    return restOfTheData != nullptr || lastPacketLength != 0;
}

void Connection::onHeard() {
    pausedReconnects = 0;
    ConnectionsManager::getInstance(currentDatacenter->instanceNum).onHeard();
}

// A request sent while the network sleeps opens a connection that nothing suspends again: without an answer Telegram
// repeats it every second for as long as the process lives. A new request, a push and the return to the app do not wait
// for this timer, they connect at once.
uint32_t Connection::pausedReconnectDelay() {
    if (!ConnectionsManager::getInstance(currentDatacenter->instanceNum).isNetworkPaused()) {
        pausedReconnects = 0;
        return 0;
    }
    pausedReconnects = std::min<uint32_t>(pausedReconnects + 1, 9);
    return std::min<uint32_t>(1000u << pausedReconnects, 5 * 60 * 1000);
}
