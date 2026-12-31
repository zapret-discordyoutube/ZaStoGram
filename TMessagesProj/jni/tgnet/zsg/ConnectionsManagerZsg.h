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
// The network kept awake in the background: one ping in this time instead of 19 s, still under the 60 s after which
// proxies close a silent connection; the server is told to wait for the next one longer (seconds).
static constexpr int32_t AWAKE_PING_MS = 55 * 1000;
static constexpr int32_t AWAKE_DISCONNECT_DELAY = 90;
// A request without an answer keeps the network of a hidden app awake for this long after the last byte of any server;
// then it is tried again now and then, less and less often.
static constexpr int64_t UNHEARD_HOLD_MS = 60 * 1000;
static constexpr int64_t UNHEARD_TRY_MIN_MS = 60 * 1000;
static constexpr int64_t UNHEARD_TRY_MAX_MS = 15 * 60 * 1000;

// A constructor of the server that this version does not know: into the log, not more often than twice a minute.
void logTlDebugUnmappedConstructor(uint32_t constructor, const char *context);
const char *proxyCheckStateName(ProxyCheckState state);
const char *proxyCheckDiagnosticForClose(ProxyCheckInfo *proxyCheckInfo, Connection *connection);
