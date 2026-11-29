// Host test of the "Check connection" probe against the REAL tgnet/wss/WssSocket.cpp (libzsgnaive handshake) and local
// servers that behave like the cases the module exists to tell apart (pathtest_servers.py).
//
//   pathtest_host_test wss PORT          one attempt of the WSS client (probe mode), prints the encoded result
//   pathtest_host_test raw PORT HELLO    one attempt that sends the bytes in HELLO and classifies the answer
//   pathtest_host_test health PORT       the probe must not teach the client anything (see below)
#include <arpa/inet.h>
#include <netinet/in.h>

#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include "WssSocket.h"
#include "pathtest/PathTestProbe.h"

namespace {

sockaddr_in Local(int port) {
    sockaddr_in a{};
    a.sin_family = AF_INET;
    a.sin_port = htons(static_cast<uint16_t>(port));
    inet_pton(AF_INET, "127.0.0.1", &a.sin_addr);
    return a;
}

tgnet::wss::Route LabRoute(int port) {
    tgnet::wss::Route route;
    route.relayHost = "proxy.test";
    route.connectHost = "127.0.0.1";
    route.relayPort = static_cast<uint16_t>(port);
    route.domain = "proxy.test";
    route.path = "/apiws";
    route.healthDomain = "proxy.test";
    return route;
}

// The probe drives the same socket the client uses; running it must leave route health exactly as it was, while the
// same failures counted by an ordinary socket do suppress the route (otherwise this test proves nothing).
int Health(int closedPort) {
    tgnet::wss::SetNetworkType(1);
    tgnet::wss::Route before;
    if (!tgnet::wss::OfficialRoute(2, false, false, "149.154.167.51", &before)) {
        std::printf("health: no official route\n");
        return 2;
    }
    auto routeOf = [&](tgnet::wss::Route r) {
        r.connectHost = "127.0.0.1";
        r.relayPort = static_cast<uint16_t>(closedPort);
        return r;
    };
    sockaddr_in a = Local(closedPort);
    for (int i = 0; i < 12; i++) {
        tgnet::wss::Socket probe(routeOf(before));
        probe.setDiagnosticProbe(true);
        tgnet::pathtest::ProbeTransport(probe, reinterpret_cast<sockaddr *>(&a), sizeof(a), 2000, 0);
    }
    tgnet::wss::Route afterProbe;
    tgnet::wss::OfficialRoute(2, false, false, "149.154.167.51", &afterProbe);
    const bool unchanged = afterProbe.connectHost == before.connectHost && afterProbe.domain == before.domain
            && afterProbe.cdnSlot == before.cdnSlot && afterProbe.tunnel == before.tunnel
            && tgnet::wss::RouteUsable(before);
    std::printf("health: after 12 probe failures route unchanged=%s usable=%d\n", unchanged ? "YES" : "NO",
                tgnet::wss::RouteUsable(before) ? 1 : 0);
    // The same failures through an ordinary socket must change something.
    for (int i = 0; i < 12; i++) {
        tgnet::wss::Socket ordinary(routeOf(before));
        std::string diagnostic;
        if (ordinary.open(reinterpret_cast<sockaddr *>(&a), sizeof(a), &diagnostic)) {
            std::vector<std::vector<uint8_t>> payloads;
            for (int k = 0; k < 20; k++) {
                if (!ordinary.onEvent(0x1 | 0x4 | 0x8, payloads, &diagnostic)) break;
            }
        }
    }
    tgnet::wss::Route afterOrdinary;
    tgnet::wss::OfficialRoute(2, false, false, "149.154.167.51", &afterOrdinary);
    const bool changed = afterOrdinary.connectHost != before.connectHost || afterOrdinary.domain != before.domain
            || afterOrdinary.viaFallback != before.viaFallback || afterOrdinary.cdnSlot != before.cdnSlot
            || afterOrdinary.tunnel || afterOrdinary.direct || !tgnet::wss::RouteUsable(before);
    std::printf("health: after 12 ordinary failures route changed=%s\n", changed ? "YES" : "NO");
    return unchanged && changed ? 0 : 1;
}

} // namespace

int main(int argc, char **argv) {
    if (argc < 3) {
        return 64;
    }
    const std::string mode = argv[1];
    const int port = std::atoi(argv[2]);
    if (mode == "health") {
        return Health(port);
    }
    sockaddr_in a = Local(port);
    if (mode == "wss") {
        tgnet::wss::Socket socket(LabRoute(port));
        socket.setDiagnosticProbe(true);
        std::printf("%s\n", tgnet::pathtest::Encode(tgnet::pathtest::ProbeTransport(
                socket, reinterpret_cast<sockaddr *>(&a), sizeof(a), 4000, 1500)).c_str());
        return 0;
    }
    if (mode == "raw" && argc >= 4) {
        std::ifstream f(argv[3], std::ios::binary);
        std::vector<uint8_t> hello((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
        std::printf("%s\n", tgnet::pathtest::Encode(tgnet::pathtest::ProbeRawHello(
                reinterpret_cast<sockaddr *>(&a), sizeof(a), hello.data(), static_cast<uint32_t>(hello.size()), 2500)).c_str());
        return 0;
    }
    return 64;
}
