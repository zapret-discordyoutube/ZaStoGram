/*
 * ZaStoGram: the methods of ConnectionSocket that Telegram does not have. The ones it has stay in
 * tgnet/ConnectionSocket.cpp and call these.
 */

#include "ConnectionSocketZsg.h"

const char *fakeTlsProfileName(int32_t profile) {
    return mtProxyTlsProfileName(profile);
}

bool composeFakeTlsClientHello(int32_t profile, const std::string &sni, const std::string &secretDomain,
                               const std::string &secret, int32_t currentTime, uint8_t *buffer, uint32_t *size) {
    const char *profileName = mtProxyTlsProfileName(profile);
    TlsHello hello = selectMtProxyTlsHello(profile);
    hello.setDomain(sni);
    *size = hello.writeToBuffer(buffer);
    if (!validateServerCompatibleHello(buffer, *size, secretDomain, profileName)) {
        return false;
    }
    uint32_t outLength;
    HMAC(EVP_sha256(), secret.data(), secret.size(), buffer, *size, buffer + MT_PROXY_SERVER_FLIGHT_MAX_BYTES, &outLength);
    int32_t old = ((int32_t *) (buffer + MT_PROXY_SERVER_FLIGHT_MAX_BYTES + 28))[0];
    ((int32_t *) (buffer + MT_PROXY_SERVER_FLIGHT_MAX_BYTES + 28))[0] = old ^ currentTime;
    memcpy(buffer + 11, buffer + MT_PROXY_SERVER_FLIGHT_MAX_BYTES, 32);
    return true;
}

bool ConnectionSocket::scheduleProxyHandshakeAdmissionIfNeeded(bool ipv6, int32_t timerMode) {
    if (proxyAuthState < 10 || socketFd < 0 || isCurrentWebProxyBridge()) {
        return false;
    }
    int32_t connectionPatternMode = normalizeMtProxyConnectionPatternMode(currentConnectionPatternMode);
    if (!mtProxyHandshakeSchedulerUsesAdmission(connectionPatternMode)) {
        if (proxyHandshakeAdmissionKey.empty()) {
            proxyHandshakeAdmissionKey = currentMtProxyAdmissionKey;
        }
        if (proxyHandshakeAdmissionKey.empty()) {
            return false;
        }
        setProxyHandshakeAdmissionState(0, 0, 1, 0, "admission_disabled");
        proxyHandshakeAdmissionIpv6 = ipv6;
        proxyHandshakeAdmissionStartTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
        proxyHandshakeClientHelloSentTime = 0;
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup admission_disabled admission_mode=%s connection_pattern=%s key=%s priority=%d", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), proxyHandshakeAdmissionKey.c_str(), proxyHandshakeAdmissionPriority);
        return false;
    }
    if (proxyHandshakeAdmissionPriority == MT_PROXY_HANDSHAKE_PRIORITY_BYPASS) {
        return false;
    }
    if (proxyHandshakeAdmissionReady) {
        setProxyHandshakeAdmissionState(-1, -1, -1, 0, "admission_ready_consumed");
        setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "admission_ready_consumed");
        return false;
    }
    if (proxyHandshakeAdmissionKey.empty()) {
        proxyHandshakeAdmissionKey = currentMtProxyAdmissionKey;
    }
    if (proxyHandshakeAdmissionKey.empty()) {
        return false;
    }

    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    MtProxyHandshakeAdmissionRequest request;
    request.socket = this;
    request.key = proxyHandshakeAdmissionKey;
    request.generation = proxyHandshakeAdmissionGeneration;
    request.requestClass = mtProxyRequestClassForPriority(proxyHandshakeAdmissionPriority);
    request.priority = proxyHandshakeAdmissionPriority;
    request.timerMode = timerMode;
    request.connectionPatternMode = connectionPatternMode;
    request.ipv6 = ipv6;
    request.queueAlreadyPublished = proxyHandshakeAdmissionQueuePublished;
    request.now = now;
    MtProxyHandshakeAdmissionDecision decision = mtProxyHandshakeSchedulerAdmit(request);

    if (decision.queued) {
        if (decision.publishQueue) {
            setProxyHandshakeAdmissionState(-1, 1, -1, -1, "admission_queue_publish");
            if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup admission_queue admission_mode=%s connection_pattern=%s key=%s request_class=%s priority=%d active=%d limit=%d global_active=%d global_limit=%d queued=%d cooldown_ms=%ld retry=%u", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), proxyHandshakeAdmissionKey.c_str(), mtProxyRequestClassName(request.requestClass), proxyHandshakeAdmissionPriority, decision.endpointActive, decision.endpointLimit, decision.globalActive, decision.globalLimit, decision.queuedCount, (long) decision.cooldownRemainingMs, decision.delayMs);
            publishProxyConnectionStage("admission_queue");
        } else if (LOGS_ENABLED) {
            DEBUG_D("connection(%p) mtproxy_startup admission_queue_wait admission_mode=%s connection_pattern=%s key=%s request_class=%s priority=%d active=%d limit=%d global_active=%d global_limit=%d queued=%d cooldown_ms=%ld retry=%u", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), proxyHandshakeAdmissionKey.c_str(), mtProxyRequestClassName(request.requestClass), proxyHandshakeAdmissionPriority, decision.endpointActive, decision.endpointLimit, decision.globalActive, decision.globalLimit, decision.queuedCount, (long) decision.cooldownRemainingMs, decision.delayMs);
        }
    } else if (decision.granted) {
        setProxyHandshakeAdmissionState(0, 0, 1, -1, "admission_grant");
        proxyHandshakeAdmissionStartTime = now;
        proxyHandshakeClientHelloSentTime = 0;
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup admission_grant admission_mode=%s connection_pattern=%s key=%s request_class=%s priority=%d active=%d limit=%d global_active=%d global_limit=%d delay=%u successes=%d", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), proxyHandshakeAdmissionKey.c_str(), mtProxyRequestClassName(request.requestClass), proxyHandshakeAdmissionPriority, decision.endpointActive, decision.endpointLimit, decision.globalActive, decision.globalLimit, decision.delayMs, decision.recentSuccesses);
    }

    if (decision.queued) {
        setProxyHandshakeAdmissionState(1, -1, -1, -1, "admission_queue");
        setTransportState(TransportState::WaitingGate, "admission_queue");
        setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::AdmissionQueue, now + decision.delayMs, "admission_queue");
        scheduleProxyHandshakeAdmissionTimer(decision.delayMs, timerMode, ipv6);
        return true;
    }
    if (decision.delayMs == 0) {
        if (timerMode != MT_PROXY_HANDSHAKE_TIMER_ADMISSION) {
            setProxyHandshakeAdmissionState(-1, -1, -1, 1, "admission_zero_delay_ready");
        }
        setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "admission_zero_delay_ready");
        return false;
    }

    setProxyHandshakeAdmissionState(-1, -1, -1, 1, "admission_delay");
    setTransportState(TransportState::WaitingGate, "admission_delay");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::AdmissionQueue, now + decision.delayMs, "admission_delay");
    scheduleProxyHandshakeAdmissionTimer(decision.delayMs, timerMode, ipv6);
    return true;
}

void ConnectionSocket::scheduleProxyHandshakeAdmissionTimer(uint32_t delay, int32_t mode, bool ipv6) {
    if (proxyHandshakeAdmissionTimer == nullptr) {
        proxyHandshakeAdmissionTimer = new Timer(instanceNum, [this] {
            if (proxyHandshakeAdmissionTimer != nullptr) {
                proxyHandshakeAdmissionTimer->stop();
            }
            uint32_t timerGeneration = proxyHandshakeAdmissionTimerGeneration;
            int32_t mode = proxyHandshakeAdmissionTimerMode;
            if (timerGeneration != proxyHandshakeAdmissionGeneration || mode == 0) {
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup admission_timer_ignored generation=%u current_generation=%u mode=%d", this, timerGeneration, proxyHandshakeAdmissionGeneration, mode);
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_PROBE_WAIT) {
                proxyHandshakeAdmissionTimerMode = 0;
                bool delayedIpv6 = proxyHandshakeAdmissionIpv6;
                mtProxyProbeWaitTimerFire(delayedIpv6);
                return;
            }
            bool preTcpTimer = mode == MT_PROXY_HANDSHAKE_TIMER_ADMISSION
                    || mode == MT_PROXY_HANDSHAKE_TIMER_HOST_RESOLVE
                    || mode == MT_PROXY_HANDSHAKE_TIMER_ENDPOINT_BACKOFF
                    || mode == MT_PROXY_HANDSHAKE_TIMER_DNS_COALESCE
                    || mode == MT_PROXY_HANDSHAKE_TIMER_TCP_CONNECT_GATE;
            if (preTcpTimer && !canRunMtProxyPreTcpTimer(mtProxyStartupTimerKindForMode(mode), timerGeneration)) {
                proxyHandshakeAdmissionTimerMode = 0;
                return;
            }
            proxyHandshakeAdmissionTimerMode = 0;
            if (socketFd < 0) {
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_HOST_RESOLVE) {
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup admission_host_resolve_timer_fire generation=%u ready=%d queued=%d active=%d", this, proxyHandshakeAdmissionGeneration, proxyHandshakeAdmissionReady ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0);
                requestPendingHostResolve();
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_ENDPOINT_BACKOFF) {
                bool delayedIpv6 = proxyHandshakeAdmissionIpv6;
                setProxyEndpointBackoffReady(true, "endpoint_backoff_timer_fire");
                setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "endpoint_backoff_timer_fire");
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup endpoint_backoff_timer_fire generation=%u", this, proxyHandshakeAdmissionGeneration);
                if (!waitingForHostResolve.empty()) {
                    requestPendingHostResolve();
                    return;
                }
                openConnectionInternal(delayedIpv6);
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_DNS_COALESCE) {
                bool delayedIpv6 = proxyHandshakeAdmissionIpv6;
                setProxyEndpointDnsCoalesceReady(true, "dns_coalesce_timer_fire");
                setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "dns_coalesce_timer_fire");
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup dns_coalesce_timer_fire generation=%u", this, proxyHandshakeAdmissionGeneration);
                if (!waitingForHostResolve.empty()) {
                    bool cachedIpv6 = delayedIpv6;
                    std::string host = waitingForHostResolve;
                    bool blockedZeroAddress = false;
                    if (mtProxyEndpointUseCachedHostAddress(host, &cachedIpv6, &blockedZeroAddress)) {
                        setWaitingForHostResolve("", "dns_coalesce_cached_address");
                        setProxyEndpointDnsCoalesceReady(false, "dns_coalesce_cached_address");
                        openConnectionInternal(cachedIpv6);
                        return;
                    }
                    if (blockedZeroAddress) {
                        return;
                    }
                    setProxyEndpointDnsCoalesceReady(false, "dns_coalesce_request_pending");
                    requestPendingHostResolve();
                    return;
                }
                setProxyEndpointDnsCoalesceReady(false, "dns_coalesce_timer_fire");
                openConnectionInternal(delayedIpv6);
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_TCP_CONNECT_GATE) {
                bool delayedIpv6 = proxyHandshakeAdmissionIpv6;
                setProxyEndpointTcpConnectGateState(-1, 1, -1, "tcp_connect_gate_timer_fire");
                setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "tcp_connect_gate_timer_fire");
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup tcp_connect_gate_timer_fire generation=%u", this, proxyHandshakeAdmissionGeneration);
                openConnectionInternal(delayedIpv6);
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_FREEZE) {
                markProxyHandshakeFreezeIfNeeded();
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_SERVER_HELLO) {
                markProxyServerHelloHmacTimeoutIfNeeded();
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_CLIENT_HELLO_FRAGMENT) {
                adjustWriteOp();
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_TLS_FRAME) {
                adjustWriteOp();
                return;
            }
            if (mode == MT_PROXY_HANDSHAKE_TIMER_ADMISSION) {
                bool delayedIpv6 = proxyHandshakeAdmissionIpv6;
                setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "admission_timer_fire");
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup admission_timer_fire generation=%u ready=%d queued=%d active=%d", this, proxyHandshakeAdmissionGeneration, proxyHandshakeAdmissionReady ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0);
                openConnectionInternal(delayedIpv6);
            }
        });
    }

    proxyHandshakeAdmissionTimer->stop();
    proxyHandshakeAdmissionIpv6 = ipv6;
    proxyHandshakeAdmissionTimerMode = mode;
    proxyHandshakeAdmissionTimerGeneration = proxyHandshakeAdmissionGeneration;
    proxyHandshakeAdmissionTimer->setTimeout(delay, false);
    proxyHandshakeAdmissionTimer->start();
}

void ConnectionSocket::grantProxyHandshakeAdmission(bool ipv6, uint32_t generation, uint32_t delay, int32_t timerMode, const char *reason) {
    if (generation != proxyHandshakeAdmissionGeneration || socketFd < 0 || proxyAuthState < 10) {
        return;
    }
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    setProxyHandshakeAdmissionState(0, 0, 1, 1, "admission_grant_queued");
    proxyHandshakeAdmissionStartTime = now;
    proxyHandshakeClientHelloSentTime = 0;
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup admission_grant_queued admission_mode=%s connection_pattern=%s reason=%s key=%s priority=%d delay=%u", this, mtProxyConnectionPatternModeName(currentConnectionPatternMode), mtProxyConnectionPatternModeName(currentConnectionPatternMode), reason, proxyHandshakeAdmissionKey.c_str(), proxyHandshakeAdmissionPriority, delay);
    setTransportState(TransportState::WaitingGate, "admission_grant_queued");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::AdmissionQueue, now + delay, "admission_grant_queued");
    scheduleProxyHandshakeAdmissionTimer(delay, timerMode, ipv6);
}

void ConnectionSocket::cancelProxyHandshakeAdmission() {
    if (proxyHandshakeAdmissionActive) {
        releaseProxyHandshakeAdmission(false, "cancel");
    }
    mtProxyHandshakeSchedulerCancel(this);
    setProxyHandshakeAdmissionState(0, 0, 0, 0, "cancelProxyHandshakeAdmission");
    setProxyEndpointBackoffReady(false, "cancelProxyHandshakeAdmission");
    setProxyEndpointTcpConnectGateState(-1, 0, 0, "cancelProxyHandshakeAdmission");
    setProxyEndpointDnsCoalesceReady(false, "cancelProxyHandshakeAdmission");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "cancelProxyHandshakeAdmission");
    proxyHandshakeAdmissionIpv6 = false;
    proxyHandshakeAdmissionTimerMode = 0;
    proxyHandshakeAdmissionTimerGeneration = proxyHandshakeAdmissionGeneration;
    proxyHandshakeAdmissionGeneration++;
    proxyHandshakeAdmissionStartTime = 0;
    proxyHandshakeClientHelloSentTime = 0;
    proxyHandshakeAdmissionKey.clear();
    if (proxyHandshakeAdmissionTimer != nullptr) {
        proxyHandshakeAdmissionTimer->stop();
    }
}

void ConnectionSocket::releaseProxyHandshakeAdmission(bool succeeded, const char *reason) {
    checkProxyHandshakeAdmissionRelease(succeeded, reason);
    if (proxyHandshakeAdmissionKey.empty()) {
        setProxyHandshakeAdmissionState(0, 0, 0, 0, "admission_release_empty_key");
        return;
    }

    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    int32_t connectionPatternMode = normalizeMtProxyConnectionPatternMode(currentConnectionPatternMode);
    bool hadAdmission = proxyHandshakeAdmissionActive || proxyHandshakeAdmissionQueued;
    bool wasActive = proxyHandshakeAdmissionActive;
    bool isNeutralSchedulerWaitRelease = reason != nullptr && strcmp(reason, "tcp_connect_gate_wait") == 0;
    bool isLifecycleHandshakeAbort = reason != nullptr && strcmp(reason, "background_handshake_aborted") == 0;
    bool isCancelRelease = reason != nullptr && strcmp(reason, "cancel") == 0;
    int64_t clientHelloElapsed = proxyHandshakeClientHelloSentTime > 0 ? now - proxyHandshakeClientHelloSentTime : 0;
    bool shouldApplyFreezeCooldown = wasActive && proxyHandshakeClientHelloSentTime > 0 && clientHelloElapsed >= MT_PROXY_HANDSHAKE_FREEZE_TIMEOUT_MS && !isLifecycleHandshakeAbort;
    bool shouldApplyTcpFailureCooldown = wasActive && !isNeutralSchedulerWaitRelease && startupTimeline.tcpConnectAttemptStarted() && proxyHandshakeClientHelloSentTime <= 0 && !isCancelRelease;
    bool suppressQueuedGrant = !succeeded && wasActive && !isNeutralSchedulerWaitRelease && !isLifecycleHandshakeAbort && proxyHandshakeClientHelloSentTime > 0 && !isCancelRelease;
    std::string admissionKey = proxyHandshakeAdmissionKey;
    MtProxyHandshakeReleaseRequest releaseRequest;
    releaseRequest.socket = this;
    releaseRequest.key = admissionKey;
    releaseRequest.hadAdmission = hadAdmission;
    releaseRequest.wasActive = wasActive;
    releaseRequest.succeeded = succeeded;
    releaseRequest.neutralSchedulerWaitRelease = isNeutralSchedulerWaitRelease;
    releaseRequest.lifecycleHandshakeAbort = isLifecycleHandshakeAbort;
    releaseRequest.suppressQueuedGrant = suppressQueuedGrant;
    releaseRequest.shouldApplyTcpFailureCooldown = shouldApplyTcpFailureCooldown;
    releaseRequest.shouldApplyFreezeCooldown = shouldApplyFreezeCooldown;
    releaseRequest.connectionPatternMode = connectionPatternMode;
    releaseRequest.now = now;
    MtProxyHandshakeReleaseDecision releaseDecision = mtProxyHandshakeSchedulerRelease(releaseRequest);

    if (releaseDecision.ignored && LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup admission_release_ignored admission_mode=%s connection_pattern=%s reason=%s success=%d key=%s", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), reason, succeeded ? 1 : 0, admissionKey.c_str());
    }
    if (LOGS_ENABLED) {
        switch (releaseDecision.cooldownKind) {
            case MtProxyHandshakeCooldownKind::TcpFailure:
                DEBUG_D("connection(%p) mtproxy_startup admission_tcp_failure_cooldown admission_mode=%s connection_pattern=%s reason=%s key=%s penalty=%d cooldown_ms=%ld", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), reason, admissionKey.c_str(), releaseDecision.cooldownPenalty, (long) releaseDecision.cooldownRemainingMs);
                break;
            case MtProxyHandshakeCooldownKind::Freeze:
                DEBUG_D("connection(%p) mtproxy_startup admission_freeze_cooldown admission_mode=%s connection_pattern=%s reason=%s key=%s penalty=%d cooldown_ms=%ld", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), reason, admissionKey.c_str(), releaseDecision.cooldownPenalty, (long) releaseDecision.cooldownRemainingMs);
                break;
            case MtProxyHandshakeCooldownKind::Failure:
                DEBUG_D("connection(%p) mtproxy_startup admission_failure_cooldown admission_mode=%s connection_pattern=%s reason=%s key=%s penalty=%d cooldown_ms=%ld", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), reason, admissionKey.c_str(), releaseDecision.cooldownPenalty, (long) releaseDecision.cooldownRemainingMs);
                break;
            case MtProxyHandshakeCooldownKind::FreezeObserved:
                DEBUG_D("connection(%p) mtproxy_startup admission_freeze_observed admission_mode=%s connection_pattern=%s reason=%s key=%s cooldown=disabled", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), reason, admissionKey.c_str());
                break;
            case MtProxyHandshakeCooldownKind::None:
            default:
                break;
        }
    }
    if (releaseDecision.publishHoldPhase && LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup admission_hold_after_client_hello_failure admission_mode=%s connection_pattern=%s reason=%s key=%s queued=%d cooldown_ms=%ld", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), reason, admissionKey.c_str(), releaseDecision.queuedCount, (long) releaseDecision.cooldownRemainingMs);
    }
    if (releaseDecision.hasNextRequest && LOGS_ENABLED) {
        DEBUG_D("mtproxy_startup admission_dequeue_global admission_mode=%s connection_pattern=%s key=%s request_class=%s active=%d queued=%d global_active=%d global_limit=%d priority=%d", mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), releaseDecision.nextRequest.key.c_str(), mtProxyRequestClassName(releaseDecision.nextRequest.requestClass), releaseDecision.nextRequest.endpointActive, releaseDecision.nextRequest.endpointQueued, releaseDecision.nextRequest.globalActive, releaseDecision.nextRequest.globalLimit, releaseDecision.nextRequest.priority);
    }

    if (releaseDecision.publishHoldPhase) {
        publishProxyConnectionStage("admission_hold_after_client_hello_failure");
    }

    setProxyHandshakeAdmissionState(0, 0, 0, 0, "admission_release");
    proxyHandshakeAdmissionStartTime = 0;
    proxyHandshakeClientHelloSentTime = 0;
    proxyHandshakeAdmissionTimerMode = 0;
    proxyHandshakeAdmissionTimerGeneration = proxyHandshakeAdmissionGeneration;
    proxyHandshakeAdmissionKey.clear();
    if (proxyHandshakeAdmissionTimer != nullptr) {
        proxyHandshakeAdmissionTimer->stop();
    }

    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup admission_release admission_mode=%s connection_pattern=%s reason=%s success=%d key=%s next=%d global_active=%d global_limit=%d", this, mtProxyConnectionPatternModeName(connectionPatternMode), mtProxyConnectionPatternModeName(connectionPatternMode), reason, succeeded ? 1 : 0, admissionKey.c_str(), releaseDecision.hasNextRequest ? 1 : 0, releaseDecision.globalActive, releaseDecision.globalLimit);
    if (releaseDecision.hasNextRequest && releaseDecision.nextRequest.socket != nullptr) {
        releaseDecision.nextRequest.socket->grantProxyHandshakeAdmission(releaseDecision.nextRequest.ipv6, releaseDecision.nextRequest.generation, releaseDecision.nextRequest.delayMs, releaseDecision.nextRequest.timerMode, reason);
    }
}

bool ConnectionSocket::scheduleMtProxyEndpointCircuitBreakerIfNeeded(bool ipv6) {
    if (!isCurrentMtProxyConnection() || (currentMtProxyEndpointKey.empty() && currentMtProxyNetworkEndpointKey.empty())) {
        return false;
    }
    if (isCurrentWebProxyBridge()) {
        // The WEB bridge is a loopback socket into the WebView carrier: no
        // remote relay to spare and no DPI to hide from, so an endpoint
        // cooldown would only delay recovery of the carrier's streams.
        return false;
    }
    int32_t connectionPatternMode = normalizeMtProxyConnectionPatternMode(currentConnectionPatternMode);
    if (proxyEndpointBackoffReady) {
        setProxyEndpointBackoffReady(false, "endpoint_backoff_ready_consumed");
        setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "endpoint_backoff_ready_consumed");
        return false;
    }

    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    MtProxyEndpointPolicy::MtProxyEndpointContext context;
    context.endpointKey = currentMtProxyEndpointKey;
    context.recipeCacheKey = currentMtProxyRecipeCacheKey;
    context.networkEndpointKey = currentMtProxyNetworkEndpointKey;
    context.connectionPatternMode = connectionPatternMode;
    context.priority = proxyHandshakeAdmissionPriority;
    MtProxyEndpointPolicy::CooldownResult cooldownResult = MtProxyEndpointPolicy::readCooldown(context, now);
    if (!cooldownResult.active) {
        return false;
    }

    MtProxyRetry::EndpointCooldownWaitInput cooldownWaitInput;
    cooldownWaitInput.now = now;
    cooldownWaitInput.cooldownUntil = cooldownResult.cooldownUntil;
    cooldownWaitInput.cooldownRemainingMs = cooldownResult.remainingMs;
    cooldownWaitInput.priority = proxyHandshakeAdmissionPriority;
    cooldownWaitInput.connectionPatternMode = connectionPatternMode;
    uint32_t delay = MtProxyRetry::endpointCooldownWaitMs(cooldownWaitInput);
    publishProxyConnectionStage("endpoint_cooldown");
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup endpoint_cooldown key=%s connection_pattern=%s priority=%d delay=%u cooldown_ms=%ld", this, cooldownResult.key.c_str(), mtProxyConnectionPatternModeName(connectionPatternMode), proxyHandshakeAdmissionPriority, delay, (long) cooldownResult.remainingMs);
    setTransportState(TransportState::WaitingGate, "endpoint_cooldown");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::EndpointCooldown, now + delay, "endpoint_cooldown");
    scheduleProxyHandshakeAdmissionTimer(delay, MT_PROXY_HANDSHAKE_TIMER_ENDPOINT_BACKOFF, ipv6);
    return true;
}

bool ConnectionSocket::mtProxyProbeBeginOrJoin(bool ipv6) {
    if (!isCurrentMtProxyConnection() || !currentSecretIsFakeTls || currentMtProxyProbeKey.empty()) {
        return false;
    }
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    MtProxyProbeCoordinator::ProbeKey probeKey;
    probeKey.key = currentMtProxyProbeKey;
    probeKey.endpointKey = currentMtProxyEndpointKey;
    probeKey.networkEndpointKey = currentMtProxyNetworkEndpointKey;
    probeKey.allowedSniVariants = currentAllowedSniVariants;
    probeKey.configGeneration = proxyConfigGeneration;
    MtProxyProbeCoordinator::Decision probeDecision = MtProxyProbeCoordinator::beginOrJoin(probeKey, mtProxyProbeLease.ownerToken(), now);
    if (probeDecision.kind == MtProxyProbeCoordinator::DecisionKind::ProfilesExhaustedBackoff) {
        MtProxyEndpointRecorder::recordProfilesExhaustedBackoff(
                mtProxyEndpointProbeBackoffContext(probeDecision.waitMs, probeDecision.generation, ""),
                mtProxyEndpointRecorderCallbacks());
        closeSocket(1, -1);
        return true;
    }
    if (probeDecision.kind == MtProxyProbeCoordinator::DecisionKind::HandshakeBudgetBackoff) {
        MtProxyEndpointRecorder::recordHandshakeBudgetBackoff(
                mtProxyEndpointProbeBackoffContext(probeDecision.waitMs, probeDecision.generation, probeDecision.terminalPhase),
                mtProxyEndpointRecorderCallbacks());
        closeSocket(1, -1);
        return true;
    }
    if (probeDecision.kind == MtProxyProbeCoordinator::DecisionKind::JoinExisting) {
        proxyCheckDiagnostic = "mtproxy_probe_wait";
        publishProxyConnectionStage(proxyCheckDiagnostic.c_str());
        setTransportState(TransportState::WaitingGate, "mtproxy_probe_wait");
        setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::ProbeWait, now + probeDecision.waitMs, "mtproxy_probe_wait");
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup probe_join key=%s endpoint=%s owner_generation=%u wait_ms=%u", this, currentMtProxyProbeKey.c_str(), currentMtProxyEndpointKey.c_str(), probeDecision.generation, probeDecision.waitMs);
        scheduleProxyHandshakeAdmissionTimer(probeDecision.waitMs, MT_PROXY_HANDSHAKE_TIMER_PROBE_WAIT, ipv6);
        return true;
    }
    if (probeDecision.kind == MtProxyProbeCoordinator::DecisionKind::UseWorkingRecipe) {
        currentRecipeFamily = probeDecision.workingCursor.family;
        currentRecipeSniVariant = probeDecision.workingCursor.sniVariant;
        currentRecipeParserVariant = probeDecision.workingCursor.parserVariant;
        currentRecipeClassicVariant = probeDecision.workingCursor.classicVariant;
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup probe_working_recipe key=%s endpoint=%s owner_generation=%u working_recipe=%s family=%s sni_variant=%s parser_variant=%s classic_variant=%s", this, currentMtProxyProbeKey.c_str(), currentMtProxyEndpointKey.c_str(), probeDecision.generation, MtProxyAdaptivePolicy::recipeId(probeDecision.workingRecipe).c_str(), MtProxyAdaptivePolicy::clientHelloFamilyName(probeDecision.workingCursor.family), MtProxyAdaptivePolicy::sniVariantName(probeDecision.workingCursor.sniVariant), MtProxyAdaptivePolicy::parserVariantName(probeDecision.workingCursor.parserVariant), MtProxyAdaptivePolicy::classicVariantName(probeDecision.workingCursor.classicVariant));
    } else {
        if (LOGS_ENABLED && mtProxyProbeLease.active()) DEBUG_D("connection(%p) mtproxy_startup probe_owner_release key=%s token=%llu", this, mtProxyProbeLease.key().c_str(), (unsigned long long) mtProxyProbeLease.ownerToken());
        mtProxyProbeLease.acquire(probeKey, probeDecision.ownerToken);
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup probe_start key=%s endpoint=%s generation=%u token=%llu", this, currentMtProxyProbeKey.c_str(), currentMtProxyEndpointKey.c_str(), probeDecision.generation, (unsigned long long) probeDecision.ownerToken);
    }
    return false;
}

void ConnectionSocket::mtProxyProbeWaitTimerFire(bool ipv6) {
    if (!isCurrentMtProxyConnection() || currentMtProxyProbeKey.empty()) {
        return;
    }
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "probe_wait_timer_fire");
    setTransportState(TransportState::Prepared, "probe_wait_timer_fire");
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup probe_wait_timer_fire key=%s endpoint=%s", this, currentMtProxyProbeKey.c_str(), currentMtProxyEndpointKey.c_str());
    openConnection(currentAddress, currentPort, "", ipv6, currentNetworkType, currentDatacenterId, currentMediaConnection);
}

bool ConnectionSocket::scheduleMtProxyEndpointTcpConnectGateIfNeeded(bool ipv6) {
    if (!isCurrentMtProxyConnection() || currentMtProxyNetworkEndpointKey.empty()) {
        return false;
    }
    if (isCurrentWebProxyBridge()) {
        // Loopback bridge connects are cheap logical streams on one browser
        // carrier; serializing them per endpoint only slows connection setup.
        return false;
    }
    if (proxyEndpointTcpConnectActive) {
        return false;
    }
    bool wasReady = proxyEndpointTcpConnectReady;
    setProxyEndpointTcpConnectGateState(-1, 0, -1, "tcp_connect_gate_consume_ready");

    MtProxyEndpointPolicy::TcpConnectGateResult gateResult = MtProxyEndpointPolicy::beginTcpConnect(currentMtProxyNetworkEndpointKey, wasReady);
    if (!gateResult.shouldDelay) {
        setProxyEndpointTcpConnectGateState(1, -1, -1, "tcp_connect_gate_grant");
    }

    if (!gateResult.shouldDelay) {
        setProxyEndpointTcpConnectGateState(-1, -1, 0, "tcp_connect_gate_grant");
        setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "tcp_connect_gate_grant");
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup tcp_connect_gate_grant key=%s active=%d ready=%d", this, currentMtProxyNetworkEndpointKey.c_str(), gateResult.activeTcpConnects, wasReady ? 1 : 0);
        return false;
    }

    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    uint32_t delay = gateResult.delayMs;
    if (!proxyEndpointTcpConnectGatePublished) {
        setProxyEndpointTcpConnectGateState(-1, -1, 1, "tcp_connect_gate");
        publishProxyConnectionStage("tcp_connect_gate");
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup tcp_connect_gate key=%s active=%d delay=%u ready=%d", this, currentMtProxyNetworkEndpointKey.c_str(), gateResult.activeTcpConnects, delay, wasReady ? 1 : 0);
    } else if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup tcp_connect_gate_wait key=%s active=%d delay=%u ready=%d", this, currentMtProxyNetworkEndpointKey.c_str(), gateResult.activeTcpConnects, delay, wasReady ? 1 : 0);
    }
    setTransportState(TransportState::WaitingGate, "tcp_connect_gate");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::TcpConnectGate, now + delay, "tcp_connect_gate");
    if (proxyHandshakeAdmissionActive) {
        releaseProxyHandshakeAdmission(false, "tcp_connect_gate_wait");
    }
    scheduleProxyHandshakeAdmissionTimer(delay, MT_PROXY_HANDSHAKE_TIMER_TCP_CONNECT_GATE, ipv6);
    return true;
}

void ConnectionSocket::releaseMtProxyEndpointTcpConnect(const char *reason) {
    if (!proxyEndpointTcpConnectActive || currentMtProxyNetworkEndpointKey.empty()) {
        return;
    }
    int32_t activeTcpConnects = MtProxyEndpointPolicy::releaseTcpConnect(currentMtProxyNetworkEndpointKey);
    setProxyEndpointTcpConnectGateState(0, -1, 0, "tcp_connect_gate_release");
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup tcp_connect_gate_release key=%s active=%d reason=%s", this, currentMtProxyNetworkEndpointKey.c_str(), activeTcpConnects, reason != nullptr ? reason : "unknown");
}

bool ConnectionSocket::scheduleMtProxyDnsCoalesceIfNeeded(bool ipv6) {
    if (!isCurrentMtProxyConnection() || currentMtProxyDnsCacheKey.empty() || isCurrentWebProxyBridge()) {
        return false;
    }
    if (proxyEndpointDnsCoalesceReady) {
        setProxyEndpointDnsCoalesceReady(false, "dns_coalesce_ready_consumed");
        setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "dns_coalesce_ready_consumed");
        return false;
    }

    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    MtProxyEndpointPolicy::DnsCoalesceResult coalesceResult = MtProxyEndpointPolicy::beginDnsCoalesce(currentMtProxyDnsCacheKey, now);
    if (!coalesceResult.shouldDelay) {
        return false;
    }

    uint32_t delay = coalesceResult.delayMs;
    publishProxyConnectionStage("dns_coalesce_wait");
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup dns_coalesce_wait dns_key=%s delay=%u", this, currentMtProxyDnsCacheKey.c_str(), delay);
    setTransportState(TransportState::WaitingGate, "dns_coalesce_wait");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::DnsCoalesceWait, now + delay, "dns_coalesce_wait");
    scheduleProxyHandshakeAdmissionTimer(delay, MT_PROXY_HANDSHAKE_TIMER_DNS_COALESCE, ipv6);
    return true;
}

MtProxyEndpointRecorder::Callbacks ConnectionSocket::mtProxyEndpointRecorderCallbacks() {
    MtProxyEndpointRecorder::Callbacks callbacks;
    callbacks.publishObservation = [this](const MtProxySocketObservation &observation) {
        publishMtProxySocketObservation(observation);
    };
    callbacks.setProxyCheckDiagnostic = [this](const std::string &diagnostic) {
        proxyCheckDiagnostic = diagnostic;
    };
    callbacks.setSuggestedReconnectHold = [this](uint32_t holdMs) {
        proxySuggestedReconnectHoldMs = holdMs;
    };
    callbacks.logInvariant = [this](const char *action, const char *reason) {
        logTransportInvariant(action, reason);
    };
    callbacks.logDebug = [](const std::string &message) {
        if (LOGS_ENABLED) {
            DEBUG_D("%s", message.c_str());
        }
    };
    return callbacks;
}

MtProxyEndpointRecorder::FailureContext ConnectionSocket::mtProxyEndpointFailureContext(const char *diagnostic, const char *reason) {
    MtProxyEndpointRecorder::FailureContext context;
    context.socketTag = this;
    context.endpointKey = currentMtProxyEndpointKey;
    context.recipeCacheKey = currentMtProxyRecipeCacheKey;
    context.networkEndpointKey = currentMtProxyNetworkEndpointKey;
    context.probeKey = currentMtProxyProbeKey;
    context.fakeTls = currentSecretIsFakeTls;
    context.allowedSniVariants = currentAllowedSniVariants;
    context.activationGeneration = proxyActivationGeneration;
    context.configGeneration = proxyConfigGeneration;
    context.ownerToken = mtProxyProbeLease.ownerToken();
    context.now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    context.recipe = currentMtProxyCompatibilityRecipe();
    context.recipeId = currentMtProxyRecipeId();
    context.recipeUsesGrease = currentMtProxyRecipeUsesGrease();
    context.recipeIsGreaseProbe = currentMtProxyRecipeIsGreaseProbe();
    context.classicFallbackAllowed = mtProxyClassicFallbackAllowed();
    context.diagnostic = diagnostic == nullptr ? "" : diagnostic;
    context.reason = reason == nullptr ? "unknown" : reason;
    context.responseBytes = bytesRead;
    context.responseSignature = mtProxyFailureResponseSignature(context.responseBytes, tempBuffer);
    context.connectionPatternMode = normalizeMtProxyConnectionPatternMode(currentConnectionPatternMode);
    context.connectionPatternName = mtProxyConnectionPatternModeName(context.connectionPatternMode);
    context.priority = proxyHandshakeAdmissionPriority;
    context.cursor.family = currentRecipeFamily;
    context.cursor.sniVariant = currentRecipeSniVariant;
    context.cursor.parserVariant = currentRecipeParserVariant;
    context.cursor.classicVariant = currentRecipeClassicVariant;
    context.recipeInput = currentMtProxyRecipeInput();
    return context;
}

MtProxyEndpointRecorder::SuccessContext ConnectionSocket::mtProxyEndpointSuccessContext(const char *reason) {
    MtProxyEndpointRecorder::SuccessContext context;
    context.socketTag = this;
    context.endpointKey = currentMtProxyEndpointKey;
    context.recipeCacheKey = currentMtProxyRecipeCacheKey;
    context.networkEndpointKey = currentMtProxyNetworkEndpointKey;
    context.probeKey = currentMtProxyProbeKey;
    context.fakeTls = currentSecretIsFakeTls;
    context.allowedSniVariants = currentAllowedSniVariants;
    context.activationGeneration = proxyActivationGeneration;
    context.configGeneration = proxyConfigGeneration;
    context.ownerToken = mtProxyProbeLease.ownerToken();
    context.now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    context.recipe = currentMtProxyCompatibilityRecipe();
    context.recipeId = currentMtProxyRecipeId();
    context.recipeUsesGrease = currentMtProxyRecipeUsesGrease();
    context.recipeIsGreaseProbe = currentMtProxyRecipeIsGreaseProbe();
    context.classicFallbackAllowed = mtProxyClassicFallbackAllowed();
    context.reason = reason == nullptr ? "unknown" : reason;
    return context;
}

MtProxyEndpointRecorder::ProbeBackoffContext ConnectionSocket::mtProxyEndpointProbeBackoffContext(uint32_t holdMs, uint32_t generation, const std::string &terminalPhase) {
    MtProxyEndpointRecorder::ProbeBackoffContext context;
    context.socketTag = this;
    context.endpointKey = currentMtProxyEndpointKey;
    context.recipeCacheKey = currentMtProxyRecipeCacheKey;
    context.networkEndpointKey = currentMtProxyNetworkEndpointKey;
    context.probeKey = currentMtProxyProbeKey;
    context.fakeTls = currentSecretIsFakeTls;
    context.allowedSniVariants = currentAllowedSniVariants;
    context.activationGeneration = proxyActivationGeneration;
    context.configGeneration = proxyConfigGeneration;
    context.ownerToken = mtProxyProbeLease.ownerToken();
    context.now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    context.recipe = currentMtProxyCompatibilityRecipe();
    context.recipeId = currentMtProxyRecipeId();
    context.recipeUsesGrease = currentMtProxyRecipeUsesGrease();
    context.recipeIsGreaseProbe = currentMtProxyRecipeIsGreaseProbe();
    context.classicFallbackAllowed = mtProxyClassicFallbackAllowed();
    context.holdMs = holdMs;
    context.generation = generation;
    context.terminalPhase = terminalPhase;
    return context;
}

void ConnectionSocket::closeMtProxyDnsBlockedZeroAddress(const std::string &host, const std::string &ip, const char *reason) {
    setWaitingForHostResolve("", "dns_blocked_zero_address");
    setMtProxyDnsResolveAttemptStarted(false, "dns_blocked_zero_address");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "dns_blocked_zero_address");
    setProxyEndpointDnsCoalesceReady(false, "dns_blocked_zero_address");
    proxyCheckDiagnostic = MtProxyPhase::DnsBlockedZeroAddress;
    MtProxySocketObservation observation;
    observation.phase = MtProxyPhase::DnsBlockedZeroAddress;
    observation.reason = reason != nullptr ? reason : "unknown";
    publishMtProxySocketObservation(observation);
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup dns_blocked_zero_address host=%s ip=%s reason=%s", this, host.c_str(), ip.c_str(), reason != nullptr ? reason : "unknown");
    closeSocket(1, -1);
}

bool ConnectionSocket::mtProxyEndpointUseCachedHostAddress(const std::string &host, bool *ipv6, bool *blockedZeroAddress) {
    if (blockedZeroAddress != nullptr) {
        *blockedZeroAddress = false;
    }
    if (!isCurrentMtProxyConnection() || currentMtProxyDnsCacheKey.empty()) {
        return false;
    }
    std::string cachedIpv4;
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    MtProxyEndpointPolicy::useCachedHostAddress(currentMtProxyDnsCacheKey, now, &cachedIpv4);
    if (mtProxyIsBlockedZeroAddress(cachedIpv4)) {
        if (blockedZeroAddress != nullptr) {
            *blockedZeroAddress = true;
        }
        closeMtProxyDnsBlockedZeroAddress(host, cachedIpv4, "dns_cache_hit");
        return false;
    }
    if (cachedIpv4.empty() || inet_pton(AF_INET, cachedIpv4.c_str(), &socketAddress.sin_addr.s_addr) != 1) {
        return false;
    }
    if (ipv6 != nullptr) {
        *ipv6 = false;
    }
    publishProxyConnectionStage("dns_cache_hit");
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup dns_cache_hit dns_key=%s host=%s ip=%s", this, currentMtProxyDnsCacheKey.c_str(), host.c_str(), cachedIpv4.c_str());
    return true;
}

void ConnectionSocket::mtProxyEndpointStoreResolvedAddress(const std::string &host, const std::string &ip) {
    if (!isCurrentMtProxyConnection() || currentMtProxyDnsCacheKey.empty() || ip.empty()) {
        return;
    }
    if (mtProxyIsBlockedZeroAddress(ip)) {
        closeMtProxyDnsBlockedZeroAddress(host, ip, "dns_cache_store");
        return;
    }
    struct in_addr parsedAddress;
    if (inet_pton(AF_INET, ip.c_str(), &parsedAddress.s_addr) != 1) {
        return;
    }
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    MtProxyEndpointPolicy::storeResolvedAddress(currentMtProxyDnsCacheKey, ip, now);
    publishProxyConnectionStage("dns_cache_store");
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup dns_cache_store dns_key=%s host=%s ip=%s", this, currentMtProxyDnsCacheKey.c_str(), host.c_str(), ip.c_str());
}

MtProxyAdaptivePolicy::RecipeInput ConnectionSocket::currentMtProxyRecipeInput() {
    MtProxyAdaptivePolicy::RecipeInput input;
    input.fakeTls = currentSecretIsFakeTls;
    input.endpointKey = currentMtProxyRecipeCacheKey.empty() ? currentMtProxyEndpointKey : currentMtProxyRecipeCacheKey;
    input.sni = currentClientHelloSni.empty() ? currentSecretDomain : currentClientHelloSni;
    input.originalSni = currentOriginalSecretDomain;
    input.sanitizedSni = currentSanitizedSecretDomain.empty() ? currentSecretDomain : currentSanitizedSecretDomain;
    input.lowercaseAsciiSni = currentLowercaseSecretDomain.empty() ? currentSecretDomain : currentLowercaseSecretDomain;
    input.noTrailingDotSni = currentNoTrailingDotSecretDomain.empty() ? currentSecretDomain : currentNoTrailingDotSecretDomain;
    input.punycodeSni = currentPunycodeSecretDomain;
    input.allowedSniVariants = currentAllowedSniVariants;
    input.useRecipeCursor = true;
    input.cursor.family = currentRecipeFamily;
    input.cursor.sniVariant = currentRecipeSniVariant;
    input.cursor.parserVariant = currentRecipeParserVariant;
    input.cursor.classicVariant = currentRecipeClassicVariant;
    input.forceNoGrease = !MtProxyAdaptivePolicy::profileUsesGrease(currentEffectiveProxyTlsProfile);
    input.probeGrease = false;
    input.greaseSupported = false;
    input.recipeLevel = 0;
    input.alternateProfileIndex = 0;
    input.clientHelloFragmentation = currentClientHelloFragmentation;
    input.configuredTlsProfile = currentProxyTlsProfile;
    input.effectiveTlsProfile = currentEffectiveProxyTlsProfile;
    input.serverHelloParserMode = currentServerHelloParserMode;
    input.connectionPatternMode = currentConnectionPatternMode;
    input.recordSizingMode = currentRecordSizingMode;
    input.timingMode = currentTimingMode;
    input.startupCoverMode = currentStartupCoverMode;
    return input;
}

MtProxyAdaptivePolicy::CompatibilityRecipe ConnectionSocket::currentMtProxyCompatibilityRecipe() {
    if (!currentSecretIsFakeTls || currentMtProxyRecipeCacheKey.empty()) {
        return MtProxyAdaptivePolicy::CompatibilityRecipe();
    }
    MtProxyAdaptivePolicy::RecipeInput input = currentMtProxyRecipeInput();
    input.endpointKey = currentMtProxyRecipeCacheKey;
    input.lastDiagnostic = MtProxyProbeCoordinator::lastRecipeDiagnosticForProbe(currentMtProxyProbeKey);
    MtProxyProbeCoordinator::GreaseProbeResult greaseProbe = MtProxyProbeCoordinator::readGreaseProbeState(currentMtProxyProbeKey);
    input.forceNoGrease = !greaseProbe.useGrease;
    input.probeGrease = greaseProbe.probe;
    input.greaseSupported = greaseProbe.supported;
    return MtProxyAdaptivePolicy::recipeForCursor(input, input.cursor);
}

std::string ConnectionSocket::currentMtProxyRecipeId() {
    if (!currentSecretIsFakeTls || currentMtProxyRecipeCacheKey.empty()) {
        return "";
    }
    return MtProxyAdaptivePolicy::recipeId(currentMtProxyCompatibilityRecipe());
}

std::string ConnectionSocket::mtProxyRecipeIdForCursor(const MtProxyAdaptivePolicy::RecipeCursor &cursor) {
    if (!currentSecretIsFakeTls || currentMtProxyRecipeCacheKey.empty()) {
        return "";
    }
    MtProxyAdaptivePolicy::RecipeInput input = currentMtProxyRecipeInput();
    input.endpointKey = currentMtProxyRecipeCacheKey;
    input.cursor = cursor;
    input.lastDiagnostic = MtProxyProbeCoordinator::lastRecipeDiagnosticForProbe(currentMtProxyProbeKey);
    MtProxyProbeCoordinator::GreaseProbeResult greaseProbe = MtProxyProbeCoordinator::readGreaseProbeState(currentMtProxyProbeKey);
    input.forceNoGrease = !greaseProbe.useGrease;
    input.probeGrease = greaseProbe.probe;
    input.greaseSupported = greaseProbe.supported;
    return MtProxyAdaptivePolicy::recipeId(MtProxyAdaptivePolicy::recipeForCursor(input, cursor));
}

bool ConnectionSocket::currentMtProxyRecipeUsesGrease() {
    return currentSecretIsFakeTls && MtProxyAdaptivePolicy::profileUsesGrease(currentEffectiveProxyTlsProfile);
}

bool ConnectionSocket::currentMtProxyRecipeIsGreaseProbe() {
    if (!currentMtProxyRecipeUsesGrease() || currentMtProxyRecipeCacheKey.empty()) {
        return false;
    }
    MtProxyProbeCoordinator::GreaseProbeResult greaseProbe = MtProxyProbeCoordinator::readGreaseProbeState(currentMtProxyProbeKey);
    return greaseProbe.probe;
}

bool ConnectionSocket::mtProxyClassicFallbackAllowed() {
    // ee secrets are SNI/HMAC-bound FakeTLS recipes; do not synthesize a classic secret from them.
    return !currentSecretIsFakeTls
           && currentSecretKind != nullptr
           && (strcmp(currentSecretKind, "legacy") == 0 || strcmp(currentSecretKind, "dd") == 0);
}

void ConnectionSocket::applyMtProxyPhaseAdaptiveRecipe() {
    if (!currentSecretIsFakeTls || currentMtProxyRecipeCacheKey.empty()) {
        return;
    }
    MtProxyAdaptivePolicy::RecipeCursor cursor = MtProxyProbeCoordinator::recipeCursorForProbe(currentMtProxyProbeKey);
    MtProxyProbeCoordinator::GreaseProbeResult greaseProbe = MtProxyProbeCoordinator::readGreaseProbeState(currentMtProxyProbeKey);
    MtProxyAdaptivePolicy::RecipeInput input = currentMtProxyRecipeInput();
    input.endpointKey = currentMtProxyRecipeCacheKey;
    input.sni = currentSecretDomain;
    input.cursor = cursor;
    input.forceNoGrease = !greaseProbe.useGrease;
    input.probeGrease = greaseProbe.probe;
    input.greaseSupported = greaseProbe.supported;
    input.lastDiagnostic = MtProxyProbeCoordinator::lastRecipeDiagnosticForProbe(currentMtProxyProbeKey);
    MtProxyHandshakePlan plan = mtProxyBuildHandshakePlan(input, cursor, currentMtProxyEndpointKey, currentMtProxyProbeKey);
    currentRecipeFamily = plan.cursor.family;
    currentRecipeSniVariant = plan.cursor.sniVariant;
    currentRecipeParserVariant = plan.cursor.parserVariant;
    currentRecipeClassicVariant = plan.cursor.classicVariant;
    currentClientHelloFragmentation = plan.clientHelloFragmentation;
    currentEffectiveProxyTlsProfile = plan.tlsProfile;
    currentServerHelloParserMode = plan.serverHelloParserMode;
    currentClientHelloSni = plan.clientHelloSni;
    currentConnectionPatternMode = plan.recipe.connectionPatternMode;
    currentRecordSizingMode = plan.recordSizingMode;
    currentTimingMode = plan.timingMode;
    currentStartupCoverMode = plan.startupCoverMode;
    publishProxyConnectionStage("phase_adaptive_recipe");
    const MtProxyAdaptivePolicy::CompatibilityRecipe &descriptor = plan.recipe;
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup phase_adaptive_recipe key=%s recipe_key=%s family=%s sni_variant=%s parser_variant=%s classic_variant=%s last=%s client_hello_sni=%s fragment=%d effective_profile=%s connection_pattern=%s record_sizing=%d timing=%d startup_cover=%d recipe=%s recipe_id=%s server_hello_parser=%s grease_probe=%d grease_supported=%d grease_rejected=%d experimental_no_sni=%d cursor_generation=%u", this, currentMtProxyEndpointKey.c_str(), currentMtProxyRecipeCacheKey.c_str(), descriptor.familyName.c_str(), descriptor.sniVariantName.c_str(), descriptor.parserVariantName.c_str(), descriptor.classicVariantName.c_str(), input.lastDiagnostic.c_str(), currentClientHelloSni.empty() ? "none" : currentClientHelloSni.c_str(), currentClientHelloFragmentation, mtProxyTlsProfileName(currentEffectiveProxyTlsProfile), mtProxyConnectionPatternModeName(currentConnectionPatternMode), currentRecordSizingMode, currentTimingMode, currentStartupCoverMode, plan.recipeId.c_str(), plan.recipeId.c_str(), mtProxyServerHelloParserName(currentServerHelloParserMode), plan.greaseProbe ? 1 : 0, plan.greaseSupported ? 1 : 0, greaseProbe.rejected ? 1 : 0, descriptor.experimentalNoSni ? 1 : 0, plan.cursor.generation);
}

void ConnectionSocket::markProxyHandshakeClientHelloSent() {
    if (!proxyHandshakeAdmissionActive || proxyHandshakeAdmissionKey.empty()) {
        return;
    }
    proxyHandshakeClientHelloSentTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    scheduleProxyHandshakeAdmissionTimer((uint32_t) MT_PROXY_HANDSHAKE_FREEZE_TIMEOUT_MS, MT_PROXY_HANDSHAKE_TIMER_FREEZE, proxyHandshakeAdmissionIpv6);
}

bool ConnectionSocket::didPauseDuringProxyServerHelloWait(int64_t now) {
    if (proxyHandshakeClientHelloSentTime == 0) {
        return false;
    }
    int64_t pauseTime = ConnectionsManager::getInstance(instanceNum).lastMonotonicPauseTime;
    return pauseTime != 0 && pauseTime >= proxyHandshakeClientHelloSentTime && pauseTime <= now;
}

void ConnectionSocket::markProxyHandshakeFreezeIfNeeded() {
    if (!proxyHandshakeAdmissionActive || proxyHandshakeClientHelloSentTime == 0 || proxyAuthState != 11) {
        return;
    }
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    int64_t elapsed = now - proxyHandshakeClientHelloSentTime;
    if (elapsed >= MT_PROXY_HANDSHAKE_FREEZE_TIMEOUT_MS) {
        bool pausedDuringHandshake = didPauseDuringProxyServerHelloWait(now);
        int64_t pauseTime = ConnectionsManager::getInstance(instanceNum).lastMonotonicPauseTime;
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup faketls_server_hello_wait_timeout connection_pattern=%s key=%s elapsed=%ld background_pause=%d pause_age_ms=%ld", this, mtProxyConnectionPatternModeName(currentConnectionPatternMode), proxyHandshakeAdmissionKey.c_str(), (long) elapsed, pausedDuringHandshake ? 1 : 0, pausedDuringHandshake ? (long) (now - pauseTime) : -1L);
        releaseProxyHandshakeAdmission(false, pausedDuringHandshake ? "background_handshake_aborted" : "freeze_timeout");
        if (MT_PROXY_HANDSHAKE_CLOSE_ON_FREEZE_ENABLED) {
            if (pausedDuringHandshake) {
                proxyCheckDiagnostic = "background_handshake_aborted";
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup background_handshake_aborted elapsed=%ld pause_age_ms=%ld", this, (long) elapsed, (long) (now - pauseTime));
            } else if (serverHelloHmacMismatchObserved) {
                proxyCheckDiagnostic = MtProxyPhase::ServerHelloHmacMismatch;
                tlsHashMismatch = true;
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup server_hello_hmac_timeout bytes=%zu", this, bytesRead);
            } else if (bytesRead == 0) {
                proxyCheckDiagnostic = MtProxyPhase::FaketlsServerHelloWaitTimeout;
            } else {
                logMtProxyTlsAfterClientHello(bytesRead);
                proxyCheckDiagnostic = classifyMtProxyPostClientHelloResponse(bytesRead);
            }
            if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup server_hello_timeout_close elapsed=%ld", this, (long) elapsed);
            closeSocket(1, ETIMEDOUT);
        }
    }
}

void ConnectionSocket::markProxyServerHelloHmacTimeoutIfNeeded() {
    if (!serverHelloHmacMismatchObserved || serverHelloHmacMismatchTime == 0 || proxyAuthState != 11) {
        return;
    }
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    int64_t elapsed = now - serverHelloHmacMismatchTime;
    if (elapsed >= MT_PROXY_SERVER_HELLO_HMAC_WAIT_MS) {
        proxyCheckDiagnostic = MtProxyPhase::ServerHelloHmacMismatch;
        tlsHashMismatch = true;
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup server_hello_hmac_timeout bytes=%zu elapsed=%ld", this, bytesRead, (long) elapsed);
        closeSocket(1, ETIMEDOUT);
    }
}

const char *ConnectionSocket::getProxyCheckDiagnostic() {
    return proxyCheckDiagnostic.empty() ? "unknown_fail" : proxyCheckDiagnostic.c_str();
}

bool ConnectionSocket::isProxyCloseDiagnosticSuppressed() {
    return proxyCloseDiagnosticSuppressed;
}

bool ConnectionSocket::consumeWssFrontFastFailure() {
    const bool fast = wssFrontFastFailure;
    wssFrontFastFailure = false;
    return fast;
}

uint32_t ConnectionSocket::consumeSuggestedReconnectHoldMs() {
    uint32_t hold = proxySuggestedReconnectHoldMs;
    proxySuggestedReconnectHoldMs = 0;
    return hold;
}

bool ConnectionSocket::isClosingOrClosedForWrites() const {
    return socketDeadForWrites
            || socketCloseNotified
            || currentTransportState == TransportState::Closing;
}

const char *ConnectionSocket::transportStateName(TransportState state) {
    return stateMachine.lifecycleName(state);
}

bool ConnectionSocket::isAllowedTransportTransition(TransportState previous, TransportState next) {
    return stateMachine.isAllowedTransition(previous, next);
}

void ConnectionSocket::setTransportState(TransportState next, const char *reason) {
    if (currentTransportState == next) {
        return;
    }
    const char *previous = transportStateName(currentTransportState);
    if (!isAllowedTransportTransition(currentTransportState, next)) {
        logTransportInvariant("setTransportState", "invalid_transition");
    }
    stateMachine.setLifecycle(next);
    if (NETWORK_DEBUG_LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport state_change from=%s to=%s reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, previous, transportStateName(next), reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

const char *ConnectionSocket::proxyAuthStateName(uint8_t state) {
    switch (state) {
        case 0:
            return "ready";
        case 1:
            return "socks_method_send";
        case 2:
            return "socks_method_wait";
        case 3:
            return "socks_auth_send";
        case 4:
            return "socks_auth_wait";
        case 5:
            return "socks_connect_send";
        case 6:
            return "socks_connect_wait";
        case 10:
            return "faketls_prepare";
        case 11:
            return "faketls_client_hello";
        default:
            return "unknown";
    }
}

bool ConnectionSocket::isAllowedProxyAuthTransition(uint8_t previous, uint8_t next) {
    if (previous == next) {
        return true;
    }
    if (next == 0) {
        return true;
    }
    struct ProxyAuthTransitionRule {
        uint8_t previous;
        uint8_t next;
    };
    static const ProxyAuthTransitionRule allowedTransitions[] = {
            {0, 1},
            {0, 10},
            {1, 2},
            {2, 3},
            {2, 5},
            {3, 4},
            {4, 5},
            {5, 6},
            {10, 11},
    };
    for (const ProxyAuthTransitionRule &rule : allowedTransitions) {
        if (rule.previous == previous && rule.next == next) {
            return true;
        }
    }
    return false;
}

void ConnectionSocket::setProxyAuthState(uint8_t next, const char *reason) {
    if (proxyAuthState == next) {
        return;
    }
    const char *previous = proxyAuthStateName(proxyAuthState);
    if (!isAllowedProxyAuthTransition(proxyAuthState, next)) {
        logTransportInvariant("setProxyAuthState", "invalid_transition");
    }
    stateMachine.setProxyAuthState(next);
    if (NETWORK_DEBUG_LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport proxy_state_change from=%s to=%s reason=%s proxy_state_from=%s proxy_state_to=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, previous, proxyAuthStateName(next), reason != nullptr ? reason : "unknown", previous, proxyAuthStateName(next), transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

const char *ConnectionSocket::tlsStateName(int8_t state) {
    switch (state) {
        case 0:
            return "plain_or_inactive";
        case 1:
            return "faketls_ready";
        case 2:
            return "faketls_appdata";
        default:
            return "unknown";
    }
}

bool ConnectionSocket::isAllowedTlsStateTransition(int8_t previous, int8_t next) {
    if (previous == next) {
        return true;
    }
    if (next == 0) {
        return true;
    }
    struct TlsStateTransitionRule {
        int8_t previous;
        int8_t next;
    };
    static const TlsStateTransitionRule allowedTransitions[] = {
            {0, 1},
            {1, 2},
    };
    for (const TlsStateTransitionRule &rule : allowedTransitions) {
        if (rule.previous == previous && rule.next == next) {
            return true;
        }
    }
    return false;
}

void ConnectionSocket::setTlsState(int8_t next, const char *reason) {
    if (tlsState == next) {
        return;
    }
    const char *previous = tlsStateName(tlsState);
    if (!isAllowedTlsStateTransition(tlsState, next)) {
        logTransportInvariant("setTlsState", "invalid_transition");
    }
    stateMachine.setTlsState(next);
    if (NETWORK_DEBUG_LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport tls_state_change from=%s to=%s reason=%s tls_state_from=%s tls_state_to=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, previous, tlsStateName(next), reason != nullptr ? reason : "unknown", previous, tlsStateName(next), transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::logTransportSnapshot(const char *event, const char *reason) {
    if (isCurrentDirectConnection()) {
        return;
    }
    if (NETWORK_DEBUG_LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport snapshot event=%s reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, event != nullptr ? event : "unknown", reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::logTransportInvariant(const char *action, const char *reason) {
    if (isCurrentDirectConnection()) {
        return;
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport transport_invariant action=%s reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, action != nullptr ? action : "unknown", reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

const ConnectionSocket::TransportActionRule *ConnectionSocket::findTransportActionRule(const char *action) {
    return stateMachine.findActionRule(action);
}

bool ConnectionSocket::isTransportStateAllowedForAction(const char *action) {
    return findTransportActionRule(action) != nullptr;
}

bool ConnectionSocket::checkTransportActionRequirements(const char *action) {
    // A disabled proxy means stock tgnet semantics. Direct sockets still use
    // the syscall wrapper, but none of the MTProxy lifecycle policy can veto
    // their socket, epoll, notification, receive, or write operations.
    if (isCurrentDirectConnection()) {
        return true;
    }
    const TransportActionRule *rule = findTransportActionRule(action);
    if (rule == nullptr) {
        logTransportInvariant(action, "invalid_state");
        return false;
    }
    if (rule->socketPolicy == TransportSocketPolicy::LiveEpoll && !canUseLiveEpollSocket(action)) {
        return false;
    }
    if (rule->socketPolicy == TransportSocketPolicy::NoSocket) {
        if (socketFd >= 0) {
            logTransportInvariant(action, "socket_already_open");
            return false;
        }
        if (epollRegistered) {
            logTransportInvariant(action, "epoll_already_registered");
            return false;
        }
    }
    if (rule->socketPolicy == TransportSocketPolicy::OpenWithoutEpoll) {
        if (socketFd < 0) {
            logTransportInvariant(action, "socket_closed");
            return false;
        }
        if (epollRegistered) {
            logTransportInvariant(action, "epoll_already_registered");
            return false;
        }
    }
    if (rule->expectedProxyAuthState >= 0 && proxyAuthState != (uint8_t) rule->expectedProxyAuthState) {
        logTransportInvariant(action, "invalid_proxy_state");
        return false;
    }
    if (rule->expectedTlsState >= 0 && tlsState != rule->expectedTlsState) {
        logTransportInvariant(action, "invalid_tls_state");
        return false;
    }
    if (rule->requireWssTransport) {
        if (!currentTransportWss) {
            logTransportInvariant(action, "not_wss");
            return false;
        }
        if (currentWssTransport == nullptr) {
            logTransportInvariant(action, "missing_transport");
            return false;
        }
    }
    if (rule->requireWssReady && (currentWssTransport == nullptr || !currentWssTransport->isReady())) {
        logTransportInvariant(action, "wss_not_ready");
        return false;
    }
    return true;
}

void ConnectionSocket::setSocketFd(int fd, const char *reason) {
    int previousOpen = socketFd >= 0 ? 1 : 0;
    if (!stateMachine.setSocketFd(fd)) {
        return;
    }
    if (NETWORK_DEBUG_LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport socket_fd_state_change open=%d previous_open=%d reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, socketFd >= 0 ? 1 : 0, previousOpen, reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setEpollRegistered(bool registered, const char *reason) {
    if (!stateMachine.setEpollRegistered(registered)) {
        return;
    }
    if (NETWORK_DEBUG_LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport epoll_registration_state_change registered=%d reason=%s epoll_registered=%d transport_state=%s admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, registered ? 1 : 0, reason != nullptr ? reason : "unknown", epollRegistered ? 1 : 0, transportStateName(currentTransportState), proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

bool ConnectionSocket::canCreateSocket(const char *action) {
    return checkTransportActionRequirements(action);
}

bool ConnectionSocket::canUseLiveEpollSocket(const char *action) {
    if (socketFd < 0) {
        logTransportInvariant(action, "socket_closed");
        return false;
    }
    if (!epollRegistered) {
        logTransportInvariant(action, "epoll_not_registered");
        return false;
    }
    return true;
}

bool ConnectionSocket::canModifyEpollWriteInterest(const char *action) {
    return checkTransportActionRequirements(action);
}

bool ConnectionSocket::canSendPendingClientHello() {
    return checkTransportActionRequirements("sendPendingClientHello");
}

bool ConnectionSocket::canSendPendingTlsFrame() {
    return checkTransportActionRequirements("sendPendingTlsFrame");
}

bool ConnectionSocket::canSendSocksHandshakeFrame(const char *action, uint8_t expectedProxyAuthState) {
    const TransportActionRule *rule = findTransportActionRule(action);
    if (rule != nullptr && rule->expectedProxyAuthState >= 0 && rule->expectedProxyAuthState != expectedProxyAuthState) {
        logTransportInvariant(action, "proxy_state_policy_mismatch");
        return false;
    }
    return checkTransportActionRequirements(action);
}

bool ConnectionSocket::canSendPlainMtProtoPayload() {
    return checkTransportActionRequirements("sendPlainMtProtoPayload");
}

bool ConnectionSocket::canStartTcpConnect() {
    return checkTransportActionRequirements("connect");
}

bool ConnectionSocket::canRegisterEpollSocket() {
    return checkTransportActionRequirements("epoll_ctl_add");
}

bool ConnectionSocket::canConfigureOpenSocket() {
    return checkTransportActionRequirements("configure_socket");
}

bool ConnectionSocket::canCheckSocketError() {
    return checkTransportActionRequirements("checkSocketError");
}

bool ConnectionSocket::canProcessEpollEvent() {
    return checkTransportActionRequirements("onEvent");
}

void ConnectionSocket::checkCloseSocketAction(const char *action) {
    checkTransportActionRequirements(action);
}

bool ConnectionSocket::canUnregisterEpollSocket() {
    return checkTransportActionRequirements("epoll_ctl_del");
}

bool ConnectionSocket::canCloseNativeSocket() {
    return checkTransportActionRequirements("close_native_socket");
}

void ConnectionSocket::setProxyHandshakeAdmissionState(int8_t queued, int8_t published, int8_t active, int8_t ready, const char *reason) {
    bool nextQueued = queued >= 0 ? queued != 0 : proxyHandshakeAdmissionQueued;
    bool nextPublished = published >= 0 ? published != 0 : proxyHandshakeAdmissionQueuePublished;
    bool nextActive = active >= 0 ? active != 0 : proxyHandshakeAdmissionActive;
    bool nextReady = ready >= 0 ? ready != 0 : proxyHandshakeAdmissionReady;
    if (proxyHandshakeAdmissionQueued == nextQueued
            && proxyHandshakeAdmissionQueuePublished == nextPublished
            && proxyHandshakeAdmissionActive == nextActive
            && proxyHandshakeAdmissionReady == nextReady) {
        return;
    }
    proxyHandshakeAdmissionQueued = nextQueued;
    proxyHandshakeAdmissionQueuePublished = nextPublished;
    proxyHandshakeAdmissionActive = nextActive;
    proxyHandshakeAdmissionReady = nextReady;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport admission_state_change queued=%d published=%d active=%d ready=%d reason=%s admission_active=%d admission_queued=%d transport_state=%s epoll_registered=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, proxyHandshakeAdmissionQueued ? 1 : 0, proxyHandshakeAdmissionQueuePublished ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionReady ? 1 : 0, reason != nullptr ? reason : "unknown", proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::checkProxyHandshakeAdmissionRelease(bool succeeded, const char *reason) {
    if (!proxyHandshakeAdmissionActive && !proxyHandshakeAdmissionQueued) {
        return;
    }
    if (checkTransportActionRequirements("releaseProxyHandshakeAdmission")) {
        return;
    }
    logTransportInvariant("releaseProxyHandshakeAdmission", succeeded ? "unexpected_success_state" : "unexpected_failure_state");
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport admission_release_invariant reason=%s success=%d transport_state=%s admission_active=%d admission_queued=%d", this, reason != nullptr ? reason : "unknown", succeeded ? 1 : 0, transportStateName(currentTransportState), proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0);
    }
}

void ConnectionSocket::setProxyEndpointTcpConnectGateState(int8_t active, int8_t ready, int8_t published, const char *reason) {
    bool nextActive = active >= 0 ? active != 0 : proxyEndpointTcpConnectActive;
    bool nextReady = ready >= 0 ? ready != 0 : proxyEndpointTcpConnectReady;
    bool nextPublished = published >= 0 ? published != 0 : proxyEndpointTcpConnectGatePublished;
    if (proxyEndpointTcpConnectActive == nextActive
            && proxyEndpointTcpConnectReady == nextReady
            && proxyEndpointTcpConnectGatePublished == nextPublished) {
        return;
    }
    proxyEndpointTcpConnectActive = nextActive;
    proxyEndpointTcpConnectReady = nextReady;
    proxyEndpointTcpConnectGatePublished = nextPublished;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport tcp_connect_gate_state_change active=%d ready=%d published=%d reason=%s tcp_gate_active=%d transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, proxyEndpointTcpConnectActive ? 1 : 0, proxyEndpointTcpConnectReady ? 1 : 0, proxyEndpointTcpConnectGatePublished ? 1 : 0, reason != nullptr ? reason : "unknown", proxyEndpointTcpConnectActive ? 1 : 0, transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setProxyEndpointBackoffReady(bool ready, const char *reason) {
    if (proxyEndpointBackoffReady == ready) {
        return;
    }
    proxyEndpointBackoffReady = ready;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport endpoint_backoff_ready_state_change ready=%d reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, proxyEndpointBackoffReady ? 1 : 0, reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setProxyEndpointDnsCoalesceReady(bool ready, const char *reason) {
    if (proxyEndpointDnsCoalesceReady == ready) {
        return;
    }
    proxyEndpointDnsCoalesceReady = ready;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport dns_coalesce_ready_state_change ready=%d reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, proxyEndpointDnsCoalesceReady ? 1 : 0, reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setAdjustWriteOpAfterResolve(bool pending, const char *reason) {
    if (adjustWriteOpAfterResolve == pending) {
        return;
    }
    adjustWriteOpAfterResolve = pending;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport write_after_resolve_state_change pending=%d reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, adjustWriteOpAfterResolve ? 1 : 0, reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setAdjustWriteOpAfterPreTcpGate(bool pending, const char *reason) {
    if (adjustWriteOpAfterPreTcpGate == pending) {
        return;
    }
    adjustWriteOpAfterPreTcpGate = pending;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport write_after_pre_tcp_gate_state_change pending=%d reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, adjustWriteOpAfterPreTcpGate ? 1 : 0, reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setMtProxyTcpConnectAttemptStarted(bool started, const char *reason) {
    if (startupTimeline.tcpConnectAttemptStarted() == started) {
        return;
    }
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    if (started) {
        startupTimeline.beginTcpConnect(now, timeout);
        lastEventTime = now;
    } else {
        startupTimeline.finishTcpConnect();
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport tcp_connect_attempt_started_state_change started=%d reason=%s tcp_start_ms=%lld tcp_deadline_ms=%lld transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, startupTimeline.tcpConnectAttemptStarted() ? 1 : 0, reason != nullptr ? reason : "unknown", (long long) startupTimeline.tcpConnectStartTimeMs(), (long long) startupTimeline.tcpConnectDeadlineMs(), transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setMtProxyDnsResolveAttemptStarted(bool started, const char *reason) {
    if (startupTimeline.dnsResolveAttemptStarted() == started) {
        return;
    }
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    if (started) {
        startupTimeline.beginDnsResolve(now, timeout);
    } else {
        startupTimeline.finishDnsResolve();
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport dns_resolve_attempt_started_state_change started=%d reason=%s dns_start_ms=%lld dns_deadline_ms=%lld transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, startupTimeline.dnsResolveAttemptStarted() ? 1 : 0, reason != nullptr ? reason : "unknown", (long long) startupTimeline.dnsResolveStartTimeMs(), (long long) startupTimeline.dnsResolveDeadlineMs(), transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setMtProxyPreTcpWaitPhase(MtProxyStartupPhase phase, int64_t deadlineMs, const char *reason) {
    MtProxyStartupPhase previousPhase = startupTimeline.phase();
    int64_t previousDeadline = startupTimeline.localWaitDeadlineMs();
    if (phase == MtProxyStartupPhase::None) {
        startupTimeline.finishLocalWait();
    } else {
        startupTimeline.beginLocalWait(phase, deadlineMs);
    }
    if (previousPhase == startupTimeline.phase() && previousDeadline == startupTimeline.localWaitDeadlineMs()) {
        return;
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport pre_tcp_wait_state_change phase=%s deadline_ms=%lld reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, startupTimeline.phaseName(), (long long) startupTimeline.localWaitDeadlineMs(), reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::finishMtProxyPreTcpWait(const char *reason) {
    if (!isCurrentMtProxyConnection()) {
        return;
    }
    startupTimeline.finishLocalWait();
    proxyHandshakeAdmissionTimerMode = 0;
    proxyHandshakeAdmissionTimerGeneration = proxyHandshakeAdmissionGeneration;
    proxyHandshakeAdmissionGeneration++;
    if (proxyHandshakeAdmissionTimer != nullptr) {
        proxyHandshakeAdmissionTimer->stop();
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup pre_tcp_wait_finished reason=%s generation=%u transport_state=%s epoll_registered=%d tcp_started=%d", this, reason != nullptr ? reason : "unknown", proxyHandshakeAdmissionGeneration, transportStateName(currentTransportState), epollRegistered ? 1 : 0, startupTimeline.tcpConnectAttemptStarted() ? 1 : 0);
    }
}

MtProxyStartupTimerKind ConnectionSocket::mtProxyStartupTimerKindForMode(int32_t mode) {
    switch (mode) {
        case MT_PROXY_HANDSHAKE_TIMER_ADMISSION:
            return MtProxyStartupTimerKind::Admission;
        case MT_PROXY_HANDSHAKE_TIMER_HOST_RESOLVE:
            return MtProxyStartupTimerKind::HostResolveAdmission;
        case MT_PROXY_HANDSHAKE_TIMER_ENDPOINT_BACKOFF:
            return MtProxyStartupTimerKind::EndpointBackoff;
        case MT_PROXY_HANDSHAKE_TIMER_DNS_COALESCE:
            return MtProxyStartupTimerKind::DnsCoalesce;
        case MT_PROXY_HANDSHAKE_TIMER_TCP_CONNECT_GATE:
            return MtProxyStartupTimerKind::TcpConnectGate;
        default:
            return MtProxyStartupTimerKind::None;
    }
}

bool ConnectionSocket::canRunMtProxyPreTcpTimer(MtProxyStartupTimerKind expectedKind, uint32_t timerGeneration) {
    MtProxyStartupTimerDecision decision = startupTimeline.canRunPreTcpTimer(expectedKind,
            timerGeneration,
            proxyHandshakeAdmissionGeneration,
            mtProxyStartupTimerKindForMode(proxyHandshakeAdmissionTimerMode),
            socketFd >= 0,
            currentTransportState == TransportState::WaitingGate,
            epollRegistered);
    if (decision.canRun) {
        return true;
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup pre_tcp_timer_ignored reason=%s mode=%s timer_mode=%s generation=%u current_generation=%u transport_state=%s epoll_registered=%d dns_started=%d tcp_started=%d socket_fd=%d", this, decision.ignoreReason != nullptr ? decision.ignoreReason : "unknown", MtProxyStartupTimeline::timerKindName(expectedKind), MtProxyStartupTimeline::timerKindName(mtProxyStartupTimerKindForMode(proxyHandshakeAdmissionTimerMode)), timerGeneration, proxyHandshakeAdmissionGeneration, transportStateName(currentTransportState), epollRegistered ? 1 : 0, startupTimeline.dnsResolveAttemptStarted() ? 1 : 0, startupTimeline.tcpConnectAttemptStarted() ? 1 : 0, socketFd);
    }
    return false;
}

void ConnectionSocket::classifyMtProxyPreTcpTimeoutDiagnostic(const char *reason) {
    if (!isCurrentMtProxyConnection()) {
        return;
    }
    if (currentTransportState != TransportState::Prepared && currentTransportState != TransportState::WaitingGate && currentTransportState != TransportState::TcpConnecting) {
        return;
    }
    std::string previousDiagnostic = proxyCheckDiagnostic;
    const char *diagnostic = startupTimeline.terminalDiagnostic(mtproxySocketConnectedLogged);
    if (diagnostic != nullptr && diagnostic[0] != '\0') {
        proxyCheckDiagnostic = diagnostic;
    }
    if (previousDiagnostic == proxyCheckDiagnostic) {
        return;
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup pre_tcp_timeout_diagnostic phase=%s reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, proxyCheckDiagnostic.c_str(), reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

std::string ConnectionSocket::deriveMtProxyTerminalDiagnostic(int32_t reason, int32_t error) {
    if (!isCurrentMtProxyConnection() || reason == 0) {
        return proxyCheckDiagnostic;
    }
    // Pre-I/O terminal verdicts (handshake_profiles_exhausted, the FakeTLS
    // terminal budget phases, DNS/secret verdicts) must survive the close
    // path; the decision itself lives in the module so it is host-compiled.
    // See MtProxyPhase::deriveTerminalDiagnostic + isPreIoTerminalVerdict.
    MtProxyPhase::TerminalDiagnosticInput terminalInput;
    terminalInput.currentDiagnostic = proxyCheckDiagnostic.c_str();
    terminalInput.timeline = &startupTimeline;
    terminalInput.socketConnectedLogged = mtproxySocketConnectedLogged;
    terminalInput.closeReason = reason;
    terminalInput.socketError = error;
    MtProxyPhase::TerminalDiagnosticResult terminalResult = MtProxyPhase::deriveTerminalDiagnostic(terminalInput);
    if (terminalResult.timelineDerived) {
        classifyMtProxyPreTcpTimeoutDiagnostic("derive_terminal");
    }
    return terminalResult.diagnostic;
}

void ConnectionSocket::setMtProxySocketConnectedLogged(bool logged, const char *reason) {
    if (mtproxySocketConnectedLogged == logged) {
        return;
    }
    mtproxySocketConnectedLogged = logged;
    if (logged) {
        startupTimeline.finishTcpConnect();
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport socket_connected_logged_state_change logged=%d reason=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, mtproxySocketConnectedLogged ? 1 : 0, reason != nullptr ? reason : "unknown", transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

bool ConnectionSocket::canStartHostResolve() {
    if (waitingForHostResolve.empty()) {
        logTransportInvariant("host_resolve_start", "no_pending_host");
        return false;
    }
    return checkTransportActionRequirements("host_resolve_start");
}

void ConnectionSocket::checkHostResolveCallback(const std::string &host) {
    if (waitingForHostResolve != host) {
        return;
    }
    if (!checkTransportActionRequirements("host_resolve_callback")) {
        logTransportInvariant("host_resolve_callback", "invalid_state");
        if (LOGS_ENABLED) {
            DEBUG_D("connection(%p) mtproxy_transport host_resolve_callback_invariant host=%s transport_state=%s admission_active=%d admission_queued=%d waiting_resolve=%d", this, host.c_str(), transportStateName(currentTransportState), proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1);
        }
    }
}

void ConnectionSocket::setWaitingForHostResolve(const std::string &host, const char *reason) {
    if (waitingForHostResolve == host) {
        return;
    }
    waitingForHostResolve = host;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport host_resolve_state_change waiting=%d reason=%s waiting_resolve=%d host_len=%zu transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d proxy_state=%d tls_state=%d", this, waitingForHostResolve.empty() ? 0 : 1, reason != nullptr ? reason : "unknown", waitingForHostResolve.empty() ? 0 : 1, waitingForHostResolve.size(), transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, (int) proxyAuthState, (int) tlsState);
    }
}

bool ConnectionSocket::canNotifyConnected(const char *action) {
    if (!checkTransportActionRequirements(action)) {
        return false;
    }
    if (onConnectedSent) {
        logTransportInvariant(action, "already_notified");
        return false;
    }
    return true;
}

void ConnectionSocket::setSocketCloseNotified(bool notified, const char *reason) {
    if (socketCloseNotified == notified) {
        return;
    }
    socketCloseNotified = notified;
    if (NETWORK_DEBUG_LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport socket_close_notify_state_change notified=%d reason=%s close_notified=%d transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, notified ? 1 : 0, reason != nullptr ? reason : "unknown", socketCloseNotified ? 1 : 0, transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

void ConnectionSocket::setConnectedNotified(bool sent, const char *reason) {
    if (onConnectedSent == sent) {
        return;
    }
    onConnectedSent = sent;
    if (NETWORK_DEBUG_LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport connected_notify_state_change sent=%d reason=%s connected_notified=%d transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, sent ? 1 : 0, reason != nullptr ? reason : "unknown", onConnectedSent ? 1 : 0, transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
    }
}

bool ConnectionSocket::canDeliverReceivedData(const char *action) {
    return checkTransportActionRequirements(action);
}

bool ConnectionSocket::canSendWssFrame() {
    return checkTransportActionRequirements("sendWssFrame");
}

bool ConnectionSocket::canQueueOutboundBuffer(const char *action) {
    if (isCurrentDirectConnection()) {
        return true;
    }
    if (isClosingOrClosedForWrites()) {
        logTransportInvariant(action, "dead_for_writes");
        if (LOGS_ENABLED) {
            DEBUG_D("connection(%p) mtproxy_transport write_suppressed_dead_connection action=%s phase=%s transport_state=%s close_notified=%d dead_for_writes=%d", this, action != nullptr ? action : "unknown", proxyCheckDiagnostic.c_str(), transportStateName(currentTransportState), socketCloseNotified ? 1 : 0, socketDeadForWrites ? 1 : 0);
        }
        return false;
    }
    return checkTransportActionRequirements(action);
}

bool ConnectionSocket::canSendRawSocketBytes(const char *action) {
    return checkTransportActionRequirements(action);
}

bool ConnectionSocket::canReceiveRawSocketBytes() {
    return checkTransportActionRequirements("raw_socket_recv");
}

void ConnectionSocket::markConnectionDeadForWrites(const char *reason) {
    if (socketDeadForWrites) {
        return;
    }
    socketDeadForWrites = true;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_transport dead_for_writes reason=%s phase=%s transport_state=%s close_notified=%d", this, reason != nullptr ? reason : "unknown", proxyCheckDiagnostic.c_str(), transportStateName(currentTransportState), socketCloseNotified ? 1 : 0);
    }
}

void ConnectionSocket::clearPendingClientHello() {
    if (pendingClientHello != nullptr) {
        delete pendingClientHello;
        pendingClientHello = nullptr;
    }
    pendingClientHelloSize = 0;
    pendingClientHelloOffset = 0;
    pendingClientHelloFragmentTarget = 0;
    pendingClientHelloFragmentIndex = 0;
    pendingClientHelloFragmentCount = 0;
    pendingClientHelloNextWriteTime = 0;
}

bool ConnectionSocket::buildPendingClientHello(uint32_t size) {
    if (pendingClientHello != nullptr || size == 0) {
        return false;
    }
    pendingClientHelloSize = size;
    pendingClientHelloOffset = 0;
    pendingClientHello = new ByteArray(size);
    std::memcpy(pendingClientHello->bytes, tempBuffer->bytes, size);
    if (currentClientHelloFragmentation == MT_PROXY_CLIENT_HELLO_FRAGMENTATION_SOFT && size >= 384) {
        uint32_t maxFirst = std::min<uint32_t>(768, size - 96);
        uint32_t minFirst = std::min<uint32_t>(224, maxFirst);
        uint32_t range = maxFirst > minFirst ? maxFirst - minFirst + 1 : 1;
        pendingClientHelloFragmentTarget = minFirst + secureRandomBounded(range);
        pendingClientHelloFragmentCount = 2;
        pendingClientHelloFragmentIndex = 0;
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup client_hello_fragment_plan mode=soft total=%u first=%u fragments=%u", this, size, pendingClientHelloFragmentTarget, pendingClientHelloFragmentCount);
    }
    return true;
}

bool ConnectionSocket::sendPendingClientHelloFragment(uint32_t limit) {
    if (!canSendRawSocketBytes("raw_client_hello_send")) {
        return false;
    }
    while (pendingClientHello != nullptr && pendingClientHelloOffset < limit) {
        ssize_t sentLength = stateMachine.sendBytes(pendingClientHello->bytes + pendingClientHelloOffset, limit - pendingClientHelloOffset, 0);
        if (sentLength < 0) {
            int err = errno;
            if (err == EINTR) {
                continue;
            }
            if (err == EAGAIN || err == EWOULDBLOCK) {
                adjustWriteOp();
                return true;
            }
            if (LOGS_ENABLED) DEBUG_E("connection(%p) ClientHello pending send failed errno=%d", this, err);
            closeSocket(1, -1);
            return false;
        }
        if (sentLength == 0) {
            adjustWriteOp();
            return true;
        }
        pendingClientHelloOffset += (uint32_t) sentLength;
        lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
        if (pendingClientHelloOffset < pendingClientHelloSize && LOGS_ENABLED) {
            DEBUG_D("connection(%p) mtproxy_startup client_hello_send_progress bytes=%u expected=%u", this, pendingClientHelloOffset, pendingClientHelloSize);
        }
    }
    return true;
}

bool ConnectionSocket::sendPendingClientHello() {
    if (!canSendPendingClientHello()) {
        return false;
    }
    while (pendingClientHello != nullptr && pendingClientHelloOffset < pendingClientHelloSize) {
        if (pendingClientHelloFragmentTarget > pendingClientHelloOffset && pendingClientHelloFragmentTarget < pendingClientHelloSize) {
            if (!sendPendingClientHelloFragment(pendingClientHelloFragmentTarget)) {
                return false;
            }
            if (pendingClientHelloOffset < pendingClientHelloFragmentTarget) {
                return true;
            }
            uint32_t delay = 35 + secureRandomBounded(66);
            pendingClientHelloNextWriteTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis() + delay;
            pendingClientHelloFragmentIndex++;
            if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup client_hello_fragment mode=soft index=%u offset=%u total=%u next_delay=%u", this, pendingClientHelloFragmentIndex, pendingClientHelloOffset, pendingClientHelloSize, delay);
            pendingClientHelloFragmentTarget = 0;
            scheduleProxyHandshakeAdmissionTimer(delay, MT_PROXY_HANDSHAKE_TIMER_CLIENT_HELLO_FRAGMENT, proxyHandshakeAdmissionIpv6);
            return true;
        }

        if (pendingClientHelloNextWriteTime > 0) {
            int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
            if (now < pendingClientHelloNextWriteTime) {
                return true;
            }
            pendingClientHelloNextWriteTime = 0;
        }

        if (!sendPendingClientHelloFragment(pendingClientHelloSize)) {
            return false;
        }
    }
    return true;
}

void ConnectionSocket::clearPendingTlsFrame() {
    if (pendingTlsFrame != nullptr) {
        delete pendingTlsFrame;
        pendingTlsFrame = nullptr;
    }
    pendingTlsFrameSize = 0;
    pendingTlsFrameOffset = 0;
    pendingTlsPayloadSize = 0;
    nextTlsFrameWriteTime = 0;
}

bool ConnectionSocket::scheduleMtProxyDataTimingIfNeeded() {
    int32_t timingMode = effectiveMtProxyTimingMode();
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    MtProxyDataTimingWaitInput input;
    input.timingMode = timingMode;
    input.hasPendingTlsFrame = pendingTlsFrame != nullptr;
    input.nextWriteTime = nextTlsFrameWriteTime;
    input.now = now;
    MtProxyDataTimingWaitDecision waitDecision = mtProxyDataTimingWaitDecision(input);
    if (waitDecision.clearScheduledTime) {
        nextTlsFrameWriteTime = 0;
    }
    if (!waitDecision.shouldWait) {
        return false;
    }
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_data timing_delay mode=%d startup_cover=%d delay=%u", this, (int) timingMode, currentStartupCoverMode, waitDecision.delayMs);
    }
    scheduleProxyHandshakeAdmissionTimer(waitDecision.delayMs, MT_PROXY_HANDSHAKE_TIMER_TLS_FRAME, proxyHandshakeAdmissionIpv6);
    return true;
}

void ConnectionSocket::startMtProxyStartupCover() {
    MtProxyStartupCoverPolicy policy = mtProxyStartupCoverPolicy(currentSecretIsFakeTls, currentStartupCoverMode);
    if (!policy.enabled) {
        return;
    }
    startupCoverStartTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    startupCoverFrameCount = 0;
    startupCoverStartedLogged = true;
    startupCoverEndedLogged = false;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_data startup_cover_start mode=%d window_ms=%lld max_frames=%u", this, policy.mode, (long long) policy.windowMs, policy.maxFrames);
    }
}

bool ConnectionSocket::mtProxyStartupCoverActive() {
    MtProxyStartupCoverPolicy policy = mtProxyStartupCoverPolicy(currentSecretIsFakeTls, currentStartupCoverMode);
    if (!policy.enabled || startupCoverStartTime == 0) {
        return false;
    }
    int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    MtProxyStartupCoverState state;
    state.startTime = startupCoverStartTime;
    state.frameCount = startupCoverFrameCount;
    MtProxyStartupCoverEvaluation evaluation = mtProxyEvaluateStartupCover(policy, state, now);
    if (evaluation.shouldEnd) {
        if (!startupCoverEndedLogged && LOGS_ENABLED) {
            DEBUG_D("connection(%p) mtproxy_data startup_cover_end mode=%d elapsed=%lld frames=%u", this, policy.mode, (long long) evaluation.elapsedMs, startupCoverFrameCount);
        }
        startupCoverEndedLogged = true;
        startupCoverStartTime = 0;
        return false;
    }
    return evaluation.active;
}

int32_t ConnectionSocket::effectiveMtProxyRecordSizingMode() {
    return mtProxyEffectiveRecordSizingMode(currentRecordSizingMode, currentStartupCoverMode, mtProxyStartupCoverActive());
}

int32_t ConnectionSocket::effectiveMtProxyTimingMode() {
    return mtProxyEffectiveTimingMode(currentTimingMode, currentStartupCoverMode, mtProxyStartupCoverActive());
}

bool ConnectionSocket::buildPendingTlsFrame(NativeByteBuffer *buffer, uint32_t remaining) {
    if (pendingTlsFrame != nullptr || buffer == nullptr || remaining == 0) {
        return false;
    }
    MtProxyRecordSizingInput sizingInput;
    sizingInput.recordSizingMode = currentRecordSizingMode;
    sizingInput.startupCoverMode = currentStartupCoverMode;
    sizingInput.startupCoverActive = mtProxyStartupCoverActive();
    sizingInput.firstTlsFrameSent = mtproxyFirstTlsFrameSentLogged;
    sizingInput.remaining = remaining;
    sizingInput.randomBounded = secureRandomBounded;
    MtProxyRecordSizingDecision sizingDecision = nextMtProxyTlsRecordPayloadSize(sizingInput);
    if (sizingDecision.effectiveRecordSizingMode != MT_PROXY_RECORD_SIZING_OFF && LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_data record_sizing mode=%d startup_cover=%d cap=%u remaining=%u first_sent=%d", this, (int) sizingDecision.effectiveRecordSizingMode, currentStartupCoverMode, sizingDecision.payloadSize, remaining, mtproxyFirstTlsFrameSentLogged ? 1 : 0);
    }
    if (remaining > sizingDecision.payloadSize) {
        remaining = sizingDecision.payloadSize;
    }
    size_t headersSize = 0;
    if (tlsState == 1) {
        static std::string header1 = std::string("\x14\x03\x03\x00\x01\x01", 6);
        std::memcpy(tempBuffer->bytes, header1.data(), header1.size());
        headersSize += header1.size();
        setTlsState(2, "first_tls_frame_header");
    }
    static std::string header2 = std::string("\x17\x03\x03", 3);
    std::memcpy(tempBuffer->bytes + headersSize, header2.data(), header2.size());
    headersSize += header2.size();

    tempBuffer->bytes[headersSize] = static_cast<uint8_t>((remaining >> 8) & 0xff);
    tempBuffer->bytes[headersSize + 1] = static_cast<uint8_t>(remaining & 0xff);
    headersSize += 2;

    std::memcpy(tempBuffer->bytes + headersSize, buffer->bytes(), remaining);

    pendingTlsFrameSize = (uint32_t) headersSize + remaining;
    pendingTlsFrameOffset = 0;
    pendingTlsPayloadSize = remaining;
    pendingTlsFrame = new ByteArray(pendingTlsFrameSize);
    std::memcpy(pendingTlsFrame->bytes, tempBuffer->bytes, pendingTlsFrameSize);
    return true;
}

bool ConnectionSocket::sendPendingTlsFrame() {
    if (!canSendPendingTlsFrame()) {
        return false;
    }
    if (!canSendRawSocketBytes("raw_tls_frame_send")) {
        return false;
    }
    while (pendingTlsFrame != nullptr && pendingTlsFrameOffset < pendingTlsFrameSize) {
        ssize_t sentLength = stateMachine.sendBytes(pendingTlsFrame->bytes + pendingTlsFrameOffset, pendingTlsFrameSize - pendingTlsFrameOffset, 0);
        if (sentLength < 0) {
            int err = errno;
            if (err == EINTR) {
                continue;
            }
            if (err == EAGAIN || err == EWOULDBLOCK) {
                adjustWriteOp();
                return true;
            }
            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS pending send failed errno=%d", this, err);
            closeSocket(1, -1);
            return false;
        }
        if (sentLength == 0) {
            adjustWriteOp();
            return true;
        }
        pendingTlsFrameOffset += (uint32_t) sentLength;
        lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
        if (ConnectionsManager::getInstance(instanceNum).delegate != nullptr) {
            ConnectionsManager::getInstance(instanceNum).delegate->onBytesSent((int32_t) sentLength, currentNetworkType, instanceNum);
        }
    }

    if (pendingTlsFrame != nullptr) {
        if (tlsState != 0 && !mtproxyFirstTlsFrameSentLogged) {
            mtproxyFirstTlsFrameSentLogged = true;
            firstTransportPacketSent = true;
            mtproxyFirstTlsFrameSentTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
            publishProxyConnectionStage("first_tls_app_sent");
            if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup first_tls_app_sent payload=%u frame=%u", this, pendingTlsPayloadSize, pendingTlsFrameSize);
        }
        outgoingByteStream->discard(pendingTlsPayloadSize);
        mtproxyTlsFrameCompletedCount++;
        bool startupCoverActive = mtProxyStartupCoverActive();
        if (LOGS_ENABLED && (mtproxyTlsFrameCompletedCount <= 8 || startupCoverActive)) {
            DEBUG_D("connection(%p) mtproxy_data tls_frame_complete index=%u payload=%u frame=%u record_sizing=%d timing=%d startup_cover=%d more_data=%d", this, mtproxyTlsFrameCompletedCount, pendingTlsPayloadSize, pendingTlsFrameSize, (int) effectiveMtProxyRecordSizingMode(), (int) effectiveMtProxyTimingMode(), currentStartupCoverMode, outgoingByteStream->hasData() ? 1 : 0);
        }
        if (startupCoverActive) {
            startupCoverFrameCount++;
            mtProxyStartupCoverActive();
        }
        clearPendingTlsFrame();
        MtProxyDataTimingInput timingInput;
        timingInput.timingMode = currentTimingMode;
        timingInput.startupCoverMode = currentStartupCoverMode;
        timingInput.startupCoverActive = mtProxyStartupCoverActive();
        timingInput.hasPendingTlsFrame = pendingTlsFrame != nullptr;
        timingInput.hasOutgoingData = outgoingByteStream->hasData();
        timingInput.randomBounded = secureRandomBounded;
        MtProxyDataTimingDecision timingDecision = mtProxyDataTimingDecision(timingInput);
        if (timingDecision.shouldDelay) {
            nextTlsFrameWriteTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis() + timingDecision.delayMs;
            if (LOGS_ENABLED) {
                DEBUG_D("connection(%p) mtproxy_data timing_next mode=%d startup_cover=%d delay=%u", this, (int) timingDecision.effectiveTimingMode, currentStartupCoverMode, timingDecision.delayMs);
            }
        }
        adjustWriteOp();
    }
    return true;
}

bool ConnectionSocket::resetTransportSocketForOpenConnection() {
    bool hasOpenResources = socketFd >= 0
            || currentWssTransport != nullptr
            || epollRegistered
            || currentTransportState != TransportState::Idle
            || !waitingForHostResolve.empty()
            || adjustWriteOpAfterResolve
            || adjustWriteOpAfterPreTcpGate
            || startupTimeline.dnsResolveAttemptStarted()
            || startupTimeline.tcpConnectAttemptStarted()
            || startupTimeline.hasLocalWait()
            || proxyHandshakeAdmissionActive
            || proxyHandshakeAdmissionQueued
            || proxyHandshakeAdmissionQueuePublished
            || proxyHandshakeAdmissionReady
            || proxyEndpointTcpConnectActive
            || proxyEndpointTcpConnectReady
            || proxyEndpointTcpConnectGatePublished
            || proxyEndpointBackoffReady
            || proxyEndpointDnsCoalesceReady;
    if (hasOpenResources) {
        logTransportSnapshot("open_connection_reset", "openConnection_reset");
        if (currentTransportState != TransportState::Closing) {
            setTransportState(TransportState::Closing, "openConnection_reset");
        }
        if (epollRegistered) {
            if (socketFd >= 0 && canUnregisterEpollSocket()) {
                stateMachine.epollCtlDel(ConnectionsManager::getInstance(instanceNum).epolFd);
            }
            setEpollRegistered(false, "openConnection_reset_epoll_ctl_del");
        }
        if (currentWssTransport != nullptr) {
            currentWssTransport->close();
            setSocketFd(-1, "openConnection_reset_close_transport_socket");
        } else if (socketFd >= 0) {
            if (canCloseNativeSocket()) {
                if (!stateMachine.closeNativeSocket("openConnection_reset_close_native_socket") && LOGS_ENABLED) {
                    DEBUG_E("connection(%p) unable to close stale socket during openConnection reset", this);
                }
            }
            setSocketFd(-1, "openConnection_reset_close_native_socket");
        }
    }
    currentWssTransport.reset();
    currentTransportWss = false;
    currentWssRoute = tgnet::wss::Route();
    wssFirstFrameSentTime = 0;
    wssOpenTime = 0;
    setWaitingForHostResolve("", "openConnection_reset_cleanup");
    setAdjustWriteOpAfterResolve(false, "openConnection_reset_cleanup");
    setAdjustWriteOpAfterPreTcpGate(false, "openConnection_reset_cleanup");
    setMtProxyTcpConnectAttemptStarted(false, "openConnection_reset_cleanup");
    setMtProxyDnsResolveAttemptStarted(false, "openConnection_reset_cleanup");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "openConnection_reset_cleanup");
    setProxyHandshakeAdmissionState(0, 0, 0, 0, "openConnection_reset_cleanup");
    setProxyEndpointTcpConnectGateState(0, 0, 0, "openConnection_reset_cleanup");
    setProxyEndpointBackoffReady(false, "openConnection_reset_cleanup");
    setProxyEndpointDnsCoalesceReady(false, "openConnection_reset_cleanup");
    setTransportState(TransportState::Idle, "openConnection_reset_cleanup");
    bool resetClean = socketFd < 0
            && !epollRegistered
            && currentTransportState == TransportState::Idle
            && waitingForHostResolve.empty()
            && !adjustWriteOpAfterResolve
            && !adjustWriteOpAfterPreTcpGate
            && !startupTimeline.dnsResolveAttemptStarted()
            && !startupTimeline.tcpConnectAttemptStarted()
            && !startupTimeline.hasLocalWait()
            && !proxyHandshakeAdmissionActive
            && !proxyHandshakeAdmissionQueued
            && !proxyEndpointTcpConnectActive;
    if (!resetClean) {
        logTransportInvariant("openConnection", "reset_not_clean");
        logTransportSnapshot("open_connection_reset_failed", "openConnection_reset_cleanup");
    }
    return resetClean;
}

bool ConnectionSocket::isCurrentTransportWss() {
    return currentTransportWss && currentWssTransport != nullptr;
}

bool ConnectionSocket::isCurrentWssTunnel() {
    return isCurrentTransportWss() && currentWssRoute.tunnel;
}

bool ConnectionSocket::isCurrentWssCdn() {
    return isCurrentTransportWss() && currentWssRoute.cdnSlot >= 0;
}

bool ConnectionSocket::isCurrentMtProxyConnection() {
    return currentSecretKind != nullptr
           && strcmp(currentSecretKind, "none") != 0
           && strcmp(currentSecretKind, "socks") != 0
           && strcmp(currentSecretKind, "wss") != 0;
}

// Direct TCP as the last WSS step gets the WSS watchdogs instead of the
// generic 8-12 s connect timeout: a blocked network drops the SYN or lets TCP
// up and never answers, and the step must give the DC back to the fronts fast.
bool ConnectionSocket::checkDirectStepTimeout(int64_t now) {
    ConnectionSocketStateMachine::DirectStepSubstate &step = stateMachine.directStep;
    if (!step.active || step.failure != nullptr) {
        return false;
    }
    if (!onConnectedSent && now - step.openTime > WSS_TCP_CONNECT_TIMEOUT_MS) {
        step.failure = "direct_tcp_timeout";
    } else if (transportAppDataUnanswered(now, step.firstSendTime > 0, step.receivedBytes == 0, step.firstSendTime,
            currentMediaConnection ? WSS_MEDIA_APPDATA_NO_RESPONSE_TIMEOUT_MS : TRANSPORT_APPDATA_NO_RESPONSE_TIMEOUT_MS)) {
        step.failure = "direct_no_answer";
    } else {
        return false;
    }
    if (LOGS_ENABLED) DEBUG_D("connection(%p) wss_route direct_step %s elapsed=%lld", this, step.failure, (long long) (now - step.openTime));
    closeSocket(2, 0);
    return true;
}

void ConnectionSocket::noteDirectStepSent(uint32_t bytes) {
    ConnectionSocketStateMachine::DirectStepSubstate &step = stateMachine.directStep;
    if (step.active && bytes > 0 && step.firstSendTime == 0) {
        step.firstSendTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    }
}

// One verdict per direct step. An intentional close (reason 0: suspend, drop)
// of a socket that answered is no evidence either way; an error or timeout
// before kDirectProofBytes is the throttling the step guards against.
void ConnectionSocket::finishDirectStep(int32_t reason) {
    ConnectionSocketStateMachine::DirectStepSubstate &step = stateMachine.directStep;
    if (!step.active) {
        return;
    }
    const char *failure = step.failure;
    if (failure == nullptr && step.receivedBytes < tgnet::wss::kDirectProofBytes) {
        if (step.firstSendTime > 0 && step.receivedBytes == 0) {
            failure = "direct_closed_before_answer";
        } else if (reason != 0) {
            failure = step.receivedBytes > 0 ? "direct_closed_short" : "direct_tcp_failed";
        }
    }
    tgnet::wss::NoteDirectStepClosed(step.route, step.receivedBytes, failure);
    step = ConnectionSocketStateMachine::DirectStepSubstate();
}

bool ConnectionSocket::isCurrentDirectConnection() const {
    return stateMachine.diagnostics.transportMode == TransportMode::Direct;
}

bool ConnectionSocket::isCurrentWebProxyBridge() const {
    return stateMachine.endpointGate.webProxyBridge;
}

void ConnectionSocket::setWebProxyStreamClass(int32_t streamClass) {
    webProxyStreamClass = streamClass;
}

// Tells the WEB bridge which class of stream this socket carries, keyed by the
// socket's local port (the remote port of the socket the bridge accepts), so
// its uplink scheduler can put chat requests ahead of file transfers. The
// port is bound by connect() already, before any byte reaches the bridge.
void ConnectionSocket::announceWebProxyStream() {
    auto &gate = stateMachine.endpointGate;
    gate.webProxyLocalPort = 0;
    // Proxy checks dial the bridge with an override and keep plain tgnet
    // timing: they measure the proxy, they do not share its load.
    if (!isCurrentWebProxyBridge() || hasMtProxyOverride() || socketFd < 0 || gate.webProxyBridgePort == 0) {
        return;
    }
    sockaddr_storage local;
    socklen_t length = sizeof(local);
    memset(&local, 0, sizeof(local));
    if (getsockname(socketFd, (sockaddr *) &local, &length) != 0) {
        if (LOGS_ENABLED) DEBUG_E("connection(%p) web_proxy_stream_open getsockname failed errno=%d", this, errno);
        return;
    }
    uint16_t localPort = 0;
    if (local.ss_family == AF_INET) {
        localPort = ntohs(((sockaddr_in *) &local)->sin_port);
    } else if (local.ss_family == AF_INET6) {
        localPort = ntohs(((sockaddr_in6 *) &local)->sin6_port);
    }
    if (localPort == 0) {
        return;
    }
    gate.webProxyLocalPort = localPort;
    ConnectionsManager &manager = ConnectionsManager::getInstance(instanceNum);
    if (manager.delegate != nullptr) {
        manager.delegate->onWebProxyStreamOpened(gate.webProxyBridgePort, localPort, webProxyStreamClass, instanceNum);
    }
    if (LOGS_ENABLED) DEBUG_D("connection(%p) web_proxy_stream_open class=%s", this, webProxyStreamClassName(webProxyStreamClass));
}

// Asked when a WEB bridge connection saw no data for its receive timeout.
// Every such connection is one stream of a single shared carrier, so silence
// alone cannot tell a reply still queued behind a download from a dead
// stream: the carrier can (WebProxyFlow.decideReceiveWait). Returns true to
// keep waiting. A stalled carrier is recovered by the bridge once for all of
// its streams instead of by N independent timeouts.
bool ConnectionSocket::deferWebProxyReceiveTimeout(int64_t now) {
    auto &gate = stateMachine.endpointGate;
    if (!isCurrentWebProxyBridge() || gate.webProxyLocalPort == 0 || !onConnectedSent) {
        return false;
    }
    ConnectionsManager &manager = ConnectionsManager::getInstance(instanceNum);
    if (manager.delegate == nullptr) {
        return false;
    }
    if (gate.webProxyWaitAnchor != lastEventTime) {
        // Data arrived (or a new request started the timer) since the
        // carrier was last asked: this is a new silence.
        gate.webProxyWaitAnchor = lastEventTime;
        gate.webProxyRecheckAt = 0;
        gate.webProxyWaitReason = 0;
    }
    if (gate.webProxyRecheckAt > now) {
        return true;
    }
    const int64_t verdict = manager.delegate->webProxyReceiveWait(gate.webProxyBridgePort, gate.webProxyLocalPort, gate.webProxyWaitAnchor, instanceNum);
    if (verdict > 0) {
        int64_t waitMs = verdict >> 4;
        const int32_t reason = (int32_t) (verdict & 0xf);
        if (waitMs < 1) {
            waitMs = 1;
        } else if (waitMs > WEB_PROXY_MAX_RECHECK_MS) {
            waitMs = WEB_PROXY_MAX_RECHECK_MS;
        }
        gate.webProxyRecheckAt = now + waitMs;
        if (LOGS_ENABLED && reason != gate.webProxyWaitReason) {
            DEBUG_D("connection(%p) web_proxy_receive_wait verdict=wait reason=%s class=%s silence_ms=%lld recheck_ms=%lld", this, webProxyReceiveReasonName(reason), webProxyStreamClassName(webProxyStreamClass), (long long) (now - gate.webProxyWaitAnchor), (long long) waitMs);
        }
        gate.webProxyWaitReason = reason;
        return true;
    }
    if (LOGS_ENABLED) DEBUG_D("connection(%p) web_proxy_receive_wait verdict=fail reason=%s class=%s silence_ms=%lld", this, webProxyReceiveReasonName((int32_t) -verdict), webProxyStreamClassName(webProxyStreamClass), (long long) (now - gate.webProxyWaitAnchor));
    gate.webProxyRecheckAt = 0;
    gate.webProxyWaitReason = 0;
    return false;
}

bool ConnectionSocket::hasMtProxyOverride() const {
    return !overrideProxyAddress.empty() && !overrideProxySecret.empty();
}

bool ConnectionSocket::dispatchWssPayloads(std::vector<std::vector<uint8_t>> &payloads) {
    for (auto &payload : payloads) {
        if (payload.empty()) {
            continue;
        }
        lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
        if (ConnectionsManager::getInstance(instanceNum).delegate != nullptr) {
            ConnectionsManager::getInstance(instanceNum).delegate->onBytesReceived((int32_t) payload.size(), currentNetworkType, instanceNum);
        }
        NativeByteBuffer *wssBuffer = BuffersStorage::getInstance().getFreeBuffer((uint32_t) payload.size());
        wssBuffer->writeBytes(payload.data(), (uint32_t) payload.size());
        wssBuffer->rewind();
        if (!canDeliverReceivedData("wss_payload_recv")) {
            wssBuffer->reuse();
            closeSocket(1, -1);
            return false;
        }
        onReceivedData(wssBuffer);
        // Connection::onReceivedData copies what it keeps into its own buffer and never
        // takes this one over, so the owner returns it (the FakeTLS path does the same
        // with tlsBuffer). Without this every WSS frame leaked a pooled buffer.
        wssBuffer->reuse();
        if (isDisconnected()) {
            return false;
        }
    }
    return true;
}

bool ConnectionSocket::flushWssStream(std::string *diagnostic) {
    if (!isCurrentTransportWss() || !currentWssTransport->isReady()) {
        return true;
    }
    // Outgoing bytes are queued in the shared stream like on any TCP transport,
    // but frames are cut back at the recorded packet boundaries: the relay
    // parses only the first MTProto packet of a frame and drops the rest with
    // no error at all. Coalescing msgs_ack with the next handshake step this
    // way stalled key creation for a whole datacenter.
    uint32_t flushedBytes = 0;
    while (outgoingByteStream->hasData()
            && currentWssTransport->queuedOutputBytes() < WSS_MAX_BUFFERED_OUTPUT_BYTES) {
        if (!canSendWssFrame()) {
            return false;
        }
        NativeByteBuffer *buffer = ConnectionsManager::getInstance(instanceNum).networkBuffer;
        buffer->clear();
        outgoingByteStream->get(buffer);
        buffer->flip();
        const uint32_t available = buffer->remaining();
        if (available == 0) {
            break;
        }
        uint32_t offset = 0;
        while (offset < available
                && !outgoingWssPacketSizes.empty()
                && currentWssTransport->queuedOutputBytes() < WSS_MAX_BUFFERED_OUTPUT_BYTES) {
            // One MTProto packet per frame: the relay parses only the first
            // packet of a frame and silently discards whatever follows it.
            const uint32_t packetSize = outgoingWssPacketSizes.front();
            if (packetSize == 0 || offset + packetSize > available) {
                break;
            }
            if (!currentWssTransport->write(buffer->bytes() + offset, packetSize, diagnostic)) {
                return false;
            }
            outgoingWssPacketSizes.pop_front();
            offset += packetSize;
        }
        if (offset == 0) {
            break;
        }
        outgoingByteStream->discard(offset);
        flushedBytes += offset;
        if (ConnectionsManager::getInstance(instanceNum).delegate != nullptr) {
            ConnectionsManager::getInstance(instanceNum).delegate->onBytesSent(
                    (int32_t) offset, currentNetworkType, instanceNum);
        }
    }
    if (flushedBytes > 0 && wssFirstFrameSentTime == 0) {
        wssFirstFrameSentTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    }
    if (flushedBytes == 0 && !currentWssTransport->wantsWrite()) {
        return true;
    }
    std::vector<std::vector<uint8_t>> payloads;
    const bool transportAlive = currentWssTransport->onEvent(EPOLLOUT, payloads, diagnostic);
    if (!dispatchWssPayloads(payloads)) {
        return false;
    }
    return transportAlive;
}

void ConnectionSocket::publishSanitizedSecretDomainIfNeeded(size_t rawDomainLength) {
    if (!isCurrentMtProxyConnection() || currentMtProxyEndpointKey.empty()) {
        return;
    }
    if (!MtProxyEndpointPolicy::recordSecretDomainSanitized(currentMtProxyEndpointKey)) {
        return;
    }
    proxyCheckDiagnostic = "secret_domain_sanitized";
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup secret_domain_sanitized raw_len=%d sanitized=%s", this, (int) rawDomainLength, currentSecretDomain.c_str());
    }
    publishProxyConnectionStage("secret_domain_sanitized");
}

void ConnectionSocket::publishProxyConnectionStage(const char *diagnostic) {
    if (!isCurrentMtProxyConnection() || !overrideProxyAddress.empty() || diagnostic == nullptr) {
        return;
    }
    std::string endpointKey = currentMtProxyEndpointKey;
    if (endpointKey.empty()) {
        endpointKey = currentMtProxyNetworkEndpointKey;
    }
    if (endpointKey.empty() && !currentAddress.empty() && currentPort != 0) {
        endpointKey = MtProxyEndpointPolicy::networkEndpointKeyFor(currentAddress, currentPort);
    }
    if (endpointKey.empty()) {
        return;
    }
    // Raise the unified reconnect hold before the event leaves native: for
    // cooldown-carrying failures the endpoint cooldown becomes part of the
    // suggested hold, so (a) Connection's reconnect timer waits it out via
    // consumeSuggestedReconnectHoldMs (retrying earlier is denied pre-TCP
    // anyway) and (b) the Java layer receives THE hold with the event and
    // never re-derives it from its own clock.
    // The WEB loopback bridge has no endpoint cooldown, so it never carries a
    // cooldown-derived reconnect hold either.
    if (!isCurrentWebProxyBridge() && MtProxyEndpointPolicy::failureNeedsCooldown(diagnostic)) {
        int64_t cooldownHoldMs = MtProxyEndpointPolicy::cooldownMs(
                diagnostic,
                normalizeMtProxyConnectionPatternMode(currentConnectionPatternMode),
                proxyHandshakeAdmissionPriority);
        if (cooldownHoldMs > (int64_t) proxySuggestedReconnectHoldMs) {
            proxySuggestedReconnectHoldMs = (uint32_t) cooldownHoldMs;
        }
    }
    ConnectionsManager &manager = ConnectionsManager::getInstance(instanceNum);
    if (manager.delegate != nullptr) {
        std::string origin = proxyConnectionStageOrigin();
        if (origin == "active_socket" && !proxyActivationOrigin.empty()) {
            origin = proxyActivationOrigin;
        }
        std::string socketRole = proxyConnectionStageSocketRole();
        if (origin == "background_keepalive") {
            socketRole = "background_keepalive";
        } else if (origin == "startup_restore") {
            socketRole = "startup_restore";
        }
        manager.delegate->onProxyConnectionStageChanged(instanceNum, diagnostic, endpointKey, currentMtProxyProbeKey, origin, socketRole, (int32_t) proxyActivationGeneration, (int32_t) proxySuggestedReconnectHoldMs);
    }
}

void ConnectionSocket::publishMtProxySocketObservation(const MtProxySocketObservation &observation) {
    MtProxySocketPublisherContext context;
    context.endpointKey = currentMtProxyEndpointKey;
    context.probeKey = currentMtProxyProbeKey;
    context.networkEndpointKey = currentMtProxyNetworkEndpointKey;
    MtProxySocketPublisherCallbacks callbacks;
    callbacks.publishVisibleStage = [this](const MtProxySocketObservation &publishedObservation) {
        publishProxyConnectionStage(publishedObservation.phase);
    };
    callbacks.recordEndpointFailure = [this](const MtProxySocketObservation &publishedObservation) {
        MtProxyEndpointRecorder::recordFailure(mtProxyEndpointFailureContext(publishedObservation.phase, publishedObservation.reason), mtProxyEndpointRecorderCallbacks());
    };
    mtProxyPublishSocketObservation(observation, context, callbacks);
}

std::string ConnectionSocket::proxyConnectionStageOrigin() {
    return "active_socket";
}

std::string ConnectionSocket::proxyConnectionStageSocketRole() {
    return "control_main";
}

std::string ConnectionSocket::getDiagnosticSnapshot() {
    ConnectionsManager &manager = ConnectionsManager::getInstance(instanceNum);
    std::string transport;
    std::string connectHost;
    uint16_t connectPort = currentPort;
    if (currentTransportWss) {
        transport = "wss";
        connectHost = currentWssRoute.connectHost;
        connectPort = currentWssRoute.relayPort;
    } else if (isCurrentMtProxyConnection()) {
        transport = currentSecretIsFakeTls ? "mtproxy_faketls" : "mtproxy";
        connectHost = !overrideProxyAddress.empty() ? overrideProxyAddress : manager.proxyAddress;
        connectPort = !overrideProxyAddress.empty() ? overrideProxyPort : manager.proxyPort;
    } else if (!overrideProxyAddress.empty() || !manager.proxyAddress.empty()) {
        transport = "socks5";
        connectHost = !overrideProxyAddress.empty() ? overrideProxyAddress : manager.proxyAddress;
        connectPort = !overrideProxyAddress.empty() ? overrideProxyPort : manager.proxyPort;
    } else {
        transport = "direct_tcp";
        connectHost = currentAddress;
    }

    std::string result;
    result.reserve(512);
    auto append = [&](const char *key, const std::string &value) {
        if (!result.empty()) result += ' ';
        result += key;
        result += '=';
        result += value.empty() ? "none" : value;
    };
    auto appendNumber = [&](const char *key, int64_t value) {
        append(key, std::to_string(value));
    };
    append("role", proxyConnectionStageSocketRole());
    appendNumber("dc", currentDatacenterId);
    appendNumber("media", currentMediaConnection ? 1 : 0);
    append("transport", transport);
    append("state", transportStateName(currentTransportState));
    append("connect", connectHost + ":" + std::to_string(connectPort));
    append("target", currentAddress + ":" + std::to_string(currentPort));
    appendNumber("ipv6", isIpv6 ? 1 : 0);
    appendNumber("socket_open", socketFd >= 0 ? 1 : 0);
    appendNumber("epoll", epollRegistered ? 1 : 0);
    appendNumber("connected", onConnectedSent ? 1 : 0);
    append("diagnostic", proxyCheckDiagnostic);
    if (currentTransportWss) {
        append("wss_url", "wss://" + currentWssRoute.domain + currentWssRoute.path);
        append("wss_relay", currentWssRoute.connectHost + ":" + std::to_string(currentWssRoute.relayPort));
        appendNumber("wss_fallback", currentWssRoute.viaFallback ? 1 : 0);
    }
    appendNumber("endpoint_selected", currentMtProxyEndpointKey.empty() ? 0 : 1);
    appendNumber("probe_active", currentMtProxyProbeKey.empty() ? 0 : 1);
    appendNumber("activation_generation", proxyActivationGeneration);
    appendNumber("network_type", currentNetworkType);
    return result;
}

bool ConnectionSocket::matchesMtProxyEndpointKey(const std::string &endpointKey) {
    if (endpointKey.empty() || !isCurrentMtProxyConnection()) {
        return false;
    }
    if (endpointKey == currentMtProxyEndpointKey || endpointKey == currentMtProxyNetworkEndpointKey) {
        return true;
    }
    if (!currentMtProxyEndpointKey.empty()
            && currentMtProxyEndpointKey.size() > endpointKey.size()
            && currentMtProxyEndpointKey.compare(0, endpointKey.size(), endpointKey) == 0
            && currentMtProxyEndpointKey[endpointKey.size()] == ':') {
        return true;
    }
    return !currentMtProxyNetworkEndpointKey.empty()
            && endpointKey.size() > currentMtProxyNetworkEndpointKey.size()
            && endpointKey.compare(0, currentMtProxyNetworkEndpointKey.size(), currentMtProxyNetworkEndpointKey) == 0
            && endpointKey[currentMtProxyNetworkEndpointKey.size()] == ':';
}

bool ConnectionSocket::matchesMtProxyProbeKey(const std::string &probeKey) {
    return !probeKey.empty()
            && isCurrentMtProxyConnection()
            && !currentMtProxyProbeKey.empty()
            && probeKey == currentMtProxyProbeKey;
}

void ConnectionSocket::cancelMtProxyEndpointAttempt(const char *reason) {
    if (!isCurrentMtProxyConnection()) {
        return;
    }
    const char *safeReason = reason != nullptr && reason[0] != '\0' ? reason : "unknown";
    proxyCheckDiagnostic = "ignored_cancelled_generation";
    proxyCloseDiagnosticSuppressed = true;
    suppressNextProxyCloseDiagnostic = true;
    publishProxyConnectionStage("ignored_cancelled_generation");
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup endpoint_attempt_cancelled endpoint=%s probe=%s network_key=%s reason=%s", this, currentMtProxyEndpointKey.c_str(), currentMtProxyProbeKey.c_str(), currentMtProxyNetworkEndpointKey.c_str(), safeReason);
    }
    releaseMtProxyEndpointTcpConnect("endpoint_attempt_cancelled");
    releaseProxyHandshakeAdmission(false, "endpoint_attempt_cancelled");
    cancelProxyHandshakeAdmission();
    closeSocket(1, ECANCELED);
}

void ConnectionSocket::markMtProxyFirstPlainDataSent(uint32_t bytes) {
    if (!isCurrentMtProxyConnection() || currentSecretIsFakeTls || bytes == 0 || mtproxyFirstPlainDataSentLogged) {
        return;
    }
    mtproxyFirstPlainDataSentLogged = true;
    firstTransportPacketSent = true;
    mtproxyFirstPlainDataSentTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    proxyCheckDiagnostic = "mtproxy_packet_sent_no_response";
    publishProxyConnectionStage("first_mtproxy_packet_sent");
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup first_mtproxy_packet_sent bytes=%u secret_kind=%s", this, bytes, currentSecretKind);
}

void ConnectionSocket::markMtProxyFirstPlainDataReceived(uint32_t bytes) {
    if (!isCurrentMtProxyConnection() || currentSecretIsFakeTls || bytes == 0 || mtproxyFirstPlainDataReceivedLogged) {
        return;
    }
    mtproxyFirstPlainDataReceivedLogged = true;
    firstTransportPacketReceived = true;
    dataPathProven = true;
    mtproxyFirstPlainDataSentTime = 0;
    mtproxyFirstDataReceivedTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    proxyCheckDiagnostic = "dropped_after_appdata";
    MtProxySocketObservation observation;
    observation.phase = MtProxyPhase::FirstMtproxyPacketRecv;
    observation.reason = MtProxyPhase::FirstMtproxyPacketRecv;
    publishMtProxySocketObservation(observation);
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup first_mtproxy_packet_recv bytes=%u secret_kind=%s", this, bytes, currentSecretKind);
    MtProxyEndpointRecorder::recordDataPathSuccess(mtProxyEndpointSuccessContext("first_mtproxy_packet_recv"), mtProxyEndpointRecorderCallbacks());
}

void ConnectionSocket::rotateMtProxyTlsProfileOnFailureIfNeeded(int32_t reason, int32_t error) {
    if (!currentSecretIsFakeTls || currentProxyTlsProfile != MT_PROXY_TLS_PROFILE_AUTO_ROTATE || currentProxyTlsProfileKey.empty()) {
        return;
    }
    if (reason == 0 && error == 0) {
        return;
    }
    MtProxyAdaptivePolicy::RotateResult rotation = MtProxyAdaptivePolicy::rotateTlsProfileOnFailureIfNeeded(currentProxyTlsProfileKey, proxyCheckDiagnostic, currentEffectiveProxyTlsProfile);
    if (!rotation.rotated) {
        return;
    }
    if (LOGS_ENABLED) DEBUG_D("mtproxy_startup profile_rotate key=%s phase=%s previous=%s next=%s failures=%u", currentProxyTlsProfileKey.c_str(), proxyCheckDiagnostic.c_str(), mtProxyTlsProfileName(rotation.previousProfile), mtProxyTlsProfileName(rotation.nextProfile), rotation.failures);
}

void ConnectionSocket::logMtProxyTlsAfterClientHello(size_t responseBytes) {
    if (!LOGS_ENABLED || tempBuffer == nullptr || responseBytes == 0) {
        return;
    }
    const uint8_t *data = tempBuffer->bytes;
    std::string hex = mtProxyHexPreview(data, responseBytes);
    MtProxyServerFlightRecordInfo recordInfo = mtProxyServerFlightReadRecordInfo(data, responseBytes);
    DEBUG_D("connection(%p) mtproxy_startup mtproxy_tls_after_client_hello bytes=%zu hex=%s record_type=%d tls_version=0x%02x%02x record_len=%d alert_level=%d alert_description=%d", this, responseBytes, hex.c_str(), recordInfo.recordType, recordInfo.tlsMajor < 0 ? 0 : recordInfo.tlsMajor, recordInfo.tlsMinor < 0 ? 0 : recordInfo.tlsMinor, recordInfo.recordLength, recordInfo.alertLevel, recordInfo.alertDescription);
}

const char *ConnectionSocket::classifyMtProxyPostClientHelloResponse(size_t responseBytes) {
    if (tempBuffer == nullptr || responseBytes == 0) {
        return "true_client_hello_timeout";
    }
    const uint8_t *data = tempBuffer->bytes;
    if (mtProxyServerFlightLooksLikeTlsAlert(data, responseBytes)) {
        return "tls_alert_after_client_hello";
    }
    if (responseBytes < 5 || mtProxyServerFlightHandshakeRecordNeedsMoreBytes(data, responseBytes)) {
        return "short_tls_response_after_client_hello";
    }
    return "unrecognized_response_after_client_hello";
}

void ConnectionSocket::closeMtProxyPostClientHelloResponse(const char *diagnostic, const char *reason, int32_t error) {
    if (diagnostic == nullptr || diagnostic[0] == '\0') {
        diagnostic = "unrecognized_response_after_client_hello";
    }
    proxyCheckDiagnostic = diagnostic;
    if (LOGS_ENABLED) {
        DEBUG_D("connection(%p) mtproxy_startup post_client_hello_response_failed phase=%s reason=%s bytes=%zu", this, proxyCheckDiagnostic.c_str(), reason != nullptr ? reason : "unknown", bytesRead);
    }
    closeSocket(1, error);
}

// [close-step 1/8] Reentry guard: a socket is closed exactly once. Returns
// false when the close was already performed.
bool ConnectionSocket::closeStepReentryGuard(int32_t reason, int32_t error) {
    lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    if (socketCloseNotified) {
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup close_ignored_already_closed reason=%s error=%s phase=%s transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d", this, mtProxyDisconnectReasonName(reason), mtProxySocketErrorName(error), proxyCheckDiagnostic.c_str(), transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState);
        return false;
    }
    return true;
}

// [close-step 2/8] Transport gate: mark dead-for-writes and enter Closing
// before any diagnostic work so concurrent write paths stop immediately.
void ConnectionSocket::closeStepTransportGate() {
    markConnectionDeadForWrites("closeSocket");
    logTransportSnapshot("close_start", "closeSocket");
    checkCloseSocketAction("closeSocket");
    setTransportState(TransportState::Closing, "closeSocket");
    setSocketCloseNotified(true, "closeSocket");
}

// [close-step 3/8] Diagnostic resolution: capture forced suppression,
// reclassify early app-data drops, derive the terminal diagnostic
// (pre-I/O terminal verdicts survive via MtProxyPhase::isPreIoTerminalVerdict),
// and decide shadow-by-fresh-success suppression. proxyCheckDiagnostic is
// final after this step; later steps only read the returned resolution.
ConnectionSocket::CloseDiagnosticResolution ConnectionSocket::closeStepResolveDiagnostic(int32_t reason, int32_t error) {
    CloseDiagnosticResolution resolution;
    bool forcedSuppressProxyCloseDiagnostic = suppressNextProxyCloseDiagnostic;
    suppressNextProxyCloseDiagnostic = false;
    proxyCloseDiagnosticSuppressed = forcedSuppressProxyCloseDiagnostic;
    if (reason != 0
            && isCurrentMtProxyConnection()
            && proxyCheckDiagnostic == "dropped_after_appdata"
            && mtproxyFirstDataReceivedTime > 0
            && lastEventTime - mtproxyFirstDataReceivedTime <= MT_PROXY_EARLY_APPDATA_DROP_MS) {
        proxyCheckDiagnostic = "dropped_early_after_appdata";
    }
    std::string terminalDiagnostic = deriveMtProxyTerminalDiagnostic(reason, error);
    if (!forcedSuppressProxyCloseDiagnostic && reason != 0 && isCurrentMtProxyConnection()) {
        proxyCheckDiagnostic = terminalDiagnostic;
    }
    bool suppressProxyCloseDiagnostic = false;
    if (forcedSuppressProxyCloseDiagnostic) {
        suppressProxyCloseDiagnostic = true;
    }
    bool shadowedSocketFailure = false;
    int64_t shadowedSocketFailureHoldMs = 0;
    if (!forcedSuppressProxyCloseDiagnostic && reason != 0 && isCurrentMtProxyConnection()) {
        if (terminalDiagnostic == MtProxyPhase::PostHandshakeNoAppdata
                || terminalDiagnostic == "mtproxy_packet_sent_no_response") {
            MtProxyEndpointPolicy::MtProxyEndpointContext context;
            context.endpointKey = currentMtProxyEndpointKey;
            context.recipeCacheKey = currentMtProxyRecipeCacheKey;
            context.networkEndpointKey = "";
            context.fakeTls = currentSecretIsFakeTls;
            int64_t now = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
            shadowedSocketFailureHoldMs = MtProxyEndpointPolicy::shadowFailureByFreshDataPathSuccess(context, terminalDiagnostic, now);
            if (shadowedSocketFailureHoldMs > 0) {
                suppressProxyCloseDiagnostic = true;
                shadowedSocketFailure = true;
            }
        }
        if (proxyCheckDiagnostic == MtProxyPhase::PostHandshakeNoAppdata
                && !mtproxyFirstTlsFrameSentLogged
                && !mtproxyFirstPlainDataSentLogged) {
            suppressProxyCloseDiagnostic = true;
        } else if (proxyCheckDiagnostic == "dropped_after_appdata"
                && (mtproxyFirstTlsDataReceivedLogged || mtproxyFirstPlainDataReceivedLogged)) {
            suppressProxyCloseDiagnostic = true;
        }
    }
    resolution.terminalDiagnostic = terminalDiagnostic;
    resolution.suppress = suppressProxyCloseDiagnostic;
    resolution.shadowedSocketFailure = shadowedSocketFailure;
    resolution.shadowedHoldMs = shadowedSocketFailureHoldMs;
    return resolution;
}

// [close-step 4/8] Observability: the mtproxy_disconnect snapshot and the
// suppressed/rotate branch log the RESOLVED diagnostic from step 3.
void ConnectionSocket::closeStepLogDisconnect(int32_t reason, int32_t error, const CloseDiagnosticResolution &resolution) {
    if (isCurrentDirectConnection()) {
        return;
    }
    if (currentTransportWss) {
        if (wssTunnelRotating) {
            wssTunnelRotating = false;
            noteWssTunnelRotated(currentWssTransport != nullptr ? currentWssTransport->receivedBytes() : 0);
            return;
        }
        if (LOGS_ENABLED) {
            const std::string session = currentWssTransport != nullptr ? currentWssTransport->takeSessionSummary() : std::string();
            // The diagnostic says "wss_tls_handshake" from the moment the socket
            // is opened; a socket that never got TCP up was read as a TLS block
            // (logs (1) (5): every relay "stuck in TLS" had no tcp_connected).
            const char *phaseText = proxyCheckDiagnostic.c_str();
            if (proxyCheckDiagnostic == "wss_tls_handshake" && (currentWssTransport == nullptr || currentWssTransport->handshakePhase() == tgnet::transport::HandshakePhase::None)) {
                phaseText = "wss_tcp_connect";
            }
            DEBUG_D("connection(%p) wss_disconnect account%d dc%d media=%d reason=%d reason_text=%s error=%d error_text=%s phase=%s transport_state=%s epoll_registered=%d %s", this, (int) instanceNum, (int) currentDatacenterId, currentMediaConnection ? 1 : 0, reason, mtProxyDisconnectReasonName(reason), error, mtProxySocketErrorName(error), phaseText, transportStateName(currentTransportState), epollRegistered ? 1 : 0, session.c_str());
        }
        return;
    }
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_disconnect reason=%d reason_text=%s error=%d error_text=%s secret_kind=%s is_faketls=%d is_wss=%d transport_state=%s epoll_registered=%d admission_active=%d admission_queued=%d tcp_gate_active=%d waiting_resolve=%d proxy_state=%d tls_state=%d bytes_read=%zu pending_hello=%u/%u pending=%u/%u first_tls_sent=%d first_tls_recv=%d first_plain_sent=%d first_plain_recv=%d tls_frames_completed=%u", this, reason, mtProxyDisconnectReasonName(reason), error, mtProxySocketErrorName(error), currentSecretKind, currentSecretIsFakeTls ? 1 : 0, currentTransportWss ? 1 : 0, transportStateName(currentTransportState), epollRegistered ? 1 : 0, proxyHandshakeAdmissionActive ? 1 : 0, proxyHandshakeAdmissionQueued ? 1 : 0, proxyEndpointTcpConnectActive ? 1 : 0, waitingForHostResolve.empty() ? 0 : 1, (int) proxyAuthState, (int) tlsState, bytesRead, pendingClientHelloOffset, pendingClientHelloSize, pendingTlsFrameOffset, pendingTlsFrameSize, mtproxyFirstTlsFrameSentLogged ? 1 : 0, mtproxyFirstTlsDataReceivedLogged ? 1 : 0, mtproxyFirstPlainDataSentLogged ? 1 : 0, mtproxyFirstPlainDataReceivedLogged ? 1 : 0, mtproxyTlsFrameCompletedCount);
    if (resolution.suppress) {
        proxyCloseDiagnosticSuppressed = true;
        if (resolution.shadowedSocketFailure) {
            publishProxyConnectionStage("shadowed_socket_failure");
            const char *heldBy = currentSecretIsFakeTls ? "first_tls_app_recv" : "first_mtproxy_packet_recv";
            if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup shadowed_socket_failure phase=%s held_by=%s hold_ms=%ld endpoint=%s network_key=%s", this, proxyCheckDiagnostic.c_str(), heldBy, (long) resolution.shadowedHoldMs, currentMtProxyEndpointKey.c_str(), currentMtProxyNetworkEndpointKey.c_str());
        }
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup close_diagnostic_suppressed phase=%s reason=%s first_tls_sent=%d first_tls_recv=%d first_plain_sent=%d first_plain_recv=%d", this, proxyCheckDiagnostic.c_str(), mtProxyDisconnectReasonName(reason), mtproxyFirstTlsFrameSentLogged ? 1 : 0, mtproxyFirstTlsDataReceivedLogged ? 1 : 0, mtproxyFirstPlainDataSentLogged ? 1 : 0, mtproxyFirstPlainDataReceivedLogged ? 1 : 0);
    } else {
        rotateMtProxyTlsProfileOnFailureIfNeeded(reason, error);
    }
}

// [close-step 5/8] Verdict publication: release the TCP connect gate, then
// publish close_diagnostic and record the endpoint failure. This MUST run
// before the probe lease release in step 6 so the coordinator still sees a
// live owner token when the failure is recorded (HANG-7).
void ConnectionSocket::closeStepPublishVerdict(int32_t reason, const CloseDiagnosticResolution &resolution) {
    releaseMtProxyEndpointTcpConnect("closeSocket");
    if (!resolution.suppress && reason != 0 && isCurrentMtProxyConnection() && !resolution.terminalDiagnostic.empty()) {
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup close_diagnostic phase=%s", this, resolution.terminalDiagnostic.c_str());
        if (mtProxySocketObservationIsHighRiskPhase(resolution.terminalDiagnostic.c_str())) {
            MtProxySocketObservation observation;
            observation.phase = resolution.terminalDiagnostic.c_str();
            observation.reason = "closeSocket";
            observation.recordEndpointFailure = true;
            publishMtProxySocketObservation(observation);
        } else {
            publishProxyConnectionStage(resolution.terminalDiagnostic.c_str());
            MtProxyEndpointRecorder::recordFailure(mtProxyEndpointFailureContext(resolution.terminalDiagnostic.c_str(), "closeSocket"), mtProxyEndpointRecorderCallbacks());
        }
    }
}

// [close-step 6/8] Resource release: probe lease (after the failure was
// recorded), admission slot, and manager detach.
void ConnectionSocket::closeStepReleaseResources() {
    if (LOGS_ENABLED && mtProxyProbeLease.active()) DEBUG_D("connection(%p) mtproxy_startup probe_owner_release key=%s token=%llu", this, mtProxyProbeLease.key().c_str(), (unsigned long long) mtProxyProbeLease.ownerToken());
    mtProxyProbeLease.release();
    releaseProxyHandshakeAdmission(false, "closeSocket");
    cancelProxyHandshakeAdmission();
    ConnectionsManager::getInstance(instanceNum).detachConnection(this);
}

// [close-step 7/8] OS teardown: epoll deregistration and native socket close.
void ConnectionSocket::closeStepOsTeardown() {
    if (socketFd >= 0) {
        if (epollRegistered) {
            if (canUnregisterEpollSocket()) {
                stateMachine.epollCtlDel(ConnectionsManager::getInstance(instanceNum).epolFd);
            }
            setEpollRegistered(false, "epoll_ctl_del");
        }
        if (currentWssTransport != nullptr) {
            currentWssTransport->close();
        } else if (canCloseNativeSocket()) {
            if (!stateMachine.closeNativeSocket("close_native_socket")) {
                if (LOGS_ENABLED) DEBUG_E("connection(%p) unable to close socket", this);
            }
        }
        setSocketFd(-1, "close_native_socket");
    }
}

// [close-step 8/8] State reset to Idle, then notify the Connection layer.
// onDisconnected must stay the LAST statement: it reads the resolved
// diagnostic and consumeSuggestedReconnectHoldMs() from this object.
void ConnectionSocket::closeStepResetStateAndNotify(int32_t reason, int32_t error) {
    finishDirectStep(reason);
    // Each front failure already moves to another front, so the 1 s pause
    // before reconnecting only adds to the ~1.1 s the next dial takes.
    wssFrontFastFailure = currentTransportWss && currentWssRoute.cdnSlot >= 0 && !onConnectedSent
            && wssOpenTime > 0
            && ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis() - wssOpenTime < 4000;
    setWaitingForHostResolve("", "closeSocket_cleanup");
    setMtProxyTcpConnectAttemptStarted(false, "closeSocket_cleanup");
    setMtProxyDnsResolveAttemptStarted(false, "closeSocket_cleanup");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "closeSocket_cleanup");
    setAdjustWriteOpAfterResolve(false, "closeSocket_cleanup");
    currentTransportWss = false;
    currentWssTransport.reset();
    currentWssRoute = tgnet::wss::Route();
    outgoingWssPacketSizes.clear();
    wssFirstFrameSentTime = 0;
    wssOpenTime = 0;
    currentSocksUsername.clear();
    currentSocksPassword.clear();
    setProxyAuthState(0, "closeSocket_cleanup");
    setTlsState(0, "closeSocket_cleanup");
    setConnectedNotified(false, "closeSocket_cleanup");
    setMtProxySocketConnectedLogged(false, "closeSocket_cleanup");
    serverHelloHmacMismatchObserved = false;
    serverHelloHmacMismatchTime = 0;
    clearPendingClientHello();
    clearPendingTlsFrame();
    outgoingByteStream->clean();
    if (tlsBuffer != nullptr) {
        tlsBuffer->reuse();
        tlsBuffer = nullptr;
    }
    tlsBufferRecordType = 0;
    checkCloseSocketAction("closeSocket_cleanup");
    setTransportState(TransportState::Idle, "closeSocket_cleanup");
    onDisconnected(reason, error);
}

void ConnectionSocket::noteWssPacketBoundary(uint32_t size) {
    if (!isCurrentTransportWss() || size == 0) {
        return;
    }
    outgoingWssPacketSizes.push_back(size);
}

void ConnectionSocket::queueAdjustWriteOpAfterOutboundAppend(const char *reason) {
    if (!waitingForHostResolve.empty()) {
        setAdjustWriteOpAfterResolve(true, reason);
        return;
    }
    if (!epollRegistered || currentTransportState == TransportState::Prepared || currentTransportState == TransportState::WaitingGate || currentTransportState == TransportState::TcpConnecting) {
        setAdjustWriteOpAfterPreTcpGate(true, reason);
        return;
    }
    adjustWriteOp();
}

int32_t ConnectionSocket::getCurrentNetworkType() const {
    return currentNetworkType;
}

int32_t ConnectionSocket::getDatacenterId() const {
    return stateMachine.wss.datacenterId;
}

void ConnectionSocket::setMtProxyHandshakePriority(int32_t priority) {
    if (priority < MT_PROXY_HANDSHAKE_PRIORITY_BYPASS || priority > MT_PROXY_HANDSHAKE_PRIORITY_PROXY_CHECK) {
        priority = MT_PROXY_HANDSHAKE_PRIORITY_PROXY_CHECK;
    }
    proxyHandshakeAdmissionPriority = priority;
}

void ConnectionSocket::requestPendingHostResolve() {
#ifdef USE_DELEGATE_HOST_RESOLVE
    if (waitingForHostResolve.empty()) {
        return;
    }
    if (!canStartHostResolve()) {
        closeSocket(1, -1);
        return;
    }
    ConnectionsManager &manager = ConnectionsManager::getInstance(instanceNum);
    if (manager.delegate == nullptr) {
        bool cachedIpv6 = false;
        bool blockedZeroAddress = false;
        if (mtProxyEndpointUseCachedHostAddress(waitingForHostResolve, &cachedIpv6, &blockedZeroAddress)) {
            setWaitingForHostResolve("", "host_resolve_cached_address");
            openConnectionInternal(cachedIpv6);
            return;
        }
        if (blockedZeroAddress) {
            return;
        }
        proxyCheckDiagnostic = "connection_not_started";
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup host_resolve_not_started host=%s reason=no_delegate", this, waitingForHostResolve.c_str());
        closeSocket(1, -1);
        return;
    }
    std::string host = waitingForHostResolve;
    if (manager.delegate->isHostResolveNegativeCached(host, instanceNum)) {
        setWaitingForHostResolve("", "dns_negative_cache_hit");
        setMtProxyDnsResolveAttemptStarted(false, "dns_negative_cache_hit");
        setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "dns_negative_cache_hit");
        proxyCheckDiagnostic = "dns_negative_cache_hit";
        publishProxyConnectionStage(proxyCheckDiagnostic.c_str());
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup dns_negative_cache_hit host=%s key=%s", this, host.c_str(), proxyHandshakeAdmissionKey.c_str());
        closeSocket(1, -1);
        return;
    }
    publishProxyConnectionStage("host_resolve_start");
    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup host_resolve_start admission_mode=%s connection_pattern=%s host=%s key=%s", this, mtProxyConnectionPatternModeName(currentConnectionPatternMode), mtProxyConnectionPatternModeName(currentConnectionPatternMode), host.c_str(), proxyHandshakeAdmissionKey.c_str());
    setMtProxyDnsResolveAttemptStarted(true, "host_resolve_start");
    setTransportState(TransportState::WaitingGate, "host_resolve_start");
    manager.delegate->getHostByName(host, instanceNum, this);
#endif
}
