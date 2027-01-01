/*
 * ZaStoGram: what Connection.cpp takes from ConnectionZsg.cpp.
 */

#pragma once

#include "Connection.h"
#include "ConnectionsManager.h"
#include "ConnectionSocket.h"

namespace NetworkDebugCounters {
void recordPartialPacket(uint32_t readBytes);
bool verboseNetworkDebugEnabled();
}

MtProxyRequestClass mtProxyRequestClassForConnectionType(ConnectionType type);
bool mtProxyDiagnosticNeedsReconnectBackoff(const char *diagnostic);
MtProxyRetry::TrafficClass mtProxyTrafficClassFor(ConnectionType type);
