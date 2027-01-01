/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#ifndef CONNECTIONSOCKET_H
#define CONNECTIONSOCKET_H

#include <sys/epoll.h>
#include <netinet/in.h>
#include <memory>
#include <string>
#include "ConnectionSocketStateMachine.h"
#include "mtproxy/MtProxyAdaptivePolicy.h"
#include "mtproxy/MtProxyEndpointRecorder.h"
#include "mtproxy/MtProxyOptions.h"
#include "mtproxy/MtProxyProbeLease.h"

class NativeByteBuffer;
class ConnectionsManager;
class ByteStream;
class EventObject;
class ByteArray;
class Timer;
struct MtProxySocketObservation;
class ConnectionSocket {

public:
    ConnectionSocket(int32_t instance);
    virtual ~ConnectionSocket();

    void writeBuffer(uint8_t *data, uint32_t size);
    void writeBuffer(NativeByteBuffer *buffer);
    void noteWssPacketBoundary(uint32_t size);
    void openConnection(std::string address, uint16_t port, std::string secret, bool ipv6, int32_t networkType, int32_t datacenterId = 0, bool mediaConnection = false);
    void setTimeout(time_t timeout);
    time_t getTimeout();
    int32_t getCurrentNetworkType() const;
    int32_t getDatacenterId() const;
    bool isDisconnected();
    bool isCurrentMtProxyConnection();
    bool isCurrentDirectConnection() const;
    bool checkDirectStepTimeout(int64_t now);
    void noteDirectStepSent(uint32_t bytes);
    void finishDirectStep(int32_t reason);
    bool hasMtProxyOverride() const;
    // True while this socket dials the WEB proxy's loopback bridge
    // (MtProxyOptions::webBridge). MTProxy pacing never applies to it.
    bool isCurrentWebProxyBridge() const;
    // Class of this connection's stream on the WEB carrier, one of
    // WEB_PROXY_STREAM_CLASS_*; set by Connection before every connect.
    void setWebProxyStreamClass(int32_t streamClass);
    void dropConnection();
    void setOverrideProxy(std::string address, uint16_t port, std::string username, std::string password, std::string secret, const MtProxyOptions &options);
    void onHostNameResolved(std::string host, std::string ip, bool ipv6);
    void setMtProxyHandshakePriority(int32_t priority);
    const char *getProxyCheckDiagnostic();
    bool isProxyCloseDiagnosticSuppressed();
    bool isClosingOrClosedForWrites() const;
    std::string getDiagnosticSnapshot();
    // Remaining coordinator terminal hold (budget backoff / profiles exhausted)
    // captured on the pre-TCP close path; consumed once by the Connection layer
    // so the reconnect timer waits out the coordinator's clock instead of a
    // shorter re-derived backoff. Returns 0 when no hold was suggested.
    uint32_t consumeSuggestedReconnectHoldMs();
    // The last socket was a Cloudflare front that failed fast, before it
    // connected: a 503 or a reset, not a slow path worth pacing.
    bool consumeWssFrontFastFailure();

protected:
    int32_t instanceNum;
    void onEvent(uint32_t events);
    bool checkTimeout(int64_t now);
    void resetLastEventTime();
    bool hasTlsHashMismatch();
    void publishProxyConnectionStage(const char *diagnostic);
    virtual std::string proxyConnectionStageOrigin();
    virtual std::string proxyConnectionStageSocketRole();
    void markMtProxyFirstPlainDataSent(uint32_t bytes);
    void markMtProxyFirstPlainDataReceived(uint32_t bytes);
    virtual void onReceivedData(NativeByteBuffer *buffer) = 0;
    virtual void onDisconnected(int32_t reason, int32_t error) = 0;
    virtual void onConnected() = 0;
    virtual bool hasPendingRequests() = 0;
    // An incoming MTProto packet is only partly received.
    virtual bool hasPartialIncomingPacket() { return false; }

    std::string overrideProxyUser = "";
    std::string overrideProxyPassword = "";
    std::string overrideProxyAddress = "";
    std::string overrideProxySecret = "";
    uint16_t overrideProxyPort = 1080;
    MtProxyOptions overrideMtProxyOptions;

private:
    using TransportState = ConnectionSocketStateMachine::LifecycleState;
    using TransportMode = ConnectionSocketStateMachine::TransportMode;
    using TransportSocketPolicy = ConnectionSocketStateMachine::TransportSocketPolicy;
    using TransportActionRule = ConnectionSocketStateMachine::ActionRule;

    ConnectionSocketStateMachine stateMachine;
    bool suppressNextProxyCloseDiagnostic = false;
    uint32_t proxyActivationGeneration = 0;
    uint32_t proxyConfigGeneration = 0;
    uint32_t proxySuggestedReconnectHoldMs = 0;
    bool wssFrontFastFailure = false;
    std::string proxyActivationOrigin = "active_socket";

    int32_t checkSocketError(int32_t *error);
    void closeSocket(int32_t reason, int32_t error);
    // closeSocket is a dispatcher over these pipeline steps, in execution
    // order ([close-step N/8]). Step 3's resolution is the only data that
    // flows between steps; later steps must not re-derive diagnostics.
    struct CloseDiagnosticResolution {
        std::string terminalDiagnostic;
        bool suppress = false;
        bool shadowedSocketFailure = false;
        int64_t shadowedHoldMs = 0;
    };
    bool closeStepReentryGuard(int32_t reason, int32_t error);
    void closeStepTransportGate();
    CloseDiagnosticResolution closeStepResolveDiagnostic(int32_t reason, int32_t error);
    void closeStepLogDisconnect(int32_t reason, int32_t error, const CloseDiagnosticResolution &resolution);
    void closeStepPublishVerdict(int32_t reason, const CloseDiagnosticResolution &resolution);
    void closeStepReleaseResources();
    void closeStepOsTeardown();
    void closeStepResetStateAndNotify(int32_t reason, int32_t error);
    bool matchesMtProxyEndpointKey(const std::string &endpointKey);
    bool matchesMtProxyProbeKey(const std::string &probeKey);
    void cancelMtProxyEndpointAttempt(const char *reason);
    bool resetTransportSocketForOpenConnection();
    void openConnectionInternal(bool ipv6);
    void queueAdjustWriteOpAfterOutboundAppend(const char *reason);
    void adjustWriteOp();
#include "zsg/ConnectionSocketMembers.h" // ZaStoGram: its methods and fields

    friend class EventObject;
    friend class ConnectionsManager;
    friend class Connection;
};

#endif
