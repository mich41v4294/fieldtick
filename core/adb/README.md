# core/adb

Pure-JVM ADB client used for wireless-debugging pairing and sideload to the watch: protocol,
TLS, key ring, our own BoringSSL-compatible SPAKE2 (`Spake2.kt`, now in `:core:spake2`, shared with group mode) and the pairing handshake
(`AdbPairing.kt`).

## SPAKE2 interop check (opt-in)

Unit tests only prove our client and our own server re-implementation agree. To prove the
SPAKE2 / pairing code interoperates with the real adb (BoringSSL), a test-only harness
(`src/test/.../InteropPairingServer.kt`) plays adbd's pairing server on 127.0.0.1 and the real
`adb pair` client connects to it. Nothing touches a device or the network.

```
./gradlew :core:adb:testClasses
core/adb/interop/run-interop.sh            # right code: expect "Successfully paired to 127.0.0.1:<port> [guid=InteropServer]"
core/adb/interop/run-interop.sh 123456 654321   # wrong code typed: expect an adb error and "REJECTED" in the server log
```

Needs JDK 25+ (set `JAVA25_HOME` if it is not found; JDK 25 added the TLS keying-material
exporter the pairing password needs) and `adb` on the PATH. `adb pair` goes through the local
adb server, so a running server is used as is; its private key is read from `~/.android` as usual.
