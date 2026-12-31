/*
 * ZaStoGram: the methods of ConnectionsManager that Telegram does not have. The ones it has stay in
 * tgnet/ConnectionsManager.cpp and call these.
 */

#include <cassert>
#include <cstdlib>
#include <sys/eventfd.h>
#include <unistd.h>
#include <chrono>
#include <algorithm>
#include <fcntl.h>
#include <memory.h>
#include <cstring>
#include <openssl/rand.h>
#include <zlib.h>
#include <memory>
#include <string>
#include <cinttypes>
#include <map>
#include <mutex>
#include "ConnectionsManager.h"
#include "EngineHost.h"
#include "DownloadRequestBudget.h"
#include "FileLog.h"
#include "EventObject.h"
#include "MTProtoScheme.h"
#include "ApiScheme.h"
#include "NativeByteBuffer.h"
#include "Connection.h"
#include "Datacenter.h"
#include "Request.h"
#include "BuffersStorage.h"
#include "ByteArray.h"
#include "Config.h"
#include "ProxyCheckInfo.h"
#include "Handshake.h"
#include "mtproxy/MtProxyProbeCoordinator.h"
#include "wss/WssPool.h"
#include "../../zsg_naive/WarpEntry.h"
#include "ConnectionsManagerZsg.h"

namespace {

struct UnmappedConstructorDebugStats {
    int64_t lastLogTime = 0;
    int64_t lastSummaryTime = 0;
    uint32_t count = 0;
};

std::map<uint32_t, UnmappedConstructorDebugStats> unmappedConstructorStats;
// Every account has its own network thread and all of them log into this one map.
std::mutex unmappedConstructorStatsMutex;

static int64_t tlDebugMonotonicMillis() {
    struct timespec timeSpec;
    clock_gettime(CLOCK_BOOTTIME, &timeSpec);
    return (int64_t) timeSpec.tv_sec * 1000 + (int64_t) timeSpec.tv_nsec / 1000000;
}

}

void logTlDebugUnmappedConstructor(uint32_t constructor, const char *context) {
    if (!LOGS_ENABLED) {
        return;
    }
    int64_t now = tlDebugMonotonicMillis();
    std::lock_guard<std::mutex> lock(unmappedConstructorStatsMutex);
    UnmappedConstructorDebugStats &stats = unmappedConstructorStats[constructor];
    stats.count++;
    if (stats.lastLogTime == 0 || now - stats.lastLogTime >= TL_UNMAPPED_CONSTRUCTOR_LOG_INTERVAL_MS) {
        stats.lastLogTime = now;
        DEBUG_D("tl_debug_unmapped_constructor constructor=0x%x context=%s action=ignored", constructor, context != nullptr ? context : "unknown");
    }
    if (stats.lastSummaryTime == 0) {
        stats.lastSummaryTime = now;
        return;
    }
    if (now - stats.lastSummaryTime >= TL_UNMAPPED_SUMMARY_INTERVAL_MS) {
        DEBUG_D("tl_debug_unmapped_summary constructor=0x%x count=%u", constructor, stats.count);
        stats.lastSummaryTime = now;
        stats.count = 0;
    }
}

const char *proxyCheckStateName(ProxyCheckState state) {
    switch (state) {
        case ProxyCheckState::Queued:
            return "queued";
        case ProxyCheckState::Connecting:
            return "connecting";
        case ProxyCheckState::PingSent:
            return "ping_sent";
        case ProxyCheckState::Finished:
            return "finished";
    }
    return "unknown";
}

const char *proxyCheckDiagnosticForClose(ProxyCheckInfo *proxyCheckInfo, Connection *connection) {
    if (proxyCheckInfo == nullptr || proxyCheckInfo->connectionToken == 0 || connection == nullptr) {
        return "tcp_not_connected";
    }
    const char *diagnostic = connection->getProxyCheckDiagnostic();
    if (diagnostic == nullptr || diagnostic[0] == '\0' || strcmp(diagnostic, "tcp_not_connected") == 0) {
        return "tcp_connected_no_pong";
    }
    return diagnostic;
}

std::unique_ptr<tgnet::wss::Socket> ConnectionsManager::takePooledWssSocket(const tgnet::wss::Route &route) {
    return wssPool->take(route, getCurrentTimeMonotonicMillis());
}

void ConnectionsManager::scheduleNextProxyCheck() {
    if (proxyCheckQueue.empty()) {
        return;
    }
    ProxyCheckInfo *proxyCheckInfo = proxyCheckQueue[0].release();
    proxyCheckQueue.erase(proxyCheckQueue.begin());
    proxyCheckInfo->state = ProxyCheckState::Queued;
    if (LOGS_ENABLED) DEBUG_D("proxy_check_next queued=%d", (int32_t) proxyCheckQueue.size());
    scheduleCheckProxyInternal(proxyCheckInfo);
}

void ConnectionsManager::failProxyCheckStart(ProxyCheckInfo *proxyCheckInfo, const char *reason) {
    if (proxyCheckInfo == nullptr) {
        return;
    }
    proxyCheckInfo->finished = true;
    proxyCheckInfo->state = ProxyCheckState::Finished;

    auto callback = proxyCheckInfo->onRequestTime;
#ifdef ANDROID
    jobject requestTimeRef = proxyCheckInfo->ptr1;
    proxyCheckInfo->ptr1 = nullptr;
#endif

    if (LOGS_ENABLED) DEBUG_D(
        "proxy_check_start_failed reason=%s ping_id=%" PRId64 " address=%s:%u state=%s queued=%d",
        reason,
        proxyCheckInfo->pingId,
        proxyCheckInfo->address.c_str(),
        (uint32_t) proxyCheckInfo->port,
        proxyCheckStateName(proxyCheckInfo->state),
        (int32_t) proxyCheckQueue.size());
    scheduleNextProxyCheck();
    if (callback) {
        callback(-1, "start_failed");
    }
#ifdef ANDROID
    if (requestTimeRef != nullptr) {
        DEBUG_DELREF("tgnet (2) request ptr1");
        jniEnv[instanceNum]->DeleteGlobalRef(requestTimeRef);
    }
#endif
    delete proxyCheckInfo;
}

bool ConnectionsManager::isProxyCheckRequestActive(int32_t requestToken) {
    if (requestToken == 0) {
        return false;
    }
    for (auto &proxyActiveCheck : proxyActiveChecks) {
        ProxyCheckInfo *proxyCheckInfo = proxyActiveCheck.get();
        if (!proxyCheckInfo->finished && proxyCheckInfo->requestToken == requestToken) {
            return true;
        }
    }
    return false;
}

bool ConnectionsManager::eraseProxyCheckRequest(int32_t requestToken, int64_t *requestTime) {
    if (requestTime != nullptr) {
        *requestTime = -1;
    }
    for (auto iter = runningRequests.begin(); iter != runningRequests.end(); iter++) {
        Request *request = iter->get();
        if (request->requestToken == requestToken && (request->connectionType & 0x0000ffff) == ConnectionTypeProxy) {
            if (requestTime != nullptr && request->startTimeMillis > 0) {
                *requestTime = llabs(getCurrentTimeMonotonicMillis() - request->startTimeMillis);
            }
            request->completed = true;
            if (LOGS_ENABLED) DEBUG_D("proxy_check_request_erase source=running token=%d message_id=0x%" PRIx64, request->requestToken, request->messageId);
            runningRequests.erase(iter);
            return true;
        }
    }
    for (auto iter = requestsQueue.begin(); iter != requestsQueue.end(); iter++) {
        Request *request = iter->get();
        if (request->requestToken == requestToken && (request->connectionType & 0x0000ffff) == ConnectionTypeProxy) {
            request->completed = true;
            if (LOGS_ENABLED) DEBUG_D("proxy_check_request_erase source=queued token=%d message_id=0x%" PRIx64, request->requestToken, request->messageId);
            requestsQueue.erase(iter);
            return true;
        }
    }
    return false;
}

void ConnectionsManager::finishProxyCheck(std::vector<std::unique_ptr<ProxyCheckInfo>>::iterator iter, int64_t time, const char *reason, const char *diagnostic, Connection *connection, bool notifyCallback) {
    ProxyCheckInfo *proxyCheckInfo = iter->get();
    if (proxyCheckInfo->finished) {
        if (LOGS_ENABLED) DEBUG_D("proxy_check_finish duplicate reason=%s ping_id=%" PRId64 " state=%s", reason, proxyCheckInfo->pingId, proxyCheckStateName(proxyCheckInfo->state));
        return;
    }
    proxyCheckInfo->finished = true;
    proxyCheckInfo->state = ProxyCheckState::Finished;

    int64_t requestTime = -1;
    bool requestFound = eraseProxyCheckRequest(proxyCheckInfo->requestToken, time >= 0 ? &requestTime : nullptr);
    if (time >= 0) {
        if (requestTime >= 0) {
            time = requestTime;
        } else if (proxyCheckInfo->startedAtMillis > 0) {
            time = llabs(getCurrentTimeMonotonicMillis() - proxyCheckInfo->startedAtMillis);
        }
    } else if (!requestFound && LOGS_ENABLED) {
        DEBUG_D("proxy_check_finish request_missing reason=%s ping_id=%" PRId64 " connection_num=%d", reason, proxyCheckInfo->pingId, proxyCheckInfo->connectionNum);
    }

    auto callback = proxyCheckInfo->onRequestTime;
#ifdef ANDROID
    jobject requestTimeRef = proxyCheckInfo->ptr1;
    proxyCheckInfo->ptr1 = nullptr;
#endif

    if (LOGS_ENABLED) DEBUG_D(
        "proxy_check_finish result=%s reason=%s phase=%s diagnostic=%s request_found=%d ping_id=%" PRId64 " address=%s:%u connection_num=%d state=%s queued=%d",
        !notifyCallback ? "cancelled" : (time >= 0 ? "ok" : "fail"),
        reason,
        diagnostic,
        diagnostic,
        requestFound ? 1 : 0,
        proxyCheckInfo->pingId,
        proxyCheckInfo->address.c_str(),
        (uint32_t) proxyCheckInfo->port,
        proxyCheckInfo->connectionNum,
        proxyCheckStateName(proxyCheckInfo->state),
        (int32_t) proxyCheckQueue.size());
    proxyActiveChecks.erase(iter);
    if (connection != nullptr && connection->getConnectionType() == ConnectionTypeProxy) {
        connection->suspendConnection(false);
    }
    scheduleNextProxyCheck();
    if (notifyCallback && callback) {
        callback(time, diagnostic == nullptr ? "unknown_fail" : diagnostic);
    }
#ifdef ANDROID
    if (requestTimeRef != nullptr) {
        DEBUG_DELREF("tgnet (2) request ptr1");
        jniEnv[instanceNum]->DeleteGlobalRef(requestTimeRef);
    }
#endif
}

std::string ConnectionsManager::collectConnectionDiagnostics(uint32_t datacenterId) {
    std::string result;
    uint32_t index = 0;
    for (ConnectionSocket *connection : activeConnections) {
        if (connection == nullptr || connection->getDatacenterId() != (int32_t) datacenterId) {
            continue;
        }
        if (!result.empty()) {
            result += '\n';
        }
        result += "connection[" + std::to_string(index++) + "]: ";
        result += connection->getDiagnosticSnapshot();
    }
    auto recent = recentConnectionDiagnostics.find(datacenterId);
    if (recent != recentConnectionDiagnostics.end()) {
        if (!result.empty()) {
            result += '\n';
        }
        result += "recent_closed: ";
        result += recent->second;
    }
    return result.empty() ? "none" : result;
}

void ConnectionsManager::collectConnectionDiagnosticsAsync(uint32_t datacenterId, std::function<void(std::string)> completion) {
    scheduleTask([this, datacenterId, completion = std::move(completion)]() mutable {
        completion(collectConnectionDiagnostics(datacenterId));
    });
}

bool ConnectionsManager::shouldDebounceTransportSettingsReconnect(int64_t now) {
    return transportSettingsStartupSettleUntil > now;
}

void ConnectionsManager::requestTransportSettingsReconnect(const char *reason) {
    int64_t now = getCurrentTimeMonotonicMillis();
    const char *safeReason = reason != nullptr ? reason : "unknown";
    if (shouldDebounceTransportSettingsReconnect(now)) {
        transportSettingsReconnectPending = true;
        if (LOGS_ENABLED) {
            DEBUG_D("transport_settings_reconnect_deferred reason=%s wait_ms=%ld", safeReason, (long) (transportSettingsStartupSettleUntil - now));
        }
        return;
    }
    applyTransportSettingsReconnect(safeReason);
}

void ConnectionsManager::applyTransportSettingsReconnect(const char *reason) {
    transportSettingsReconnectPending = false;
    const char *safeReason = reason != nullptr ? reason : "unknown";
    if (LOGS_ENABLED) {
        DEBUG_D("transport_settings_reconnect_apply reason=%s", safeReason);
    }
    for (auto & datacenter : datacenters) {
        datacenter.second->suspendConnections(true);
    }
    Datacenter *datacenter = getDatacenterWithId(DEFAULT_DATACENTER_ID);
    if (datacenter != nullptr && datacenter->isHandshakingAny()) {
        datacenter->beginHandshake(HandshakeTypeCurrent, true);
    }
    processRequestQueue(0, 0);
}

void ConnectionsManager::removeQuickAckMappingForMessages(int32_t quickAckId, const std::vector<std::unique_ptr<NetworkMessage>> &messages) {
    if (quickAckId == 0) {
        return;
    }
    auto quickAckIter = quickAckIdToRequestIds.find(quickAckId);
    if (quickAckIter == quickAckIdToRequestIds.end()) {
        return;
    }
    for (auto &message : messages) {
        if (message == nullptr || message->requestId == 0) {
            continue;
        }
        auto &requestIds = quickAckIter->second;
        requestIds.erase(std::remove(requestIds.begin(), requestIds.end(), message->requestId), requestIds.end());
    }
    if (quickAckIter->second.empty()) {
        quickAckIdToRequestIds.erase(quickAckIter);
    }
}

void ConnectionsManager::requeueMessagesForDeadConnection(std::vector<std::unique_ptr<NetworkMessage>> &messages, Connection *connection, const char *reason) {
    if (messages.empty()) {
        return;
    }
    const char *safeReason = reason != nullptr ? reason : "unknown";
    for (auto &message : messages) {
        if (message == nullptr || message->requestId == 0) {
            continue;
        }
        for (auto iter = runningRequests.begin(); iter != runningRequests.end(); iter++) {
            Request *request = iter->get();
            if (request == nullptr || request->requestToken != message->requestId) {
                continue;
            }
            request->clear(false);
            request->lastResendTime = 0;
            request->isResending = true;
            if (LOGS_ENABLED) {
                DEBUG_D("connection(%p) mtproxy_startup requeue_dead_connection token=%d reason=%s", connection, request->requestToken, safeReason);
            }
            requestsQueue.push_back(std::move(*iter));
            runningRequests.erase(iter);
            break;
        }
    }
    messages.clear();
}

void ConnectionsManager::setLivePingInterval(int32_t intervalMs) {
    // Foreground "live ping" cadence override for the current-DC generic connection (0 = default 19s).
    // Read by the select loop; a one-iteration (<=1s) delay applying it is acceptable.
    livePingIntervalOverride = intervalMs > 0 ? intervalMs : 0;
}

void ConnectionsManager::setProxyActivationContext(uint32_t activationGeneration, std::string activationOrigin) {
    scheduleTask([&, activationGeneration, activationOrigin] {
        if (activationGeneration == 0) {
            return;
        }
        proxyActivationGeneration = activationGeneration;
        proxyActivationOrigin = activationOrigin.empty() ? "active_socket" : activationOrigin;
    });
}

uint32_t ConnectionsManager::getProxyActivationGeneration() {
    return proxyActivationGeneration;
}

uint32_t ConnectionsManager::getProxyConfigGeneration() {
    return proxyConfigGeneration;
}

std::string ConnectionsManager::getProxyActivationOrigin() {
    return proxyActivationOrigin;
}

bool ConnectionsManager::isDatacenterTunneled(uint32_t datacenterId, bool media) {
    // Called from Java threads: route health has its own lock, and a stale
    // wssEnabled only costs one download its large parts.
    return wssEnabled && tgnet::wss::DatacenterTunneled((int32_t) datacenterId, media, testBackend);
}

void ConnectionsManager::setWssTransportEnabled(bool enabled) {
    scheduleTask([&, enabled] {
        if (wssEnabled != enabled) {
            wssEnabled = enabled;
            if (LOGS_ENABLED) DEBUG_D("wss_startup enabled=%d reconnect=%d", wssEnabled ? 1 : 0, transportConnectionOpened ? 1 : 0);
            // На старте Java включает WSS раньше первого соединения: все они и
            // так откроются через WSS, а отложенный переподключ через 0,8 с
            // рвал уже рабочие соединения и удваивал пачку рукопожатий.
            if (transportConnectionOpened) {
                requestTransportSettingsReconnect("wss_settings_changed");
            }
        }
    });
}

void ConnectionsManager::cancelProxyCheck(int64_t pingId) {
    if (pingId == 0) {
        return;
    }
    scheduleTask([&, pingId] {
        for (auto iter = proxyActiveChecks.begin(); iter != proxyActiveChecks.end(); iter++) {
            ProxyCheckInfo *proxyCheckInfo = iter->get();
            if (proxyCheckInfo->pingId == pingId) {
                Connection *connection = nullptr;
                Datacenter *datacenter = getDatacenterWithId(DEFAULT_DATACENTER_ID);
                if (datacenter != nullptr) {
                    connection = datacenter->getProxyConnection((uint8_t) proxyCheckInfo->connectionNum, false, false);
                }
                if (LOGS_ENABLED) DEBUG_D("proxy_check_cancel source=active ping_id=%" PRId64 " request_token=%d connection_num=%d reason=cancelled", proxyCheckInfo->pingId, proxyCheckInfo->requestToken, proxyCheckInfo->connectionNum);
                finishProxyCheck(iter, -1, "cancelled", "cancelled", connection, false);
                return;
            }
        }
        for (auto iter = proxyCheckQueue.begin(); iter != proxyCheckQueue.end(); iter++) {
            ProxyCheckInfo *proxyCheckInfo = iter->get();
            if (proxyCheckInfo->pingId == pingId) {
#ifdef ANDROID
                jobject requestTimeRef = proxyCheckInfo->ptr1;
                proxyCheckInfo->ptr1 = nullptr;
#endif
                if (LOGS_ENABLED) DEBUG_D("proxy_check_cancel source=queued ping_id=%" PRId64 " reason=cancelled", proxyCheckInfo->pingId);
                proxyCheckQueue.erase(iter);
#ifdef ANDROID
                if (requestTimeRef != nullptr) {
                    DEBUG_DELREF("tgnet (2) request ptr1");
                    jniEnv[instanceNum]->DeleteGlobalRef(requestTimeRef);
                }
#endif
                return;
            }
        }
        if (LOGS_ENABLED) DEBUG_D("proxy_check_cancel source=missing ping_id=%" PRId64 " reason=cancelled", pingId);
    });
}

void ConnectionsManager::cancelProxyEndpointAttempts(std::string endpointKey, std::string probeKey, std::string reason) {
    if (endpointKey.empty() && probeKey.empty()) {
        return;
    }
    scheduleTask([&, endpointKey, probeKey, reason] {
        int32_t cancelled = 0;
        activeConnectionsCopy.resize(activeConnections.size());
        std::copy(std::begin(activeConnections), std::end(activeConnections), std::begin(activeConnectionsCopy));
        for (auto connection : activeConnectionsCopy) {
            if (connection == nullptr
                    || (!connection->matchesMtProxyEndpointKey(endpointKey)
                            && !connection->matchesMtProxyProbeKey(probeKey))) {
                continue;
            }
            connection->cancelMtProxyEndpointAttempt(reason.c_str());
            cancelled++;
        }
        if (LOGS_ENABLED) {
            DEBUG_D("proxy_endpoint_cancel endpoint=%s probe=%s reason=%s cancelled=%d active=%u", endpointKey.c_str(), probeKey.c_str(), reason.c_str(), cancelled, (uint32_t) activeConnections.size());
        }
    });
}

void ConnectionsManager::keepAwakeInBackground() {
    resumeNetwork(false);
    scheduleTask([&] {
        const int64_t now = getCurrentTimeMonotonicMillis();
        awakeInBackground = true;
        lastAwakeActivity = now + 10000;  // the app says that it is offline and finishes what it began
        lastPingTime = now - AWAKE_PING_MS;  // the last ping of the foreground asked the server to wait for 35 s only
        wssPool->clear("background");
    });
}

// Telegram's loop wakes up every second for as long as the network is not paused. In the background that is needed only
// while something is under way; a socket, a timer and a task end the wait by themselves.
int32_t ConnectionsManager::awakeSleepMs(int64_t now) {
    if (now - lastAwakeActivity < 3000) {
        return 1000;
    }
    if (!networkAvailable) {
        return PAUSED_MAX_SLEEP_MS;
    }
    if (!runningRequests.empty() || !requestsQueue.empty() || !requestingSaltsForDc.empty()) {
        return 1000;
    }
    Datacenter *datacenter = getDatacenterWithId(currentDatacenterId);
    if (datacenter == nullptr || datacenter->isHandshakingAny()) {
        return 1000;
    }
    for (auto connection : activeConnections) {
        if (!connection->stateMachine.notification.connectedSent) {
            return 1000;  // its timeout is looked at by the loop
        }
    }
    const int64_t untilPing = lastPingTime + AWAKE_PING_MS - now;
    return untilPing < 1 ? 1 : (int32_t) std::min<int64_t>(untilPing, PAUSED_MAX_SLEEP_MS);
}

void ConnectionsManager::onHeard() {
    lastHeardTime = getCurrentTimeMonotonicMillis();
}

bool ConnectionsManager::isNetworkPaused() {
    return networkPaused;
}

// Telegram does not put the network of a hidden app to sleep while it waits for salts, a download or an upload. Where
// nothing answers (Doze, a VPN without a server) that is for ever: one request for salts opened 11 000 connections in a
// night. So the wait counts only while a server is heard; the request itself stays and goes out with the next try, the
// next push or the return to the app. The engine has its own rule and its data does not come through Connection.
bool ConnectionsManager::isWorthStayingAwake(int64_t now) {
    bool heard = engineMode || now - std::max(lastHeardTime, lastMonotonicPauseTime) < UNHEARD_HOLD_MS;
    for (auto socket : activeConnections) {
        auto connection = static_cast<Connection *>(socket);  // the only class of sockets here
        // The server is silent while a part goes up a slow line. A dead connection is closed by its own timeout.
        const int32_t type = (int32_t) connection->getConnectionType() & (ConnectionTypeUpload | ConnectionTypeDownload);
        heard = heard || (type != 0 && connection->getConnectionToken() != 0);
    }
    if (heard) {
        unheardTryDelay = 0;
        return true;
    }
    if (unheardTryDelay == 0) {
        unheardTryDelay = UNHEARD_TRY_MIN_MS;
    } else if (now >= nextUnheardTryTime) {
        unheardTryDelay = std::min(unheardTryDelay * 2, UNHEARD_TRY_MAX_MS);
        nextUnheardTryTime = now + unheardTryDelay;
        return true;  // awake for one sleep timeout
    } else {
        return false;
    }
    nextUnheardTryTime = now + unheardTryDelay;
    return false;
}

void ConnectionsManager::warpEntryChanged() {
    scheduleTask([&] {
        requestTransportSettingsReconnect("warp_entry_changed");
    });
}
