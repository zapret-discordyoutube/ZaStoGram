/*
 * "Check connection" probe: measures what a network does to the REAL client.
 *
 * Nothing here builds a hello of its own. A WSS or Naive attempt drives the real transport::Socket (wss::Socket,
 * naive::Socket: the libzsgnaive Chrome handshake the app really uses) from a private poll loop; a FakeTLS attempt
 * sends the bytes of composeFakeTlsClientHello (the composer ConnectionSocket uses). The probe only watches: before
 * the real socket consumes its input it peeks the first bytes to classify the answer, and it times the steps.
 */
#ifndef TGNET_PATHTEST_PROBE_H
#define TGNET_PATHTEST_PROBE_H

#include <stdint.h>
#include <sys/socket.h>
#include <string>

#include "../transport/TransportSocket.h"

namespace tgnet {
namespace pathtest {

struct Result {
    // server_hello | alert | rst | fin | silent | connect_failed | other
    std::string cls = "silent";
    int64_t tcpMs = -1;    // TCP connect time, -1 if it never connected
    int64_t ttfbMs = -1;   // time from TCP connected to the first byte of the server's answer, -1 if none
    int64_t totalMs = 0;
    // What happened after TLS: tunnel_open | tunnel_refused | upgrade_ok | upgrade_refused | timeout, or empty.
    std::string app;
    // Closed vocabulary (lower case, [a-z0-9_.:=-]): the real socket's own diagnostic, normalised.
    std::string detail;
};

// Drives |socket| (already configured; for a wss::Socket setDiagnosticProbe(true) must have been called) from open()
// to the end of the handshake. After TLS is ready it waits up to |afterTlsMs| for the application-level outcome.
Result ProbeTransport(transport::Socket &socket, const sockaddr *address, socklen_t length, int timeoutMs, int afterTlsMs);

// Plain TCP connect, send |hello| (a complete TLS record, e.g. from composeFakeTlsClientHello), wait for the
// server's first bytes and classify them.
Result ProbeRawHello(const sockaddr *address, socklen_t length, const uint8_t *hello, uint32_t helloSize, int timeoutMs);

// Classification of the first bytes of a server answer (at least 1 byte): "server_hello", "alert" or "other".
const char *ClassifyFirstBytes(const uint8_t *data, size_t size);

// Lower-cases and reduces free text to the closed vocabulary, at most 48 characters.
std::string Token(const std::string &text);

// "class=...;tcp_ms=...;ttfb_ms=...;total_ms=...;app=...;detail=..." (what the Java runner parses).
std::string Encode(const Result &result);

} // namespace pathtest
} // namespace tgnet

#endif
