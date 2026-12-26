# macOS port: backend

Branch of the Windows app (`Development`, 3.5.0). Java 21 / Spring Boot still owns profiles, approvals, the assistant and
iCloud Calendar; the native layer is replaced by Swift. Policy stays in Java; the bridge only runs constrained operations.

## Layout
- `native-macos/` Swift package: `live-desktop-macos-bridge` (protocol v1 over a user-private Unix domain socket) and
  `live-desktop-credentials` (AES-GCM sealing, key in the login Keychain; plaintext only on stdin/stdout, never argv).
- `backend/.../platform/HostPlatform.java` OS detection, per-OS settings URIs and allowlist. `WindowsBridgeClient`,
  `WindowsCredentialProtection` keep their names but pick the macOS path on macOS.

## Windows to macOS mapping
| Windows | macOS |
| --- | --- |
| named pipe + C++ bridge | `--socket` Unix socket (dir 0700, socket 0600, peer uid and PID verified) + Swift bridge |
| DPAPI via JNI DLL | Keychain-held AES-GCM key via helper process (stored format: base64 `nonce|ciphertext|tag`) |
| `radio.*` WinRT | Wi-Fi: CoreWLAN. Bluetooth: IOBluetooth in a child process (a missing permission cannot kill the bridge) |
| `power.snapshot`, `system.staticSnapshot` | IOKit power sources, sysctl, Metal, IORegistry (the `windows` JSON key carries macOS info) |
| `system.ioCounters` | `getifaddrs` byte counters (physical interfaces) + IOBlockStorageDriver statistics |
| `process.knownApps` | NSWorkspace running apps mapped to the same keys (plus safari, spotify, xcode) |
| `media.*` (SMTC) | Music and Spotify via AppleScript, system mute via CoreAudio, artwork cache with opaque versions |
| `windows.openUri` | `system.openUri` allowlist: System Settings panes, Calendar (`applecalendar:`), `spotify:` |
| Phone Link | not applicable; reports not installed |

## Build and run
```bash
scripts/build-macos.sh
scripts/run-backend-macos.sh
```
Tests: `./mvnw -f backend/pom.xml test` (Windows-only tests skip; the live bridge and Keychain tests run after `swift build`).

## Known gaps
- No macOS launcher/host/supervisor yet, so `/api/runtime` lifecycle actions are refused. The React UI is not packaged for macOS.
- Memory "used" comes from the JDK and counts file cache as used; a bridge-side `vm_stat` figure would be more accurate.
- Bluetooth and Apple Music/Spotify need macOS privacy approval (Bluetooth, Automation); until granted they read as unavailable.
- Spotify artwork fetched only from `*.scdn.co` over HTTPS. Phone Link, DPAPI-protected files from Windows cannot be read here.
- Windows-only Java tests (SystemService bridge/details, Windows credential store) are not yet ported to macOS equivalents.
