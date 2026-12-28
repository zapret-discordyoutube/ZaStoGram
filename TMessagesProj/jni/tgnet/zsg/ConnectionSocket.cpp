/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include <cassert>
#include <unistd.h>
#include <fcntl.h>
#include <cerrno>
#include <sys/socket.h>
#include <memory.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <openssl/rand.h>
#include <openssl/hmac.h>
#include <algorithm>
#include <utility>
#include <openssl/bn.h>
#include "ByteStream.h"
#include "ConnectionSocket.h"
#include "FileLog.h"
#include "Defines.h"
#include "ConnectionsManager.h"
#include "EventObject.h"
#include "Timer.h"
#include "NativeByteBuffer.h"
#include "BuffersStorage.h"
#include "Connection.h"
#include <random>
#include "zsg/ConnectionSocketZsg.h" // last

#ifndef EPOLLRDHUP
#define EPOLLRDHUP 0x2000
#endif

#define MAX_GREASE 8

ConnectionSocket::ConnectionSocket(int32_t instance) {
    instanceNum = instance;
    outgoingByteStream = new ByteStream();
    lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    eventObject = new EventObject(this, EventObjectTypeConnection);
}

ConnectionSocket::~ConnectionSocket() {
    if (LOGS_ENABLED && mtProxyProbeLease.active()) DEBUG_D("connection(%p) mtproxy_startup probe_owner_release key=%s token=%llu", this, mtProxyProbeLease.key().c_str(), (unsigned long long) mtProxyProbeLease.ownerToken());
    mtProxyProbeLease.release();
    cancelProxyHandshakeAdmission();
    clearPendingClientHello();
    clearPendingTlsFrame();
    if (proxyHandshakeAdmissionTimer != nullptr) {
        delete proxyHandshakeAdmissionTimer;
        proxyHandshakeAdmissionTimer = nullptr;
    }
    if (outgoingByteStream != nullptr) {
        delete outgoingByteStream;
        outgoingByteStream = nullptr;
    }
    if (eventObject != nullptr) {
        delete eventObject;
        eventObject = nullptr;
    }
    if (tempBuffer != nullptr) {
        delete tempBuffer;
        tempBuffer = nullptr;
    }
    if (tlsBuffer != nullptr) {
        tlsBuffer->reuse();
        tlsBuffer = nullptr;
    }
}

void ConnectionSocket::openConnection(std::string address, uint16_t port, std::string secret, bool ipv6, int32_t networkType, int32_t datacenterId, bool mediaConnection) {
    ConnectionsManager &manager = ConnectionsManager::getInstance(instanceNum);
    proxyActivationGeneration = manager.getProxyActivationGeneration();
    proxyConfigGeneration = manager.getProxyConfigGeneration();
    proxyActivationOrigin = manager.getProxyActivationOrigin();
    if (LOGS_ENABLED && mtProxyProbeLease.active()) DEBUG_D("connection(%p) mtproxy_startup probe_owner_release key=%s token=%llu", this, mtProxyProbeLease.key().c_str(), (unsigned long long) mtProxyProbeLease.ownerToken());
    mtProxyProbeLease.release();
    releaseMtProxyEndpointTcpConnect("openConnection_reset");
    cancelProxyHandshakeAdmission();
    if (!resetTransportSocketForOpenConnection()) {
        proxyCheckDiagnostic = "connection_not_started";
        if (LOGS_ENABLED) DEBUG_E("connection(%p) mtproxy_startup open_connection_reset_failed address=%s port=%u", this, address.c_str(), (unsigned int) port);
        return;
    }
    clearPendingClientHello();
    clearPendingTlsFrame();
    currentNetworkType = networkType;
    isIpv6 = ipv6;
    setSocketCloseNotified(false, "openConnection");
    proxyCloseDiagnosticSuppressed = false;
    socketDeadForWrites = false;
    setEpollRegistered(false, "openConnection");
    setTransportState(TransportState::Prepared, "openConnection");
    stateMachine.setTransportMode(TransportMode::None);
    currentAddress = address;
    currentPort = port;
    currentSocksUsername.clear();
    currentSocksPassword.clear();
    setWaitingForHostResolve("", "openConnection");
    setAdjustWriteOpAfterResolve(false, "openConnection");
    setAdjustWriteOpAfterPreTcpGate(false, "openConnection");
    setMtProxyTcpConnectAttemptStarted(false, "openConnection");
    setMtProxyDnsResolveAttemptStarted(false, "openConnection");
    setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "openConnection");
    currentSecret = "";
    currentSecretDomain = "";
    currentOriginalSecretDomain = "";
    currentSanitizedSecretDomain = "";
    currentLowercaseSecretDomain = "";
    currentNoTrailingDotSecretDomain = "";
    currentPunycodeSecretDomain = "";
    currentClientHelloSni = "";
    currentSecretKind = "none";
    currentSecretIsFakeTls = false;
    currentAllowedSniVariants = 0;
    currentRecipeFamily = MtProxyAdaptivePolicy::CLIENT_HELLO_CHROME_MODERN_NO_FRAGMENT;
    currentRecipeSniVariant = MtProxyAdaptivePolicy::SNI_ORIGINAL;
    currentRecipeParserVariant = MtProxyAdaptivePolicy::PARSER_STANDARD_HMAC;
    currentRecipeClassicVariant = MtProxyAdaptivePolicy::CLASSIC_NONE;
    currentTransportWss = false;
    currentDatacenterId = datacenterId;
    currentMediaConnection = mediaConnection;
    currentWssTransport.reset();
    currentWssRoute = tgnet::wss::Route();
    wssFirstFrameSentTime = 0;
    currentProxyTlsProfile = normalizeMtProxyTlsProfile(MT_PROXY_TLS_PROFILE_ANDROID_CHROME);
    currentEffectiveProxyTlsProfile = currentProxyTlsProfile;
    currentClientHelloFragmentation = MT_PROXY_CLIENT_HELLO_FRAGMENTATION_OFF;
    currentServerHelloParserMode = MT_PROXY_SERVER_HELLO_PARSER_STANDARD;
    currentConnectionPatternMode = MT_PROXY_CONNECTION_PATTERN_OFF;
    currentRecordSizingMode = MT_PROXY_RECORD_SIZING_OFF;
    currentTimingMode = MT_PROXY_TIMING_OFF;
    currentStartupCoverMode = MT_PROXY_STARTUP_COVER_OFF;
    startupCoverStartTime = 0;
    startupCoverFrameCount = 0;
    startupCoverStartedLogged = false;
    startupCoverEndedLogged = false;
    nextTlsFrameWriteTime = 0;
    currentProxyTlsProfileKey = "";
    currentMtProxyEndpointKey = "";
    currentMtProxyRecipeCacheKey = "";
    currentMtProxyProbeKey = "";
    currentMtProxyNetworkEndpointKey = "";
    currentMtProxyDnsCacheKey = "";
    currentMtProxyAdmissionKey = "";
    proxyCheckDiagnostic = "connection_not_started";
    proxySuggestedReconnectHoldMs = 0;
    proxyHandshakeAdmissionKey = "";
    setProxyHandshakeAdmissionState(-1, 0, -1, -1, "openConnection");
    setProxyEndpointBackoffReady(false, "openConnection");
    setProxyEndpointTcpConnectGateState(0, 0, 0, "openConnection");
    setProxyEndpointDnsCoalesceReady(false, "openConnection");
    setTlsState(0, "openConnection");
    setMtProxySocketConnectedLogged(false, "openConnection");
    mtproxyFirstTlsFrameSentLogged = false;
    mtproxyFirstTlsDataReceivedLogged = false;
    mtproxyFirstPlainDataSentLogged = false;
    mtproxyFirstPlainDataReceivedLogged = false;
    firstTransportPacketSent = false;
    firstTransportPacketReceived = false;
    dataPathProven = false;
    mtproxyFirstTlsFrameSentTime = 0;
    mtproxyFirstPlainDataSentTime = 0;
    mtproxyFirstDataReceivedTime = 0;
    mtproxyTlsFrameCompletedCount = 0;
    ConnectionsManager::getInstance(instanceNum).attachConnection(this);

    memset(&socketAddress, 0, sizeof(sockaddr_in));
    memset(&socketAddress6, 0, sizeof(sockaddr_in6));

    std::string *proxyAddress = &overrideProxyAddress;
    std::string *proxySecret = &overrideProxySecret;
    uint16_t proxyPort = overrideProxyPort;
    MtProxyOptions proxyOptions = overrideMtProxyOptions;
    if (proxyAddress->empty()) {
        proxyAddress = &ConnectionsManager::getInstance(instanceNum).proxyAddress;
        proxyPort = ConnectionsManager::getInstance(instanceNum).proxyPort;
        proxySecret = &ConnectionsManager::getInstance(instanceNum).proxySecret;
        proxyOptions = ConnectionsManager::getInstance(instanceNum).proxyMtProxyOptions;
    }
    stateMachine.endpointGate.webProxyBridge = proxyOptions.webBridge && !proxyAddress->empty() && !proxySecret->empty();
    stateMachine.endpointGate.webProxyBridgePort = stateMachine.endpointGate.webProxyBridge ? proxyPort : 0;
    stateMachine.endpointGate.webProxyLocalPort = 0;
    stateMachine.endpointGate.webProxyWaitAnchor = 0;
    stateMachine.endpointGate.webProxyRecheckAt = 0;
    stateMachine.endpointGate.webProxyWaitReason = 0;

    manager.transportConnectionOpened = true;
    bool shouldUseWss = overrideProxyAddress.empty()
            && manager.wssEnabled
            && proxyAddress->empty();
    tgnet::wss::Route selectedWssRoute;
    shouldUseWss = shouldUseWss && tgnet::wss::OfficialRoute(
            datacenterId,
            mediaConnection,
            manager.testBackend,
            address,
            &selectedWssRoute);

    // ZaStoGram Naive (jni/zsg_naive/README.md): a Naive proxy entry takes the WSS transport slot.
    const bool useNaive = proxyOptions.naive && !proxyAddress->empty();
    if (useNaive) {
        selectedWssRoute = tgnet::naive::RouteFor(*proxyAddress, proxyPort);
        shouldUseWss = true;
    }

    finishDirectStep(0);
    if (shouldUseWss && selectedWssRoute.direct) {
        // Every WSS step is paused and direct TCP is not: one guarded try at
        // the DC's own address (tgnet::wss::DirectRoute).
        shouldUseWss = false;
        stateMachine.directStep = ConnectionSocketStateMachine::DirectStepSubstate();
        stateMachine.directStep.active = true;
        stateMachine.directStep.route = selectedWssRoute;
        stateMachine.directStep.openTime = manager.getCurrentTimeMonotonicMillis();
        if (LOGS_ENABLED) {
            DEBUG_D("connection(%p) wss_route use=direct dc%d media=%d target=%s:%u", this, (int) datacenterId, mediaConnection ? 1 : 0, address.c_str(), (unsigned int) port);
        }
    } else if (!shouldUseWss && manager.wssEnabled && overrideProxyAddress.empty() && proxyAddress->empty() && LOGS_ENABLED) {
        DEBUG_D("connection(%p) wss_startup direct dc%d media=%d target=%s:%u reason=no_usable_wss_route", this, (int) datacenterId, mediaConnection ? 1 : 0, address.c_str(), (unsigned int) port);
    }
    if (shouldUseWss && manager.getIpStratagy() == USE_IPV6_ONLY
            && !selectedWssRoute.relayHostFallback.empty()) {
        // У устройства нет IPv4 вообще, а зашитые адреса релеев — только IPv4.
        // Начинать с них значит гарантированно терять попытку на каждом
        // соединении: у пользователя с отключённым IPv4 из-за этого заметно
        // медленнее грузились диалоги. Идём сразу по имени, DNS отдаст AAAA.
        selectedWssRoute.viaFallback = true;
        selectedWssRoute.connectHost = selectedWssRoute.relayHostFallback;
    }

    if (shouldUseWss) {
        currentTransportWss = true;
        stateMachine.setTransportMode(TransportMode::Wss);
        currentSecretKind = "wss";
        setProxyAuthState(0, "wss_setup");
        currentWssRoute = selectedWssRoute;
        currentWssTransport = useNaive
                ? tgnet::naive::CreateFor(*proxyAddress, proxyPort,
                        overrideProxyAddress.empty() ? manager.proxyUser : overrideProxyUser,
                        overrideProxyAddress.empty() ? manager.proxyPassword : overrideProxyPassword,
                        address, port)
                : tgnet::wss::CreateSocket(currentWssRoute);
        const std::string &wssConnectHost = currentWssRoute.connectHost;
        uint16_t wssConnectPort = currentWssRoute.relayPort;
        socketAddress.sin_family = AF_INET;
        socketAddress.sin_port = htons(wssConnectPort);
        bool continueCheckAddress = false;
        if (inet_pton(AF_INET, wssConnectHost.c_str(), &socketAddress.sin_addr.s_addr) == 1) {
            // The relay owns the socket address. Never carry the address
            // family of the ignored dcOption target into WSS setup.
            ipv6 = false;
        } else {
            continueCheckAddress = true;
        }
        if (continueCheckAddress) {
            if (inet_pton(AF_INET6, wssConnectHost.c_str(), &socketAddress6.sin6_addr.s6_addr) == 1) {
                socketAddress6.sin6_family = AF_INET6;
                socketAddress6.sin6_port = htons(wssConnectPort);
                ipv6 = true;
                continueCheckAddress = false;
            }
        }
        if (continueCheckAddress) {
#ifdef USE_DELEGATE_HOST_RESOLVE
            setWaitingForHostResolve(wssConnectHost, "wss_host_resolve_start");
            ConnectionsManager &wssManager = ConnectionsManager::getInstance(instanceNum);
            if (!canStartHostResolve() || wssManager.delegate == nullptr) {
                proxyCheckDiagnostic = "connection_not_started";
                currentWssTransport->timedOut();
                closeSocket(1, -1);
                return;
            }
            setTransportState(TransportState::WaitingGate, "wss_host_resolve_start");
            wssManager.delegate->getHostByName(wssConnectHost, instanceNum, this);
            return;
#else
            struct hostent *he;
            if ((he = gethostbyname(wssConnectHost.c_str())) == nullptr) {
                proxyCheckDiagnostic = "host_resolve_failed";
                if (LOGS_ENABLED) DEBUG_E("connection(%p) can't resolve WSS host %s address", this, wssConnectHost.c_str());
                currentWssTransport->timedOut();
                closeSocket(1, -1);
                return;
            }
            struct in_addr **addr_list = (struct in_addr **) he->h_addr_list;
            if (addr_list[0] != nullptr) {
                socketAddress.sin_addr.s_addr = addr_list[0]->s_addr;
                ipv6 = false;
            } else {
                proxyCheckDiagnostic = "host_resolve_failed";
                currentWssTransport->timedOut();
                closeSocket(1, -1);
                return;
            }
#endif
        }
        isIpv6 = ipv6;
    } else if (!proxyAddress->empty()) {
        currentSecretKind = proxySecret->empty() ? "socks" : mtProxySecretKindName(*proxySecret);
        if (LOGS_ENABLED) DEBUG_D("connection(%p) connecting via proxy %s:%d secret[%d] secret_kind=%s", this, proxyAddress->c_str(), proxyPort, (int) proxySecret->size(), currentSecretKind);
        uint32_t tempBuffLength;
        if (proxySecret->empty()) {
            stateMachine.setTransportMode(TransportMode::Socks5);
            setProxyAuthState(1, "socks_proxy_setup");
            tempBuffLength = 1024;
            if (!overrideProxyAddress.empty()) {
                currentSocksUsername = overrideProxyUser;
                currentSocksPassword = overrideProxyPassword;
            } else {
                currentSocksUsername = ConnectionsManager::getInstance(instanceNum).proxyUser;
                currentSocksPassword = ConnectionsManager::getInstance(instanceNum).proxyPassword;
            }
        } else if (proxySecret->size() > 17 && (*proxySecret)[0] == '\xee') {
            stateMachine.setTransportMode(TransportMode::FakeTlsMtProxy);
            setProxyAuthState(10, "faketls_proxy_setup");
            currentSecret = proxySecret->substr(1, 16);
            MtProxySecretDomainPlan domainPlan = buildMtProxySecretDomainPlan(proxySecret->substr(17));
            currentSecretDomain = domainPlan.canonicalDomain;
            currentOriginalSecretDomain = domainPlan.originalDomain;
            currentSanitizedSecretDomain = domainPlan.sanitizedDomain;
            currentLowercaseSecretDomain = domainPlan.lowercaseAsciiDomain;
            currentNoTrailingDotSecretDomain = domainPlan.noTrailingDotDomain;
            currentPunycodeSecretDomain = domainPlan.punycodeDomain;
            currentClientHelloSni = currentSecretDomain;
            currentAllowedSniVariants = domainPlan.allowedSniVariants;
            currentSecretIsFakeTls = true;
            currentMtProxyDnsCacheKey = MtProxyEndpointPolicy::dnsCacheKeyFor(*proxyAddress, proxyPort);
            currentMtProxyNetworkEndpointKey = MtProxyEndpointPolicy::networkEndpointKeyFor(*proxyAddress, proxyPort);
            currentMtProxyAdmissionKey = MtProxyEndpointPolicy::admissionKeyFor(*proxyAddress, proxyPort, currentSecretDomain);
            currentProxyTlsProfile = normalizeMtProxyTlsProfile(proxyOptions.tlsProfile);
            currentMtProxyEndpointKey = MtProxyEndpointPolicy::endpointKeyFor(*proxyAddress, proxyPort, currentSecretKind, currentSecretDomain);
            currentMtProxyRecipeCacheKey = mtProxyRecipeCacheKeyFor(*proxyAddress, proxyPort, currentSecret, currentSecretDomain);
            currentMtProxyProbeKey = currentMtProxyRecipeCacheKey;
            currentProxyTlsProfileKey = currentMtProxyRecipeCacheKey;
            if (domainPlan.terminalDiagnostic != nullptr) {
                if (strcmp(domainPlan.terminalDiagnostic, MtProxyPhase::SecretParseInvalidDomainControlChar) == 0) {
                    proxyCheckDiagnostic = MtProxyPhase::SecretParseInvalidDomainControlChar;
                } else {
                    proxyCheckDiagnostic = MtProxyPhase::SecretParseInvalidDomain;
                }
                if (LOGS_ENABLED) DEBUG_E("connection(%p) mtproxy_startup secret_domain_invalid phase=%s raw_len=%d sanitized=%s", this, proxyCheckDiagnostic.c_str(), (int) (proxySecret->size() - 17), currentSecretDomain.c_str());
                closeSocket(1, -1);
                return;
            }
            if (domainPlan.sanitized) {
                publishSanitizedSecretDomainIfNeeded(proxySecret->size() - 17);
            }
            currentEffectiveProxyTlsProfile = MtProxyAdaptivePolicy::resolveEffectiveTlsProfile(currentProxyTlsProfile, currentProxyTlsProfileKey);
            currentClientHelloFragmentation = normalizeMtProxyClientHelloFragmentation(proxyOptions.clientHelloFragmentation);
            currentConnectionPatternMode = normalizeMtProxyConnectionPatternMode(proxyOptions.connectionPatternMode);
            currentRecordSizingMode = normalizeMtProxyRecordSizingMode(proxyOptions.recordSizingMode);
            currentTimingMode = normalizeMtProxyTimingMode(proxyOptions.timingMode);
            currentStartupCoverMode = normalizeMtProxyStartupCoverMode(proxyOptions.startupCoverMode);
            if (mtProxyProbeBeginOrJoin(ipv6)) {
                return;
            }
            applyMtProxyPhaseAdaptiveRecipe();
            proxyHandshakeAdmissionKey = currentMtProxyAdmissionKey;
            tempBuffLength = 65 * 1024;
        } else {
            stateMachine.setTransportMode(TransportMode::PlainMtProxy);
            setProxyAuthState(0, "plain_proxy_setup");
            std::string plainSecretHash = "secret_hash=" + mtProxySecretHashForRecipeKey(*proxySecret);
            currentMtProxyDnsCacheKey = MtProxyEndpointPolicy::dnsCacheKeyFor(*proxyAddress, proxyPort);
            currentMtProxyNetworkEndpointKey = MtProxyEndpointPolicy::networkEndpointKeyFor(*proxyAddress, proxyPort);
            currentMtProxyEndpointKey = MtProxyEndpointPolicy::endpointKeyFor(*proxyAddress, proxyPort, currentSecretKind, plainSecretHash);
            currentMtProxyRecipeCacheKey = "";
            currentMtProxyProbeKey = mtProxyRecipeCacheKeyFor(*proxyAddress, proxyPort, *proxySecret, "");
            currentClientHelloFragmentation = normalizeMtProxyClientHelloFragmentation(proxyOptions.clientHelloFragmentation);
            currentConnectionPatternMode = normalizeMtProxyConnectionPatternMode(proxyOptions.connectionPatternMode);
            currentRecordSizingMode = normalizeMtProxyRecordSizingMode(proxyOptions.recordSizingMode);
            currentTimingMode = normalizeMtProxyTimingMode(proxyOptions.timingMode);
            currentStartupCoverMode = normalizeMtProxyStartupCoverMode(proxyOptions.startupCoverMode);
            tempBuffLength = 0;
        }
        if (tempBuffLength > 0) {
            if (tempBuffer == nullptr || tempBuffer->length < tempBuffLength) {
                if (tempBuffer != nullptr) {
                    delete tempBuffer;
                }
                tempBuffer = new ByteArray(tempBuffLength);
            }
        }
        if (!canCreateSocket("create_proxy_socket")) {
            closeSocket(1, -1);
            return;
        }
        int createdFd = stateMachine.createNativeSocket(AF_INET, SOCK_STREAM, 0);
        setSocketFd(createdFd, "create_proxy_socket");
        if (socketFd < 0) {
            if (LOGS_ENABLED) DEBUG_E("connection(%p) can't create proxy socket", this);
            closeSocket(1, -1);
            return;
        }
        socketAddress.sin_family = AF_INET;
        socketAddress.sin_port = htons(proxyPort);
        bool continueCheckAddress;
        if (inet_pton(AF_INET, proxyAddress->c_str(), &socketAddress.sin_addr.s_addr) != 1) {
            continueCheckAddress = true;
            if (LOGS_ENABLED) DEBUG_D("connection(%p) not ipv4 address %s", this, proxyAddress->c_str());
        } else {
            ipv6 = false;
            continueCheckAddress = false;
        }
        if (continueCheckAddress) {
            if (inet_pton(AF_INET6, proxyAddress->c_str(), &socketAddress6.sin6_addr.s6_addr) != 1) {
                continueCheckAddress = true;
                if (LOGS_ENABLED) DEBUG_D("connection(%p) not ipv6 address %s", this, proxyAddress->c_str());
            } else {
                ipv6 = true;
                continueCheckAddress = false;
            }
            if (continueCheckAddress) {
                std::string sslipAddress;
                if (MtProxyEndpointPolicy::extractSslipIpv4Address(*proxyAddress, &socketAddress.sin_addr, &sslipAddress)) {
                    ipv6 = false;
                    continueCheckAddress = false;
                    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup resolved_sslip host=%s address=%s", this, proxyAddress->c_str(), sslipAddress.c_str());
                }
            }
            if (continueCheckAddress) {
                bool blockedZeroAddress = false;
                if (mtProxyEndpointUseCachedHostAddress(*proxyAddress, &ipv6, &blockedZeroAddress)) {
                    continueCheckAddress = false;
                }
                if (blockedZeroAddress) {
                    return;
                }
            }
            if (continueCheckAddress) {
#ifdef USE_DELEGATE_HOST_RESOLVE
                setWaitingForHostResolve(*proxyAddress, "host_resolve_pending");
                if (isCurrentMtProxyConnection() && scheduleMtProxyEndpointCircuitBreakerIfNeeded(ipv6)) {
                    return;
                }
                if (proxyAuthState >= 10 && scheduleProxyHandshakeAdmissionIfNeeded(ipv6, MT_PROXY_HANDSHAKE_TIMER_HOST_RESOLVE)) {
                    return;
                }
                if (isCurrentMtProxyConnection() && scheduleMtProxyDnsCoalesceIfNeeded(ipv6)) {
                    return;
                }
                requestPendingHostResolve();
                return;
#else
                struct hostent *he;
                if ((he = gethostbyname(proxyAddress->c_str())) == nullptr) {
                    proxyCheckDiagnostic = "host_resolve_failed";
                    if (LOGS_ENABLED) DEBUG_E("connection(%p) can't resolve host %s address", this, proxyAddress->c_str());
                    closeSocket(1, -1);
                    return;
                }
                struct in_addr **addr_list = (struct in_addr **) he->h_addr_list;
                if (addr_list[0] != nullptr) {
                    socketAddress.sin_addr.s_addr = addr_list[0]->s_addr;
                    if (LOGS_ENABLED) DEBUG_D("connection(%p) resolved host %s address %x", this, proxyAddress->c_str(), addr_list[0]->s_addr);
                    ipv6 = false;
                    char resolvedIp[INET_ADDRSTRLEN];
                    if (inet_ntop(AF_INET, addr_list[0], resolvedIp, sizeof(resolvedIp)) != nullptr) {
                        mtProxyEndpointStoreResolvedAddress(*proxyAddress, resolvedIp);
                    }
                } else {
                    proxyCheckDiagnostic = "host_resolve_failed";
                    if (LOGS_ENABLED) DEBUG_E("connection(%p) can't resolve host %s address", this, proxyAddress->c_str());
                    closeSocket(1, -1);
                    return;
                }
#endif
            }
        }
    } else {
        stateMachine.setTransportMode(secret.empty() ? TransportMode::Direct : TransportMode::PlainMtProxy);
        setProxyAuthState(0, "direct_setup");
        uint32_t tempBuffLength;
        currentSecretKind = mtProxySecretKindName(secret);
        if (secret.size() > 17 && secret[0] == '\xee') {
            stateMachine.setTransportMode(TransportMode::FakeTlsMtProxy);
            setProxyAuthState(10, "faketls_direct_setup");
            currentSecret = secret.substr(1, 16);
            MtProxySecretDomainPlan domainPlan = buildMtProxySecretDomainPlan(secret.substr(17));
            currentSecretDomain = domainPlan.canonicalDomain;
            currentOriginalSecretDomain = domainPlan.originalDomain;
            currentSanitizedSecretDomain = domainPlan.sanitizedDomain;
            currentLowercaseSecretDomain = domainPlan.lowercaseAsciiDomain;
            currentNoTrailingDotSecretDomain = domainPlan.noTrailingDotDomain;
            currentPunycodeSecretDomain = domainPlan.punycodeDomain;
            currentClientHelloSni = currentSecretDomain;
            currentAllowedSniVariants = domainPlan.allowedSniVariants;
            currentSecretIsFakeTls = true;
            currentMtProxyNetworkEndpointKey = MtProxyEndpointPolicy::networkEndpointKeyFor(address, port);
            currentMtProxyAdmissionKey = MtProxyEndpointPolicy::admissionKeyFor(address, port, currentSecretDomain);
            const MtProxyOptions managerOptions = ConnectionsManager::getInstance(instanceNum).proxyMtProxyOptions;
            currentProxyTlsProfile = normalizeMtProxyTlsProfile(managerOptions.tlsProfile);
            currentMtProxyEndpointKey = MtProxyEndpointPolicy::endpointKeyFor(address, port, currentSecretKind, currentSecretDomain);
            currentMtProxyRecipeCacheKey = mtProxyRecipeCacheKeyFor(address, port, currentSecret, currentSecretDomain);
            currentMtProxyProbeKey = currentMtProxyRecipeCacheKey;
            currentProxyTlsProfileKey = currentMtProxyRecipeCacheKey;
            if (domainPlan.terminalDiagnostic != nullptr) {
                if (strcmp(domainPlan.terminalDiagnostic, MtProxyPhase::SecretParseInvalidDomainControlChar) == 0) {
                    proxyCheckDiagnostic = MtProxyPhase::SecretParseInvalidDomainControlChar;
                } else {
                    proxyCheckDiagnostic = MtProxyPhase::SecretParseInvalidDomain;
                }
                if (LOGS_ENABLED) DEBUG_E("connection(%p) mtproxy_startup secret_domain_invalid phase=%s raw_len=%d sanitized=%s", this, proxyCheckDiagnostic.c_str(), (int) (secret.size() - 17), currentSecretDomain.c_str());
                closeSocket(1, -1);
                return;
            }
            if (domainPlan.sanitized) {
                publishSanitizedSecretDomainIfNeeded(secret.size() - 17);
            }
            currentEffectiveProxyTlsProfile = MtProxyAdaptivePolicy::resolveEffectiveTlsProfile(currentProxyTlsProfile, currentProxyTlsProfileKey);
            currentClientHelloFragmentation = normalizeMtProxyClientHelloFragmentation(managerOptions.clientHelloFragmentation);
            currentConnectionPatternMode = normalizeMtProxyConnectionPatternMode(managerOptions.connectionPatternMode);
            currentRecordSizingMode = normalizeMtProxyRecordSizingMode(managerOptions.recordSizingMode);
            currentTimingMode = normalizeMtProxyTimingMode(managerOptions.timingMode);
            currentStartupCoverMode = normalizeMtProxyStartupCoverMode(managerOptions.startupCoverMode);
            tempBuffLength = 65 * 1024;
        } else {
            setProxyAuthState(0, "plain_direct_setup");
            if (!secret.empty()) {
                std::string plainSecretHash = "secret_hash=" + mtProxySecretHashForRecipeKey(secret);
                currentMtProxyNetworkEndpointKey = MtProxyEndpointPolicy::networkEndpointKeyFor(address, port);
                currentMtProxyEndpointKey = MtProxyEndpointPolicy::endpointKeyFor(address, port, currentSecretKind, plainSecretHash);
                currentMtProxyRecipeCacheKey = "";
                currentMtProxyProbeKey = mtProxyRecipeCacheKeyFor(address, port, secret, "");
                const MtProxyOptions managerOptions = ConnectionsManager::getInstance(instanceNum).proxyMtProxyOptions;
                currentClientHelloFragmentation = normalizeMtProxyClientHelloFragmentation(managerOptions.clientHelloFragmentation);
                currentConnectionPatternMode = normalizeMtProxyConnectionPatternMode(managerOptions.connectionPatternMode);
                currentRecordSizingMode = normalizeMtProxyRecordSizingMode(managerOptions.recordSizingMode);
                currentTimingMode = normalizeMtProxyTimingMode(managerOptions.timingMode);
                currentStartupCoverMode = normalizeMtProxyStartupCoverMode(managerOptions.startupCoverMode);
            }
            tempBuffLength = 0;
        }
        if (ipv6) {
            socketAddress6.sin6_family = AF_INET6;
            socketAddress6.sin6_port = htons(port);
            if (inet_pton(AF_INET6, address.c_str(), &socketAddress6.sin6_addr.s6_addr) != 1) {
                if (LOGS_ENABLED) DEBUG_E("connection(%p) bad ipv6 %s", this, address.c_str());
                closeSocket(1, -1);
                return;
            }
        } else {
            socketAddress.sin_family = AF_INET;
            socketAddress.sin_port = htons(port);
            if (inet_pton(AF_INET, address.c_str(), &socketAddress.sin_addr.s_addr) != 1) {
                if (LOGS_ENABLED) DEBUG_E("connection(%p) bad ipv4 %s", this, address.c_str());
                closeSocket(1, -1);
                return;
            }
        }
        if (currentSecretIsFakeTls) {
            if (mtProxyProbeBeginOrJoin(ipv6)) {
                return;
            }
            applyMtProxyPhaseAdaptiveRecipe();
            proxyHandshakeAdmissionKey = currentMtProxyAdmissionKey;
        }
        if (tempBuffLength > 0) {
            if (tempBuffer == nullptr || tempBuffer->length < tempBuffLength) {
                if (tempBuffer != nullptr) {
                    delete tempBuffer;
                }
                tempBuffer = new ByteArray(tempBuffLength);
            }
        }
        if (!canCreateSocket("create_direct_socket")) {
            closeSocket(1, -1);
            return;
        }
        int createdFd = stateMachine.createNativeSocket(ipv6 ? AF_INET6 : AF_INET, SOCK_STREAM, 0);
        setSocketFd(createdFd, "create_direct_socket");
        if (socketFd < 0) {
            if (LOGS_ENABLED) DEBUG_E("connection(%p) can't create socket", this);
            closeSocket(1, -1);
            return;
        }
    }

    if (!isCurrentDirectConnection()) {
        publishProxyConnectionStage("connect_start");
    }
    if (LOGS_ENABLED && !isCurrentDirectConnection()) {
        if (currentTransportWss) {
            DEBUG_D("connection(%p) wss_startup connect_start relay=%s:%u domain=%s path=%s target=%s:%u", this, currentWssRoute.connectHost.c_str(), (unsigned int) currentWssRoute.relayPort, currentWssRoute.domain.c_str(), currentWssRoute.path.c_str(), currentAddress.c_str(), (unsigned int) currentPort);
        } else {
            DEBUG_D("connection(%p) mtproxy_startup connect_start proxy_state=%d secret_kind=%s is_faketls=%d domain_len=%d profile=%s effective_profile=%s clienthello_fragment=%d server_hello_parser=%s connection_pattern=%s record_sizing=%d timing=%d startup_cover=%d address=%s port=%u", this, (int) proxyAuthState, currentSecretKind, currentSecretIsFakeTls ? 1 : 0, (int) currentSecretDomain.size(), mtProxyTlsProfileName(currentProxyTlsProfile), mtProxyTlsProfileName(currentEffectiveProxyTlsProfile), currentClientHelloFragmentation, mtProxyServerHelloParserName(currentServerHelloParserMode), mtProxyConnectionPatternModeName(currentConnectionPatternMode), currentRecordSizingMode, currentTimingMode, currentStartupCoverMode, currentAddress.c_str(), (unsigned int) currentPort);
        }
    }
    openConnectionInternal(ipv6);
}

void ConnectionSocket::openConnectionInternal(bool ipv6) {
    if (isCurrentTransportWss()) {
        const char *createAction = ipv6 ? "create_wss_ipv6_socket" : "create_wss_socket";
        if (!canCreateSocket(createAction) || currentWssTransport == nullptr) {
            closeSocket(1, -1);
            return;
        }
        std::string diagnostic;
        const sockaddr *address = ipv6
                ? reinterpret_cast<const sockaddr *>(&socketAddress6)
                : reinterpret_cast<const sockaddr *>(&socketAddress);
        const socklen_t addressLength = ipv6 ? sizeof(socketAddress6) : sizeof(socketAddress);
        // ZaStoGram WARP entry hop (opt-in): the first hop goes to a loopback port that the tunnel carries on.
        sockaddr_in warpAddress;
        if (!ipv6 && tgnet::naive::WarpRedirect(socketAddress, &warpAddress)) {
            address = reinterpret_cast<const sockaddr *>(&warpAddress);
        }
        // A spare from the pool has already done TCP, TLS and the upgrade; its
        // first EPOLLOUT below goes straight to on_connected.
        std::unique_ptr<tgnet::wss::Socket> pooled = (ipv6 || std::strcmp(currentWssTransport->transportName(), "naive") == 0)
                ? nullptr
                : ConnectionsManager::getInstance(instanceNum).takePooledWssSocket(currentWssRoute);
        if (pooled != nullptr) {
            // A Cloudflare front spare may sit on another front than the one
            // asked for; the connection reports and marks the one it uses.
            currentWssRoute = pooled->route();
            currentWssTransport = std::move(pooled);
            if (LOGS_ENABLED) DEBUG_D("connection(%p) wss_startup pool_hit domain=%s", this, currentWssRoute.domain.c_str());
        } else if (!currentWssTransport->open(address, addressLength, &diagnostic)) {
            proxyCheckDiagnostic = diagnostic.empty() ? "wss_tcp_connect_failed" : diagnostic;
            if (LOGS_ENABLED) DEBUG_E("connection(%p) wss_startup open failed diagnostic=%s", this, proxyCheckDiagnostic.c_str());
            closeSocket(1, -1);
            return;
        }
        setSocketFd(currentWssTransport->fd(), createAction);
        if (socketFd < 0) {
            closeSocket(1, -1);
            return;
        }
        setTransportState(TransportState::TcpConnecting, "wss_socket_connect_start");
        // OpenSSL can switch between WANT_READ and WANT_WRITE while the TLS
        // handshake is in flight. A level-triggered WSS fd makes each desired
        // direction observable; edge-triggered epoll can lose the writable
        // edge during that switch and leave the client in "Connecting" until
        // the request timeout.
        eventMask.events = EPOLLOUT | EPOLLIN | EPOLLRDHUP | EPOLLERR;
        eventMask.data.ptr = eventObject;
        if (!canRegisterEpollSocket()
                || !stateMachine.epollCtlAdd(ConnectionsManager::getInstance(instanceNum).epolFd)) {
            if (LOGS_ENABLED) DEBUG_E("connection(%p) epoll_ctl, adding WSS socket failed", this);
            closeSocket(1, -1);
            return;
        }
        setEpollRegistered(true, "wss_epoll_ctl_add");
        setTransportState(TransportState::EpollRegistered, "wss_epoll_ctl_add");
        wssOpenTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
        proxyCheckDiagnostic = "wss_tls_handshake";
        adjustWriteOp();
        return;
    }
    if (isCurrentMtProxyConnection() && scheduleMtProxyEndpointCircuitBreakerIfNeeded(ipv6)) {
        return;
    }
    if (proxyAuthState >= 10) {
        if (scheduleProxyHandshakeAdmissionIfNeeded(ipv6, MT_PROXY_HANDSHAKE_TIMER_ADMISSION)) {
            return;
        }
    }
    int epolFd = ConnectionsManager::getInstance(instanceNum).epolFd;
    if (!canConfigureOpenSocket()) {
        closeSocket(1, -1);
        return;
    }
    int yes = 1;
    if (setsockopt(socketFd, IPPROTO_TCP, TCP_NODELAY, &yes, sizeof(int))) {
        if (LOGS_ENABLED) DEBUG_E("connection(%p) set TCP_NODELAY failed", this);
    }
#ifdef DEBUG_VERSION
    int size = 4 * 1024 * 1024;
    if (setsockopt(socketFd, SOL_SOCKET, SO_SNDBUF, &size, sizeof(int))) {
        if (LOGS_ENABLED) DEBUG_E("connection(%p) set SO_SNDBUF failed", this);
    }
    if (setsockopt(socketFd, SOL_SOCKET, SO_RCVBUF, &size, sizeof(int))) {
        if (LOGS_ENABLED) DEBUG_E("connection(%p) set SO_RCVBUF failed", this);
    }
#endif

    if (fcntl(socketFd, F_SETFL, O_NONBLOCK) == -1) {
        if (LOGS_ENABLED) DEBUG_E("connection(%p) set O_NONBLOCK failed", this);
        closeSocket(1, -1);
        return;
    }

    if (isCurrentMtProxyConnection() && scheduleMtProxyEndpointTcpConnectGateIfNeeded(ipv6)) {
        return;
    }

    const bool directTransport = isCurrentDirectConnection();
    if (!directTransport) {
        finishMtProxyPreTcpWait("socket_connect_start");
        publishProxyConnectionStage("socket_connect_start");
        setMtProxyTcpConnectAttemptStarted(true, "socket_connect_start");
        proxyCheckDiagnostic = MtProxyPhase::TcpNotConnected;
    }
    setTransportState(TransportState::TcpConnecting, "socket_connect_start");
    if (LOGS_ENABLED && !directTransport) DEBUG_D("connection(%p) %s socket_connect_start ipv6=%d state=%d", this, currentTransportWss ? "wss_startup" : "mtproxy_startup", ipv6 ? 1 : 0, (int) proxyAuthState);
    if (!canStartTcpConnect()) {
        closeSocket(1, -1);
        return;
    }
    sockaddr_in warpPlainAddress;
    sockaddr *plainAddress = ipv6 ? (sockaddr *) &socketAddress6 : (sockaddr *) &socketAddress;
    if (!ipv6 && tgnet::naive::WarpRedirect(socketAddress, &warpPlainAddress)) {  // ZaStoGram WARP entry hop (opt-in)
        plainAddress = (sockaddr *) &warpPlainAddress;
    }
    if (!stateMachine.connectNativeSocket(plainAddress, (socklen_t) (ipv6 ? sizeof(sockaddr_in6) : sizeof(sockaddr_in)))) {
        closeSocket(1, -1);
    } else {
        eventMask.events = EPOLLOUT | EPOLLIN | EPOLLRDHUP | EPOLLERR | EPOLLET;
        eventMask.data.ptr = eventObject;
        if (!canRegisterEpollSocket()) {
            closeSocket(1, -1);
            return;
        }
        if (!stateMachine.epollCtlAdd(epolFd)) {
            if (LOGS_ENABLED) DEBUG_E("connection(%p) epoll_ctl, adding socket failed", this);
            closeSocket(1, -1);
        } else {
            setEpollRegistered(true, "epoll_ctl_add");
            setTransportState(TransportState::EpollRegistered, "epoll_ctl_add");
            announceWebProxyStream();
        }
    }
    if (epollRegistered && (adjustWriteOpAfterResolve || adjustWriteOpAfterPreTcpGate)) {
        if (adjustWriteOpAfterResolve) {
            setAdjustWriteOpAfterResolve(false, "epoll_ctl_add");
        }
        if (adjustWriteOpAfterPreTcpGate) {
            setAdjustWriteOpAfterPreTcpGate(false, "epoll_ctl_add");
        }
        adjustWriteOp();
    }
}

int32_t ConnectionSocket::checkSocketError(int32_t *error) {
    if (!canCheckSocketError()) {
        return true;
    }
    int ret;
    int code;
    socklen_t len = sizeof(int);
    ret = getsockopt(socketFd, SOL_SOCKET, SO_ERROR, &code, &len);
    if (ret != 0 || code != 0) {
        if (LOGS_ENABLED) DEBUG_E("socket error 0x%x code 0x%x", ret, code);
    }
    *error = code;
    return (ret || code) != 0;
}

// closeSocket is an ordered pipeline; the step order below is load-bearing and
// machine-checked by Tools/check_mtproxy_transport_state.py. Key constraints:
// the diagnostic must be fully resolved (step 3) before anything is logged or
// published (steps 4-5); the endpoint failure must be recorded (step 5) while
// the probe lease/owner token is still live (released in step 6); and
// onDisconnected must be the very last statement (step 8) because the
// Connection layer reads the resolved diagnostic and the suggested reconnect
// hold from this object.
void ConnectionSocket::closeSocket(int32_t reason, int32_t error) {
    // The pipeline below is structural: each step is a named method and the
    // guard suite pins their order. Step semantics live on the methods.
    // [close-step 1/8] Reentry guard: a socket is closed exactly once.
    if (!closeStepReentryGuard(reason, error)) {
        return;
    }
    // [close-step 2/8] Transport gate.
    closeStepTransportGate();
    // [close-step 3/8] Diagnostic resolution: the only inter-step data flow.
    CloseDiagnosticResolution closeResolution = closeStepResolveDiagnostic(reason, error);
    // [close-step 4/8] Observability.
    closeStepLogDisconnect(reason, error, closeResolution);
    // [close-step 5/8] Verdict publication (before the probe lease release).
    closeStepPublishVerdict(reason, closeResolution);
    // [close-step 6/8] Resource release.
    closeStepReleaseResources();
    // [close-step 7/8] OS teardown.
    closeStepOsTeardown();
    // [close-step 8/8] State reset, then notify the Connection layer last.
    closeStepResetStateAndNotify(reason, error);
}

void ConnectionSocket::onEvent(uint32_t events) {
    if (!canProcessEpollEvent()) {
        return;
    }
    if (isCurrentTransportWss()) {
        std::vector<std::vector<uint8_t>> payloads;
        std::string diagnostic;
        const bool transportAlive = currentWssTransport->onEvent(events, payloads, &diagnostic);
        if (transportAlive && currentWssTransport->isReady() && !onConnectedSent) {
            lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
            proxyCheckDiagnostic = MtProxyPhase::PostHandshakeNoAppdata;
            setTransportState(TransportState::MtprotoReady, "wss_ready");
            if (LOGS_ENABLED) DEBUG_D("connection(%p) wss_startup on_connected", this);
            if (!canNotifyConnected("wss_ready")) {
                // EPOLLOUT stays armed until on_connected (adjustWriteOp);
                // returning here would spin the network thread.
                closeSocket(1, -1);
                return;
            }
            onConnected();
            setConnectedNotified(true, "wss_ready");
            if (isDisconnected() || currentWssTransport == nullptr) {
                // onConnected() may close the socket (a failed epoll_ctl in adjustWriteOp),
                // and closing drops the transport this function keeps using below.
                return;
            }
        }
        // Deliver payloads before acting on a transport failure: the frames
        // drained ahead of an EOF may carry the server's transport error code,
        // and MTProto needs it to recover (e.g. regenerate an auth key on -404)
        // instead of blindly reconnecting with the same state.
        if (!dispatchWssPayloads(payloads)) {
            return;
        }
        if (isDisconnected() || currentWssTransport == nullptr) {
            return;
        }
        // Only between packets: cutting a larger answer in the middle would
        // resend it and cut it again forever. A part too big for the tunnel
        // freezes instead, and the file loader then asks for smaller parts.
        if (transportAlive
                && currentWssRoute.tunnel
                && currentWssTransport->receivedBytes() >= WSS_TUNNEL_ROTATE_BYTES
                && !hasPartialIncomingPacket()) {
            wssTunnelRotating = true;
            closeSocket(0, 0);
            return;
        }
        if (!transportAlive) {
            proxyCheckDiagnostic = diagnostic.empty() ? "wss_transport_failed" : diagnostic;
            if (LOGS_ENABLED) DEBUG_E("connection(%p) wss_startup failed diagnostic=%s", this, proxyCheckDiagnostic.c_str());
            closeSocket(1, -1);
            return;
        }
        if (currentWssTransport->isReady() && !flushWssStream(&diagnostic)) {
            if (LOGS_ENABLED) DEBUG_E("connection(%p) wss_startup write failed diagnostic=%s", this, diagnostic.c_str());
            closeSocket(1, -1);
            return;
        }
        adjustWriteOp();
        return;
    }
    if (events & EPOLLIN) {
        int32_t error;
        if (checkSocketError(&error) != 0) {
            closeSocket(1, error);
            return;
        } else {
            if (!canReceiveRawSocketBytes()) {
                closeSocket(1, -1);
                return;
            }
            ssize_t readCount;
            NativeByteBuffer *buffer = ConnectionsManager::getInstance(instanceNum).networkBuffer;
            while (true) {
                buffer->rewind();
                readCount = stateMachine.recvBytes(buffer->bytes(), READ_BUFFER_SIZE, 0);
                int err = errno;
//                if (LOGS_ENABLED) DEBUG_D("connection(%p) recv resulted with %d, errno=%d", this, readCount, err);
                if (readCount < 0) {
                    if (err == EINTR) {
                        continue;
                    }
                    if (err == EAGAIN || err == EWOULDBLOCK) {
                        break;
                    }
                    closeSocket(1, -1);
                    if (LOGS_ENABLED) DEBUG_E("connection(%p) recv failed", this);
                    return;
                }
                if (readCount > 0) {
                    buffer->limit((uint32_t) readCount);
                    lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
                    if (proxyAuthState == 11) {
                        if (pendingClientHello != nullptr && pendingClientHelloOffset < pendingClientHelloSize && LOGS_ENABLED) {
                            DEBUG_D("connection(%p) mtproxy_startup server_data_before_client_hello_complete pending_hello=%u/%u read=%d", this, pendingClientHelloOffset, pendingClientHelloSize, (int) readCount);
                        }
                        if (LOGS_ENABLED) DEBUG_D("connection(%p) TLS received %d", this, (int) readCount);
                        bool firstPostClientHelloRead = bytesRead == 0;
                        size_t newBytesRead = bytesRead + readCount;
                        if (newBytesRead > MT_PROXY_SERVER_FLIGHT_MAX_BYTES) {
                            proxyCheckDiagnostic = "unrecognized_response_after_client_hello";
                            closeMtProxyPostClientHelloResponse(proxyCheckDiagnostic.c_str(), "server_hello_too_much_data", -1);
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS client hello too much data", this);
                            return;
                        }
                        std::memcpy(tempBuffer->bytes + bytesRead, buffer->bytes(), (size_t) readCount);
                        if (firstPostClientHelloRead) {
                            logMtProxyTlsAfterClientHello(newBytesRead);
                        }
                        if (mtProxyServerFlightLooksLikeTlsAlert(tempBuffer->bytes, newBytesRead)
                                && normalizeMtProxyServerHelloParserOption(currentServerHelloParserMode) != MT_PROXY_SERVER_HELLO_PARSER_TLS_ALERT_EXACT_DESC) {
                            bytesRead = newBytesRead;
                            closeMtProxyPostClientHelloResponse("tls_alert_after_client_hello", "tls_alert_record", -1);
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS alert after ClientHello", this);
                            return;
                        }
                        if (newBytesRead < 5) {
                            bytesRead = newBytesRead;
                            return;
                        }

                        MtProxyServerFlightParseResult parseResult = mtProxyParseServerHelloFlight(currentSecret, tempBuffer->bytes + MT_PROXY_SERVER_FLIGHT_MAX_BYTES, tempBuffer->bytes, newBytesRead, currentServerHelloParserMode);
                        if (parseResult.invalid) {
                            tlsHashMismatch = true;
                            bytesRead = newBytesRead;
                            closeMtProxyPostClientHelloResponse(std::strcmp(parseResult.reason, "tls_alert_exact_desc") == 0 ? "tls_alert_after_client_hello" : "unrecognized_response_after_client_hello", parseResult.reason, -1);
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS server hello parse invalid parser=%s reason=%s candidate=%zu", this, mtProxyServerHelloParserName(currentServerHelloParserMode), parseResult.reason, parseResult.candidateBytes);
                            return;
                        }
                        if (parseResult.waitMore) {
                            if (LOGS_ENABLED && std::strcmp(parseResult.reason, "server_hello_tail_data_wait") == 0) {
                                DEBUG_D("connection(%p) TLS server hello wait for tail data parser=%s reason=%s bytes=%zu candidate=%zu", this, mtProxyServerHelloParserName(currentServerHelloParserMode), parseResult.reason, newBytesRead, parseResult.candidateBytes);
                            } else if (LOGS_ENABLED) {
                                DEBUG_D("connection(%p) TLS server hello wait parser=%s reason=%s bytes=%zu candidate=%zu", this, mtProxyServerHelloParserName(currentServerHelloParserMode), parseResult.reason, newBytesRead, parseResult.candidateBytes);
                            }
                            bytesRead = newBytesRead;
                            return;
                        }
                        if (!parseResult.matched) {
                            proxyCheckDiagnostic = MtProxyPhase::ServerHelloHmacMismatch;
                            serverHelloHmacMismatchObserved = true;
                            if (serverHelloHmacMismatchTime == 0) {
                                serverHelloHmacMismatchTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
                                scheduleProxyHandshakeAdmissionTimer((uint32_t) MT_PROXY_SERVER_HELLO_HMAC_WAIT_MS, MT_PROXY_HANDSHAKE_TIMER_SERVER_HELLO, proxyHandshakeAdmissionIpv6);
                            }
                            if (LOGS_ENABLED) DEBUG_D("connection(%p) TLS server hello hmac wait parser=%s bytes=%zu candidate=%zu", this, mtProxyServerHelloParserName(currentServerHelloParserMode), newBytesRead, parseResult.candidateBytes);
                            bytesRead = newBytesRead;
                            return;
                        }
                        serverHelloHmacMismatchObserved = false;
                        serverHelloHmacMismatchTime = 0;
                        publishProxyConnectionStage("server_hello_hmac_ok");
                        MtProxyEndpointRecorder::recordHandshakeOk(mtProxyEndpointSuccessContext("server_hello_hmac_ok"), mtProxyEndpointRecorderCallbacks());
                        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup server_hello_hmac_ok parser=%s bytes=%zu flight=%zu extra=%zu", this, mtProxyServerHelloParserName(currentServerHelloParserMode), parseResult.matchedBytes, parseResult.appFlightBytes, newBytesRead - parseResult.matchedBytes);
                        releaseProxyHandshakeAdmission(true, "server_hello_hmac_ok");
                        proxyCheckDiagnostic = MtProxyPhase::PostHandshakeNoAppdata;
                        setTlsState(1, "server_hello_hmac_ok");
                        startMtProxyStartupCover();
                        setTransportState(TransportState::MtprotoReady, "server_hello_hmac_ok");
                        setProxyAuthState(0, "server_hello_hmac_ok");
                        bytesRead = 0;
                        adjustWriteOp();
                    } else if (proxyAuthState == 2) {
                        if (readCount == 2) {
                            uint8_t auth_method = buffer->bytes()[1];
                            if (auth_method == 0xff) {
                                closeSocket(1, -1);
                                if (LOGS_ENABLED) DEBUG_E("connection(%p) unsupported proxy auth method", this);
                            } else if (auth_method == 0x02) {
                                if (LOGS_ENABLED) DEBUG_D("connection(%p) proxy auth required", this);
                                setProxyAuthState(3, "socks_auth_required");
                            } else if (auth_method == 0x00) {
                                setProxyAuthState(5, "socks_no_auth");
                            }
                            adjustWriteOp();
                        } else {
                            closeSocket(1, -1);
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) invalid proxy response on state 2", this);
                        }
                    } else if (proxyAuthState == 4) {
                        if (readCount == 2) {
                            uint8_t auth_method = buffer->bytes()[1];
                            if (auth_method != 0x00) {
                                closeSocket(1, -1);
                                if (LOGS_ENABLED) DEBUG_E("connection(%p) auth invalid", this);
                            } else {
                                setProxyAuthState(5, "socks_auth_ok");
                            }
                            adjustWriteOp();
                        } else {
                            closeSocket(1, -1);
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) invalid proxy response on state 4", this);
                        }
                    } else if (proxyAuthState == 6) {
                        if (readCount > 2) {
                            uint8_t status = buffer->bytes()[1];
                            if (status == 0x00) {
                                if (LOGS_ENABLED) DEBUG_D("connection(%p) connected via proxy", this);
                                setProxyAuthState(0, "socks_connected");
                                adjustWriteOp();
                            } else {
                                closeSocket(1, -1);
                                if (LOGS_ENABLED) DEBUG_E("connection(%p) invalid proxy status on state 6, 0x%x", this, status);
                            }
                        } else {
                            closeSocket(1, -1);
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) invalid proxy response on state 6", this);
                        }
                    } else if (proxyAuthState == 0) {
                        if (ConnectionsManager::getInstance(instanceNum).delegate != nullptr) {
                            ConnectionsManager::getInstance(instanceNum).delegate->onBytesReceived((int32_t) readCount, currentNetworkType, instanceNum);
                        }
                        if (tlsState != 0) {
                            while (buffer->hasRemaining()) {
                                size_t newBytesRead = buffer->remaining();
                                if (tlsBuffer != nullptr) {
                                    newBytesRead += tlsBuffer->position();
                                    if (tlsBufferSized) {
                                        newBytesRead += 5;
                                    }
                                }
                                if (newBytesRead >= 5) {
                                    if (tlsBuffer == nullptr || !tlsBufferSized) {
                                        uint32_t pos = buffer->position();

                                        uint8_t offset = 0;
                                        uint8_t header[5];
                                        if (tlsBuffer != nullptr) {
                                            offset = (uint8_t) tlsBuffer->position();
                                            memcpy(header, tlsBuffer->bytes(), offset);
                                            tlsBuffer->reuse();
                                            tlsBuffer = nullptr;
                                        }
                                        memcpy(header + offset, buffer->bytes() + pos, (uint8_t) (5 - offset));

                                        if (header[1] != 0x03 || header[2] != 0x03) {
                                            closeSocket(1, -1);
                                            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS response version mismatch type=0x%02x version=0x%02x%02x", this, header[0], header[1], header[2]);
                                            return;
                                        }
                                        uint32_t len1 = (header[3] << 8) + header[4];
                                        if (header[0] == MT_PROXY_TLS_RECORD_APPLICATION_DATA && len1 == 0) {
                                            buffer->position(pos + (5 - offset));
                                            tlsBufferRecordType = 0;
                                            if (LOGS_ENABLED) DEBUG_D("connection(%p) TLS response empty application data skipped", this);
                                            continue;
                                        }
                                        if (header[0] == MT_PROXY_TLS_RECORD_CHANGE_CIPHER_SPEC && len1 != 1) {
                                            closeSocket(1, -1);
                                            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS response CCS len invalid %u", this, len1);
                                            return;
                                        }
                                        if (header[0] == MT_PROXY_TLS_RECORD_ALERT && len1 != 2) {
                                            closeSocket(1, -1);
                                            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS response alert len invalid %u", this, len1);
                                            return;
                                        }
                                        if (header[0] != MT_PROXY_TLS_RECORD_APPLICATION_DATA && header[0] != MT_PROXY_TLS_RECORD_CHANGE_CIPHER_SPEC && header[0] != MT_PROXY_TLS_RECORD_ALERT) {
                                            closeSocket(1, -1);
                                            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS response record type mismatch 0x%02x", this, header[0]);
                                            return;
                                        }
                                        if (len1 > 64 * 1024) {
                                            closeSocket(1, -1);
                                            if (LOGS_ENABLED) DEBUG_E("connection(%p) TLS response len1 invalid", this);
                                            return;
                                        } else {
                                            tlsBuffer = BuffersStorage::getInstance().getFreeBuffer(len1);
                                            tlsBufferRecordType = header[0];
                                            tlsBufferSized = true;
                                            buffer->position(pos + (5 - offset));
                                        }
                                    } else {
                                        if (LOGS_ENABLED) DEBUG_D("connection(%p) TLS response new data %d", this, buffer->remaining());
                                    }
                                    buffer->limit(std::min(buffer->position() + tlsBuffer->remaining(), buffer->limit()));
                                    tlsBuffer->writeBytes(buffer);
                                    buffer->limit((uint32_t) readCount);
                                    if (tlsBuffer->remaining() == 0) {
                                        tlsBuffer->rewind();
                                        if (tlsBufferRecordType == MT_PROXY_TLS_RECORD_APPLICATION_DATA) {
                                            if (!mtproxyFirstTlsDataReceivedLogged) {
                                                mtproxyFirstTlsDataReceivedLogged = true;
                                                firstTransportPacketReceived = true;
                                                dataPathProven = true;
                                                mtproxyFirstTlsFrameSentTime = 0;
                                                mtproxyFirstDataReceivedTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
                                                proxyCheckDiagnostic = "dropped_after_appdata";
                                                MtProxySocketObservation observation;
                                                observation.phase = MtProxyPhase::FirstTlsAppRecv;
                                                observation.reason = MtProxyPhase::FirstTlsAppRecv;
                                                publishMtProxySocketObservation(observation);
                                                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup first_tls_app_recv payload=%d", this, tlsBuffer->limit());
                                                MtProxyEndpointRecorder::recordDataPathSuccess(mtProxyEndpointSuccessContext("first_tls_app_recv"), mtProxyEndpointRecorderCallbacks());
                                            }
                                            if (!canDeliverReceivedData("first_tls_app_recv")) {
                                                closeSocket(1, -1);
                                                return;
                                            }
                                            onReceivedData(tlsBuffer);
                                            if (tlsBuffer == nullptr) {
                                                return;
                                            }
                                        } else if (tlsBufferRecordType == MT_PROXY_TLS_RECORD_CHANGE_CIPHER_SPEC) {
                                            if (LOGS_ENABLED) DEBUG_D("connection(%p) TLS response ChangeCipherSpec skipped", this);
                                        } else if (tlsBufferRecordType == MT_PROXY_TLS_RECORD_ALERT) {
                                            if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_disconnect tls_alert", this);
                                            tlsBuffer->reuse();
                                            tlsBuffer = nullptr;
                                            tlsBufferRecordType = 0;
                                            closeSocket(1, 0);
                                            return;
                                        }
                                        tlsBuffer->reuse();
                                        tlsBuffer = nullptr;
                                        tlsBufferRecordType = 0;
                                    } else {
                                        if (LOGS_ENABLED) DEBUG_D("connection(%p) TLS response wait for more data, total size %d, left %d", this, tlsBuffer->limit(), tlsBuffer->remaining());
                                    }
                                } else {
                                    if (tlsBuffer == nullptr) {
                                        tlsBuffer = BuffersStorage::getInstance().getFreeBuffer(4);
                                        tlsBufferSized = false;
                                    }
                                    tlsBuffer->writeBytes(buffer);
                                    if (LOGS_ENABLED) DEBUG_D("connection(%p) TLS response wait for more data, not enough bytes for header, total = %d", this, (int) tlsBuffer->position());
                                }
                            }
                        } else {
                            markMtProxyFirstPlainDataReceived((uint32_t) readCount);
                            stateMachine.directStep.receivedBytes += (uint64_t) readCount;
                            if (!canDeliverReceivedData("first_mtproxy_packet_recv")) {
                                closeSocket(1, -1);
                                return;
                            }
                            onReceivedData(buffer);
                        }
                    }
                } else if (readCount == 0) {
                    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup recv_eof proxy_state=%d tls_state=%d", this, (int) proxyAuthState, (int) tlsState);
                    if (proxyAuthState == 11 && proxyHandshakeClientHelloSentTime != 0 && bytesRead == 0) {
                        proxyCheckDiagnostic = "server_closed_after_client_hello";
                    } else if (proxyAuthState == 11 && proxyHandshakeClientHelloSentTime != 0 && bytesRead > 0) {
                        logMtProxyTlsAfterClientHello(bytesRead);
                        proxyCheckDiagnostic = classifyMtProxyPostClientHelloResponse(bytesRead);
                    }
                    closeSocket(1, 0);
                    return;
                }
//                if (readCount != READ_BUFFER_SIZE) {
//                    break;
//                }
            }
        }
    }
    if (events & EPOLLOUT) {
        int32_t error;
        if (checkSocketError(&error) != 0) {
            closeSocket(1, error);
            return;
        } else {
            if (!mtproxySocketConnectedLogged && isCurrentMtProxyConnection()) {
                setMtProxySocketConnectedLogged(true, "socket_connected");
                proxyCheckDiagnostic = "tcp_connected_no_pong";
                publishProxyConnectionStage("socket_connected");
                mtProxyProbeLease.touch(ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis());
                releaseMtProxyEndpointTcpConnect("socket_connected");
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup socket_connected state=%d tls=%d secret_kind=%s", this, (int) proxyAuthState, (int) tlsState, currentSecretKind);
            }
            if (proxyAuthState != 0) {
                if (proxyAuthState >= 10) {
                    if (proxyAuthState == 10) {
                        lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
                        tlsHashMismatch = false;
                        serverHelloHmacMismatchObserved = false;
                        serverHelloHmacMismatchTime = 0;
                        setProxyAuthState(11, "client_hello_prepare");
                        setTransportState(TransportState::FaketlsHandshake, "client_hello_prepare");
                        const char *profileName = mtProxyTlsProfileName(currentEffectiveProxyTlsProfile);
                        // The same composer the "Check connection" probe uses for every profile (FakeTlsClientHello.h).
                        uint32_t size = 0;
                        if (!composeFakeTlsClientHello(currentEffectiveProxyTlsProfile, currentClientHelloSni, currentSecretDomain, currentSecret, ConnectionsManager::getInstance(instanceNum).getCurrentTime(), tempBuffer->bytes, &size)) {
                            closeSocket(1, -1);
                            return;
                        }
                        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup profile selected=%s id=%d mode=%s server_hello_parser=%s sni_variant=%s client_hello_sni=%s hello=%u", this, profileName, (int) normalizeMtProxyTlsProfile(currentEffectiveProxyTlsProfile), mtProxyTlsProfileName(currentProxyTlsProfile), mtProxyServerHelloParserName(currentServerHelloParserMode), MtProxyAdaptivePolicy::sniVariantName(currentRecipeSniVariant), currentClientHelloSni.empty() ? "none" : currentClientHelloSni.c_str(), size);
                        logClientHelloFingerprint(this, profileName, tempBuffer->bytes, size);
                        bytesRead = 0;

                        if (!buildPendingClientHello(size)) {
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) ClientHello pending buffer build failed", this);
                            closeSocket(1, -1);
                            return;
                        }
                    }
                    if (proxyAuthState == 11 && pendingClientHello != nullptr) {
                        uint32_t size = pendingClientHelloSize;
                        if (!sendPendingClientHello()) {
                            return;
                        }
                        if (pendingClientHello != nullptr && pendingClientHelloOffset < pendingClientHelloSize) {
                            return;
                        }
                        clearPendingClientHello();
                        proxyCheckDiagnostic = MtProxyPhase::FaketlsServerHelloWaitTimeout;
                        publishProxyConnectionStage("client_hello_sent");
                        mtProxyProbeLease.touch(ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis());
                        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup client_hello_sent bytes=%u expected=%u domain_len=%d sni_variant=%s", this, size, size, (int) currentClientHelloSni.size(), MtProxyAdaptivePolicy::sniVariantName(currentRecipeSniVariant));
                        markProxyHandshakeClientHelloSent();
                        adjustWriteOp();
                    }
                } else {
                    if (proxyAuthState == 1) {
                        if (!canSendSocksHandshakeFrame("socks_method_select", 1)) {
                            return;
                        }
                        if (!canSendRawSocketBytes("raw_socks_method_send")) {
                            return;
                        }
                        lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
                        tempBuffer->bytes[0] = 0x05;
                        tempBuffer->bytes[1] = 0x02;
                        tempBuffer->bytes[2] = 0x00;
                        tempBuffer->bytes[3] = 0x02;
                        if (stateMachine.sendBytes(tempBuffer->bytes, 4, 0) < 0) {
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) send failed", this);
                            closeSocket(1, -1);
                            return;
                        }
                        setProxyAuthState(2, "socks_method_sent");
                        adjustWriteOp();
                    } else if (proxyAuthState == 3) {
                        if (!canSendSocksHandshakeFrame("socks_auth", 3)) {
                            return;
                        }
                        if (!canSendRawSocketBytes("raw_socks_auth_send")) {
                            return;
                        }
                        tempBuffer->bytes[0] = 0x01;
                        uint8_t len1 = (uint8_t) currentSocksUsername.length();
                        uint8_t len2 = (uint8_t) currentSocksPassword.length();
                        tempBuffer->bytes[1] = len1;
                        memcpy(tempBuffer->bytes + 2, currentSocksUsername.c_str(), len1);
                        tempBuffer->bytes[2 + len1] = len2;
                        memcpy(tempBuffer->bytes + 3 + len1, currentSocksPassword.c_str(), len2);
                        if (stateMachine.sendBytes(tempBuffer->bytes, 3 + len1 + len2, 0) < 0) {
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) send failed", this);
                            closeSocket(1, -1);
                            return;
                        }
                        setProxyAuthState(4, "socks_auth_sent");
                        adjustWriteOp();
                    } else if (proxyAuthState == 5) {
                        if (!canSendSocksHandshakeFrame("socks_connect", 5)) {
                            return;
                        }
                        if (!canSendRawSocketBytes("raw_socks_connect_send")) {
                            return;
                        }
                        tempBuffer->bytes[0] = 0x05;
                        tempBuffer->bytes[1] = 0x01;
                        tempBuffer->bytes[2] = 0x00;
                        tempBuffer->bytes[3] = (uint8_t) (isIpv6 ? 0x04 : 0x01);
                        uint16_t networkPort = ntohs(currentPort);
                        inet_pton(isIpv6 ? AF_INET6 : AF_INET, currentAddress.c_str(), tempBuffer->bytes + 4);
                        memcpy(tempBuffer->bytes + 4 + (isIpv6 ? 16 : 4), &networkPort, sizeof(uint16_t));
                        if (stateMachine.sendBytes(tempBuffer->bytes, 4 + (isIpv6 ? 16 : 4) + 2, 0) < 0) {
                            if (LOGS_ENABLED) DEBUG_E("connection(%p) send failed", this);
                            closeSocket(1, -1);
                            return;
                        }
                        setProxyAuthState(6, "socks_connect_sent");
                        adjustWriteOp();
                    }
                }
            } else {
                if (!onConnectedSent) {
                    lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
                    setTransportState(TransportState::MtprotoReady, "on_connected");
                    publishProxyConnectionStage("on_connected");
                    if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup on_connected tls=%d", this, (int) tlsState);
                    if (!canNotifyConnected("on_connected")) {
                        return;
                    }
                    onConnected();
                    setConnectedNotified(true, "on_connected");
                }
                if (tlsState != 0 && pendingTlsFrame != nullptr) {
                    if (!sendPendingTlsFrame()) {
                        return;
                    }
                    if (pendingTlsFrame != nullptr) {
                        return;
                    }
                }
                if (tlsState != 0 && scheduleMtProxyDataTimingIfNeeded()) {
                    return;
                }

                NativeByteBuffer *buffer = ConnectionsManager::getInstance(instanceNum).networkBuffer;
                buffer->clear();
                outgoingByteStream->get(buffer);
                buffer->flip();
                uint32_t remaining = buffer->remaining();
                if (remaining) {
                    ssize_t sentLength;
                    if (tlsState != 0) {
                        if (!buildPendingTlsFrame(buffer, remaining)) {
                            return;
                        }
                        if (!sendPendingTlsFrame()) {
                            return;
                        }
                    } else {
                        if (!canSendPlainMtProtoPayload()) {
                            return;
                        }
                        if (!canSendRawSocketBytes("raw_plain_mtproto_send")) {
                            return;
                        }
                        if ((sentLength = stateMachine.sendBytes(buffer->bytes(), remaining, 0)) < 0) {
                            if (LOGS_ENABLED) DEBUG_D("connection(%p) send failed", this);
                            closeSocket(1, -1);
                            return;
                        } else {
                            if (ConnectionsManager::getInstance(instanceNum).delegate != nullptr) {
                                ConnectionsManager::getInstance(instanceNum).delegate->onBytesSent((int32_t) sentLength, currentNetworkType, instanceNum);
                            }
                            markMtProxyFirstPlainDataSent((uint32_t) sentLength);
                            noteDirectStepSent((uint32_t) sentLength);
                            outgoingByteStream->discard((uint32_t) sentLength);
                            adjustWriteOp();
                        }
                    }
                }
            }
        }
    }
    if (events & EPOLLHUP) {
        if (LOGS_ENABLED) DEBUG_E("socket event has EPOLLHUP");
        closeSocket(1, -1);
        return;
    } else if (events & EPOLLRDHUP) {
        if (LOGS_ENABLED) DEBUG_E("socket event has EPOLLRDHUP");
        closeSocket(1, -1);
        return;
    }
    if (events & EPOLLERR) {
        int32_t error = -1;
        checkSocketError(&error);
        if (LOGS_ENABLED) DEBUG_E("connection(%p) epoll error code=%d", this, error);
        closeSocket(1, error);
        return;
    }
}

void ConnectionSocket::writeBuffer(uint8_t *data, uint32_t size) {
    if (!canQueueOutboundBuffer("writeBufferRaw")) {
        return;
    }
    NativeByteBuffer *buffer = BuffersStorage::getInstance().getFreeBuffer(size);
    buffer->writeBytes(data, size);
    outgoingByteStream->append(buffer);
    queueAdjustWriteOpAfterOutboundAppend("writeBufferRaw");
}

void ConnectionSocket::writeBuffer(NativeByteBuffer *buffer) {
    if (!canQueueOutboundBuffer("writeBuffer")) {
        if (buffer != nullptr) {
            buffer->reuse();
        }
        return;
    }
    outgoingByteStream->append(buffer);
    queueAdjustWriteOpAfterOutboundAppend("writeBuffer");
}

void ConnectionSocket::adjustWriteOp() {
    if (!waitingForHostResolve.empty()) {
        setAdjustWriteOpAfterResolve(true, "adjustWriteOp_waiting_resolve");
        return;
    }
    if (!canModifyEpollWriteInterest("adjustWriteOp")) {
        return;
    }
    eventMask.events = EPOLLIN | EPOLLRDHUP | EPOLLERR;
    if (!isCurrentTransportWss()) {
        eventMask.events |= EPOLLET;
    }
    bool hasPendingClientHello = pendingClientHello != nullptr && pendingClientHelloOffset < pendingClientHelloSize;
    bool hasPendingTlsFrame = pendingTlsFrame != nullptr && pendingTlsFrameOffset < pendingTlsFrameSize;
    if (isCurrentTransportWss()) {
        const bool hasPendingWssWrite = currentWssTransport->wantsWrite();
        const bool canWriteQueuedApplicationData = outgoingByteStream->hasData()
                && currentWssTransport->canWriteApplicationData();
        // A pooled socket is ready before the connection has anything to send,
        // and on_connected only fires from an epoll event: a download
        // connection, which queues its request after on_connected, waited out
        // its timeout on every pool hit (logs (23): 19 hits, none connected).
        const bool readyButNotAnnounced = currentWssTransport->isReady() && !onConnectedSent;
        if (hasPendingWssWrite || canWriteQueuedApplicationData || readyButNotAnnounced) {
            eventMask.events |= EPOLLOUT;
        }
    } else if ((proxyAuthState == 0 && (hasPendingTlsFrame || outgoingByteStream->hasData() || !onConnectedSent)) || proxyAuthState == 1 || proxyAuthState == 3 || proxyAuthState == 5 || proxyAuthState == 10 || (proxyAuthState == 11 && hasPendingClientHello)) {
        eventMask.events |= EPOLLOUT;
    }
    eventMask.data.ptr = eventObject;
    if (!stateMachine.epollCtlMod(ConnectionsManager::getInstance(instanceNum).epolFd)) {
        if (LOGS_ENABLED) DEBUG_E("connection(%p) epoll_ctl, modify socket failed", this);
        closeSocket(1, -1);
    }
}

void ConnectionSocket::setTimeout(time_t time) {
    timeout = time;
    lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
    if (LOGS_ENABLED) DEBUG_D("connection(%p) set current timeout = %lld", this, (long long) timeout);
}

time_t ConnectionSocket::getTimeout() {
    return timeout;
}

bool ConnectionSocket::checkTimeout(int64_t now) {
    if (isCurrentDirectConnection()) {
        if (checkDirectStepTimeout(now)) {
            return true;
        }
        if (timeout != 0 && (now - lastEventTime) > (int64_t) timeout * 1000) {
            if (!onConnectedSent || hasPendingRequests()) {
                closeSocket(2, 0);
                return true;
            }
            lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
            if (LOGS_ENABLED) DEBUG_D("connection(%p) reset last event time, no requests", this);
        }
        return false;
    }
    if (isCurrentTransportWss()
        && !currentWssTransport->isReady()
        && wssOpenTime > 0) {
        const bool tcpPending = currentWssTransport->handshakePhase() == tgnet::transport::HandshakePhase::None;
        if (now - wssOpenTime > (tcpPending ? WSS_TCP_CONNECT_TIMEOUT_MS : WSS_HANDSHAKE_TIMEOUT_MS)) {
            if (LOGS_ENABLED) DEBUG_D("connection(%p) wss_startup wss_handshake_timeout elapsed=%lld tcp_pending=%d phase=%s", this, (long long) (now - wssOpenTime), tcpPending ? 1 : 0, proxyCheckDiagnostic.c_str());
            currentWssTransport->timedOut();
            closeSocket(2, 0);
            return true;
        }
    }
    if (isCurrentTransportWss()
        && currentWssTransport->isReady()
        && wssFirstFrameSentTime > 0
        && (webProxyStreamClass == WEB_PROXY_STREAM_CLASS_UPLOAD
            || outgoingByteStream->hasData()
            || currentWssTransport->queuedOutputBytes() > 0
            || socketUnsentBytes(currentWssTransport->fd()) > 0)) {
        // WHY: кусок файла в 512 КБ на медленной отдаче или за VPN, который сам
        // подтверждает TCP, уходит дольше сторожа, и отправка перезапускалась
        // с нуля каждые 5,5 с, так и не завершившись; её держит таймаут соединения.
        wssFirstFrameSentTime = now;
    }
    if (isCurrentTransportWss()
        && currentWssTransport->isReady()
        && transportAppDataUnanswered(now, wssFirstFrameSentTime > 0,
                currentWssTransport->handshakePhase() != tgnet::transport::HandshakePhase::FirstDataReceived,
                wssFirstFrameSentTime,
                currentMediaConnection ? WSS_MEDIA_APPDATA_NO_RESPONSE_TIMEOUT_MS : WSS_APPDATA_NO_RESPONSE_TIMEOUT_MS)) {
        if (LOGS_ENABLED) DEBUG_D("connection(%p) wss_startup wss_appdata_no_response_timeout elapsed=%lld", this, (long long) (now - wssFirstFrameSentTime));
        currentWssTransport->noteAppDataTimeout();
        proxyCheckDiagnostic = "wss_appdata_no_response_timeout";
        closeSocket(2, 0);
        return true;
    }
    if (isCurrentMtProxyConnection()
        && currentSecretIsFakeTls
        && proxyCheckDiagnostic == MtProxyPhase::PostHandshakeNoAppdata
        && transportAppDataUnanswered(now, mtproxyFirstTlsFrameSentLogged,
                !mtproxyFirstTlsDataReceivedLogged,
                mtproxyFirstTlsFrameSentTime, MT_PROXY_TLS_APPDATA_NO_RESPONSE_TIMEOUT_MS)) {
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup mtproxy_tls_appdata_no_response_timeout elapsed=%lld", this, (long long) (now - mtproxyFirstTlsFrameSentTime));
        MtProxySocketObservation observation;
        observation.phase = MtProxyPhase::PostHandshakeNoAppdata;
        observation.reason = "mtproxy_tls_appdata_no_response_timeout";
        publishMtProxySocketObservation(observation);
        closeSocket(2, 0);
        return true;
    }
    // The WEB bridge is loopback into a shared carrier: a first reply queued
    // behind other streams is not a DPI blackhole, so it is judged by the
    // carrier in the receive timeout below instead of this 5.5 s probe.
    if (isCurrentMtProxyConnection()
        && !currentSecretIsFakeTls
        && !isCurrentWebProxyBridge()
        && proxyCheckDiagnostic == "mtproxy_packet_sent_no_response"
        && transportAppDataUnanswered(now, mtproxyFirstPlainDataSentLogged,
                !mtproxyFirstPlainDataReceivedLogged,
                mtproxyFirstPlainDataSentTime, MT_PROXY_PLAIN_NO_RESPONSE_TIMEOUT_MS)) {
        if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup mtproxy_packet_no_response_timeout elapsed=%lld", this, (long long) (now - mtproxyFirstPlainDataSentTime));
        publishProxyConnectionStage(proxyCheckDiagnostic.c_str());
        closeSocket(2, 0);
        return true;
    }
    if (isCurrentMtProxyConnection()) {
        MtProxyStartupTimeoutDecision startupDecision = startupTimeline.timeoutDecision(now, mtproxySocketConnectedLogged);
        if (startupDecision.active && !startupDecision.expired) {
            return false;
        }
        if (startupDecision.expired) {
            if (!onConnectedSent || hasPendingRequests()) {
                proxyCheckDiagnostic = startupDecision.diagnostic != nullptr ? startupDecision.diagnostic : "connection_not_started";
                if (LOGS_ENABLED) {
                    if (strcmp(proxyCheckDiagnostic.c_str(), MtProxyPhase::TcpConnectTimeout) == 0) {
                        DEBUG_D("connection(%p) mtproxy_startup tcp_connect_timeout elapsed_ms=%lld deadline_ms=%lld start_ms=%lld", this, (long long) startupDecision.elapsedMs, (long long) startupDecision.deadlineMs, (long long) startupDecision.startMs);
                    } else {
                        DEBUG_D("connection(%p) mtproxy_startup pre_tcp_timeout diagnostic=%s event=%s phase=%s elapsed_ms=%lld deadline_ms=%lld start_ms=%lld", this, proxyCheckDiagnostic.c_str(), startupDecision.event != nullptr ? startupDecision.event : "unknown", MtProxyStartupTimeline::phaseName(startupDecision.phase), (long long) startupDecision.elapsedMs, (long long) startupDecision.deadlineMs, (long long) startupDecision.startMs);
                    }
                }
                closeSocket(2, 0);
                return true;
            }
            lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
            if (LOGS_ENABLED) DEBUG_D("connection(%p) reset last event time, no requests", this);
            return false;
        }
    }
    if (timeout != 0 && (now - lastEventTime) > (int64_t) timeout * 1000) {
        if (!onConnectedSent || hasPendingRequests()) {
            if (isCurrentWebProxyBridge() && deferWebProxyReceiveTimeout(now)) {
                return false;
            }
            // A tunnel stuck in the middle of an answer larger than it can
            // carry is not a broken tunnel: the file loader switches to small
            // parts, and counting it would send the DC to direct TCP instead.
            if (isCurrentTransportWss() && currentWssTransport != nullptr
                    && !(currentWssRoute.tunnel && hasPartialIncomingPacket())) {
                currentWssTransport->timedOutMidPacket(hasPartialIncomingPacket());
            }
            classifyMtProxyPreTcpTimeoutDiagnostic("checkTimeout");
            closeSocket(2, 0);
            return true;
        } else {
            lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
            if (LOGS_ENABLED) DEBUG_D("connection(%p) reset last event time, no requests", this);
        }
    }
    return false;
}

bool ConnectionSocket::hasTlsHashMismatch() {
    return tlsHashMismatch;
}

void ConnectionSocket::resetLastEventTime() {
    lastEventTime = ConnectionsManager::getInstance(instanceNum).getCurrentTimeMonotonicMillis();
}

bool ConnectionSocket::isDisconnected() {
    return socketFd < 0;
}

void ConnectionSocket::dropConnection() {
    closeSocket(0, 0);
}

void ConnectionSocket::setOverrideProxy(std::string address, uint16_t port, std::string username, std::string password, std::string secret, const MtProxyOptions &options) {
    overrideProxyAddress = address;
    overrideProxyPort = port;
    overrideProxyUser = username;
    overrideProxyPassword = password;
    overrideProxySecret = secret;
    overrideMtProxyOptions = normalizeMtProxyOptions(options);
}

void ConnectionSocket::onHostNameResolved(std::string host, std::string ip, bool ipv6) {
    ConnectionsManager::getInstance(instanceNum).scheduleTask([&, host, ip, ipv6] {
        checkHostResolveCallback(host);
        if (waitingForHostResolve == host) {
            setWaitingForHostResolve("", "host_resolve_callback");
            setMtProxyDnsResolveAttemptStarted(false, "host_resolve_callback");
            setMtProxyPreTcpWaitPhase(MtProxyStartupPhase::None, 0, "host_resolve_callback");
            if (isCurrentTransportWss()) {
                bool resolvedIpv6 = false;
                if (ip.empty() || ip == "dns_negative_cache_hit" || ip == "dns_blocked_zero_address") {
                    proxyCheckDiagnostic = "host_resolve_failed";
                    currentWssTransport->timedOut();
                    closeSocket(1, -1);
                    return;
                }
                if (inet_pton(AF_INET, ip.c_str(), &socketAddress.sin_addr.s_addr) == 1) {
                    socketAddress.sin_family = AF_INET;
                    socketAddress.sin_port = htons(currentWssRoute.relayPort);
                } else if (inet_pton(AF_INET6, ip.c_str(), &socketAddress6.sin6_addr.s6_addr) == 1) {
                    socketAddress6.sin6_family = AF_INET6;
                    socketAddress6.sin6_port = htons(currentWssRoute.relayPort);
                    resolvedIpv6 = true;
                } else {
                    proxyCheckDiagnostic = "host_resolve_failed";
                    if (LOGS_ENABLED) DEBUG_E("connection(%p) can't resolve WSS host %s address via delegate", this, host.c_str());
                    currentWssTransport->timedOut();
                    closeSocket(1, -1);
                    return;
                }
                if (LOGS_ENABLED) DEBUG_D("connection(%p) resolved WSS host %s address %s via delegate", this, host.c_str(), ip.c_str());
                openConnectionInternal(resolvedIpv6);
                return;
            }
            if (ip == "dns_negative_cache_hit") {
                proxyCheckDiagnostic = "dns_negative_cache_hit";
                publishProxyConnectionStage(proxyCheckDiagnostic.c_str());
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup dns_negative_cache_hit host=%s callback=1", this, host.c_str());
                closeSocket(1, -1);
                return;
            }
            if (ip == "dns_blocked_zero_address" || mtProxyIsBlockedZeroAddress(ip)) {
                closeMtProxyDnsBlockedZeroAddress(host, ip, "host_resolve_callback");
                return;
            }
            if (ip.empty() || inet_pton(AF_INET, ip.c_str(), &socketAddress.sin_addr.s_addr) != 1) {
                bool cachedIpv6 = ipv6;
                bool blockedZeroAddress = false;
                if (mtProxyEndpointUseCachedHostAddress(host, &cachedIpv6, &blockedZeroAddress)) {
                    openConnectionInternal(cachedIpv6);
                    return;
                }
                if (blockedZeroAddress) {
                    return;
                }
                proxyCheckDiagnostic = "host_resolve_failed";
                publishProxyConnectionStage(proxyCheckDiagnostic.c_str());
                if (LOGS_ENABLED) DEBUG_D("connection(%p) mtproxy_startup host_resolve_failed host=%s ip=%s", this, host.c_str(), ip.c_str());
                if (LOGS_ENABLED) DEBUG_E("connection(%p) can't resolve host %s address via delegate", this, host.c_str());
                closeSocket(1, -1);
                return;
            }
            mtProxyEndpointStoreResolvedAddress(host, ip);
            if (LOGS_ENABLED) DEBUG_D("connection(%p) resolved host %s address %s via delegate", this, host.c_str(), ip.c_str());
            openConnectionInternal(ipv6);
        }
    });
}
