#ifndef TGNET_FAKE_TLS_CLIENT_HELLO_H
#define TGNET_FAKE_TLS_CLIENT_HELLO_H

#include <stdint.h>
#include <string>

// The single place where the FakeTLS ClientHello of an MTProxy connection is composed (defined in
// ConnectionSocket.cpp next to the profile templates). ConnectionSocket calls it for every real connection and the
// "Check connection" probe (tgnet/pathtest) calls it for every profile, so the diagnostic cannot send anything the
// client would not.
//
// Fills |buffer| with the hello of |profile| for |sni|, checks it against the relay contract (|secretDomain|), and
// mixes the 16-byte |secret| and |currentTime| into the random field (HMAC-SHA256, timestamp XOR). |buffer| must
// hold MT_PROXY_SERVER_FLIGHT_MAX_BYTES + 32 bytes (the digest is staged after the hello). The probe passes a
// random 16-byte key: it never reads the user's secret.
bool composeFakeTlsClientHello(int32_t profile, const std::string &sni, const std::string &secretDomain,
                               const std::string &secret, int32_t currentTime, uint8_t *buffer, uint32_t *size);

// Name of the profile the way the client logs it ("yandex", "chrome_modern", ...).
const char *fakeTlsProfileName(int32_t profile);

#endif
