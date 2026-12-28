/*
 * ZaStoGram: what ConnectionsManager.cpp takes from ConnectionsManagerZsg.cpp.
 */

#pragma once

#include <cstdint>

class Connection;
class ProxyCheckInfo;
enum class ProxyCheckState : uint8_t;

static const int64_t TL_UNMAPPED_CONSTRUCTOR_LOG_INTERVAL_MS = 30 * 1000;
static const int64_t TL_UNMAPPED_SUMMARY_INTERVAL_MS = 60 * 1000;
// The longest sleep of the network thread of a paused account with nothing to wait for.
static const int32_t PAUSED_MAX_SLEEP_MS = 60 * 1000;
static constexpr int64_t TRANSPORT_SETTINGS_STARTUP_SETTLE_MS = 800;

// A constructor of the server that this version does not know: into the log, not more often than twice a minute.
void logTlDebugUnmappedConstructor(uint32_t constructor, const char *context);
const char *proxyCheckStateName(ProxyCheckState state);
const char *proxyCheckDiagnosticForClose(ProxyCheckInfo *proxyCheckInfo, Connection *connection);
