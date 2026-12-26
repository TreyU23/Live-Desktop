# Live Desktop for macOS (work in progress)

> **Status: only the backend is complete.** This branch ports the Java/Spring Boot backend and its native layer to macOS
> (Swift bridge, Keychain credential helper, macOS settings/media/system integrations). **The macOS app is not finished:**
> there is no macOS launcher, window host, supervisor or packaging, and the React frontend has not been adapted or tested
> for macOS. Lifecycle actions (`/api/runtime`) are refused. Windows files are kept unchanged beside the port.
> See [docs/MACOS_PORT.md](docs/MACOS_PORT.md) for what is done, the Windows-to-macOS mapping, build steps and known gaps.
>
> Quick start (backend only): `scripts/build-macos.sh`, then `scripts/run-backend-macos.sh`.

---

# Live Desktop

Current release: **3.5.0** — see the [release notes](docs/RELEASE_3.5.0.md). Version 3.2.0 was withheld before publication after a high-severity assistant workspace security issue was found; 3.2.1 included the fix. There is no public 2.x: version 2 was the Apple-style glass design, which was never released.

A local Windows dashboard for PC telemetry, approved controls, conversations, memories, iCloud Calendar, Phone Link and Apple Music/Spotify. React renders the UI, Java owns state/integrations/approval policy, and C++ provides the runtime and Windows APIs. Profiles stay on this PC; the assistant model provider (OpenAI or Anthropic), iCloud and music use external services.

## Install and run

Download the Windows x64 ZIP and checksum from [GitHub Releases](https://github.com/TreyU23/Live-Desktop/releases/latest). Extract the entire `Live-Desktop` folder into a writable directory private to your Windows account and run `start.cmd` to open the dedicated dashboard window. The 3.1.3 package remains browser-based.

Current source builds require Windows 10/11 x64, Microsoft Edge WebView2 Runtime and Java 21. Java-inclusive packages contain `.tools/jdk-21`; otherwise install Java 21 with `JAVA_HOME`, or run `scripts/bootstrap-java.ps1`. Packages need no Node, Maven, Visual Studio, CMake or separate Visual C++ runtime. [Package publishing/registry downloads](docs/PACKAGES.md).

The dedicated WebView2 window uses a private browser profile under `%LOCALAPPDATA%/Live Desktop/WebView2`. Browser-only preferences and the list of nondefault profiles from an earlier browser installation stay in that browser. Saved backend data remains on disk. The frontend host (4173) requires the per-launch window proof for dashboard assets and API requests. The backend (4317) requires a valid bridge proof to issue its API token. Windows scripts running as the dashboard owner can load `scripts/local-session.ps1` and supply `Get-LiveDesktopProof` in the `X-Live-Desktop-Window` header to the native host. Keep proof and token values out of logs. Use the top-bar restart/shutdown controls or, from the installation directory:

```powershell
.\native\build\Release\live-desktop-launcher.exe status
.\native\build\Release\live-desktop-launcher.exe restart
.\native\build\Release\live-desktop-launcher.exe shutdown
```

Stop before replacing runtime files. Back up `data/` before upgrades; DPAPI credentials are tied to their Windows user. Run `start.cmd` to recover after shutdown.

## Build and develop

Source builds require Java 21, Node.js **22.13+**, pnpm **11.25.0**, Visual Studio 2022 Build Tools with Desktop development with C++, CMake and a Windows SDK containing C++/WinRT. The Maven wrapper is included. In PowerShell at the repository root:

```powershell
.\build.cmd
.\start.cmd
```

`build.cmd` installs project-local Java and frontend dependencies if missing, then runs `scripts\build-production.ps1` (native bridge, backend, CDS, frontend tests and bundle). `.\build.cmd run` stops a running instance, rebuilds, and starts. The individual steps (`scripts\bootstrap-java.ps1`, `pnpm --dir frontend install --frozen-lockfile`) still work on their own.

Bootstrap downloads the pinned Temurin release (version and SHA-256 are fixed in `scripts/bootstrap-java.ps1`, not read from a server), verifies it and installs it into `.tools/jdk-21`. If scripts are blocked, `Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass` affects only that terminal. The production build runs native protocol, Java and frontend tests, extracts Java with libraries, trains CDS using isolated data and builds frontend/Sites assets. [Additional validation](docs/VALIDATION.md).

For development, run these in separate terminals:

```powershell
.\scripts\run-backend.ps1
.\scripts\run-frontend.ps1
```

The backend needs the built bridge/DLL. Start the backend first. The frontend script builds the client and starts the same dedicated window used by production. Stop development terminals before production; the supervisor manages only its own children. Rebuild production artifacts after source changes.

## Accounts, profiles and controls

| Feature | Setup and behavior |
| --- | --- |
| Profiles | Header picker creates, renames, switches and deletes local profiles. Open tabs on the same origin refresh their profile lists when another tab saves, without switching their current profiles unless that profile was removed. Browser preferences are profile scoped; if the browser refuses to store one (storage full or disabled), the setting still applies for the session and an error says it wasn't saved; backend records use `data/profiles/<id>/`, with the original default profile directly in `data/`. A profile photo is cropped to a 256 px square and stored as a small WebP (or JPEG) in browser storage; images over 20 MB or that can't be decoded are refused with a message, and a profile change that can't be saved (browser storage full) shows an error instead of appearing to work. Deleting a profile removes its backend data first; if the browser then cannot save the shorter profile list, the app stays where it is, says the data was deleted but the list was not updated, and deleting the profile again is safe. Deleting the profile a tab is showing switches that tab to the original profile. If a profile's saved data could not be read, Live Desktop keeps the unreadable file next to it (`assistant-state.json.corrupt-<time>`), starts the profile empty and shows a dismissible notice naming the file. The notice and Settings let you explicitly delete a named kept file after confirmation. Profiles organize data; they are not an authentication boundary. |
| Assistant model | Settings → Assistant → **Model** picks the provider per profile: OpenAI (GPT-6.2 Sol, the default) or Anthropic (Claude Sonnet 5.5). Each provider needs its own API key, saved in Settings: an OpenAI project key (`sk-…`) or an Anthropic Console key (`sk-ant-…`). Current-user DPAPI protects stored keys; endpoints return status, not plaintext. Only the default profile uses environment fallbacks. API billing is separate from ChatGPT and Claude subscriptions. Switching providers keeps conversation history; the next message goes to the newly chosen model. |
| iCloud Calendar | Enter your Apple email and an **app-specific password** generated at [Apple Account](https://account.apple.com/) with two-factor authentication. Credentials stay DPAPI protected. The read-only agenda supports date selection/refresh and expands in Overview. Timed events appear on the selected day in the PC’s time zone. |
| Music | Choose Apple Music/Spotify and a supported content link in Settings. Visit Music to mount its player; it persists across navigation. Switching preserves separate links. Windows sessions supply metadata/controls. Accounts, subscriptions and browser restrictions apply; no developer credentials are required. |
| Phone Link | Install/pair Microsoft Phone Link. Available local metadata drives details/platform artwork; messages, notification contents and battery availability are not promised. Opening Phone Link is explicitly external. |
| Controls | Wi-Fi/Bluetooth support direct changes where Windows permits. Focus, Night light, Mic privacy and Battery saver open approved Settings pages; opening one confirms no toggle state. [Capabilities](docs/WINDOWS_CONTROL_CAPABILITIES.md). |

Assistant reads run immediately; file writes, durable memories, browser launches and device controls require first-use approval in the matching profile. Inspect the target/scope: matching approved capabilities may run immediately afterward. A durable memory is matched on its category and exact text. A file write is matched on its workspace, relative path and exact content. An existing write without a workspace identity requires a fresh proposal. Failed actions never count as approvals. Assistant writes cannot touch Live Desktop's own folders (`data`, `native`, `backend`, `frontend`, `scripts`, `.tools`, `.git`, `.github`, `.mvn`), any file at the workspace root, any dot-file or dot-folder (`.vscode`, `.idea`, `.env`, `.env.*`, ...), build, editor and coding-agent files by name anywhere (`pom.xml`, `mvnw`, `package.json`, Gradle files, `Makefile`, `AGENTS.md`, `CLAUDE.md`, ...), and only plain-text types are writable (`.txt`, `.md`, `.markdown`, `.json`, `.csv`, `.tsv`, `.yaml`, `.yml`, `.toml`, `.ics`, `.log`); everything else, including extensionless files and types Windows runs or acts on such as `.js`, `.url`, `.scf` and `.cmd`, is refused. Workspace reads cap at 100 KB, listings at 500 entries. Canonical checks reject symlink/junction escapes; read/list tools exclude profile data, dot-prefixed path components at every depth, known credential files and key/certificate extensions; the root `.env.example` template remains readable. Keep the installation private: checks do not lock the filesystem against concurrent replacement.

New approval requests from chat appear after the reply is saved. The review shows what the user asked, separately from the assistant’s explanation. If that conversation is later deleted, its message preview is no longer available.

## Configuration

Settings is the normal credential entry point. Optionally copy `.env.example` to root `.env`; keep it private and outside Git. Environment values take precedence.

| Variable | Default | Purpose |
| --- | --- | --- |
| `HOST`, `PORT` | `127.0.0.1`, `4317` | Backend bind; production fixes both on the backend command line, so `.env` cannot change them |
| `ASSISTANT_PROVIDER` | `openai` | Provider for profiles that haven't picked one in Settings: `openai` or `anthropic` (anything else means `openai`) |
| `OPENAI_API_KEY` | empty | Default-profile fallback for the OpenAI key |
| `OPENAI_MODEL` | `gpt-6.2-sol` | OpenAI model identifier |
| `OPENAI_REASONING_EFFORT` | `medium` | OpenAI reasoning effort |
| `ANTHROPIC_API_KEY` | empty | Default-profile fallback for the Anthropic key |
| `ANTHROPIC_MODEL` | `claude-sonnet-5-5` | Anthropic model identifier |
| `ANTHROPIC_EFFORT` | `medium` | Claude effort (`low`, `medium`, `high`, `xhigh`, `max`); Claude Sonnet 5.5 always uses adaptive thinking |
| `DATA_DIR` | `../data` | Production resolves relative paths against `backend/` |
| `WORKSPACE_ROOT` | `%LOCALAPPDATA%\Live Desktop\Workspace-Dev` in development | Assistant workspace; production uses `%LOCALAPPDATA%\Live Desktop\Workspace`. The workspace must be an existing absolute directory separate from the installation or checkout and profile data. Production fixes the path on the command line. A direct backend launch needs an explicit workspace to enable file tools. Native binaries (credential DLL, Windows bridge, launcher) always load from the Live Desktop folder (`LIVE_DESKTOP_ROOT`), never from this workspace |
| `LIVE_DESKTOP_DIAGNOSTICS` | unset | Launch with `1` for bounded backend timing logs |
| `VITE_API_BASE` | same origin | Frontend build/development API override |

The backend imports only the install-root `.env` (`${LIVE_DESKTOP_ROOT}/.env`); a `.env` anywhere else, such as `backend/target/.env`, is never loaded. The supervisor (and `scripts/run-backend.ps1` in development) sets internal `LIVE_DESKTOP_ROOT` for data resolution and for locating Live Desktop's own native binaries. Java selection: `.tools/jdk-21`, `JAVA_HOME`, PATH. Production runs `backend/target/runtime/live-desktop-backend.jar` with `lib/` and compatible build-time CDS; launch never builds, extracts, trains or downloads.

Existing workspace files stay where they are. Copy files you want the assistant to use into the new workspace. An unavailable or overlapping workspace blocks file tools while the dashboard remains available.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Occupied port | Stop the known development/other listener. Production leaves unrelated processes alive. |
| Missing/locked artifact | Stop owned services, then rebuild or re-extract the complete package. |
| CDS/JDK mismatch | Extracted Java remains usable; rebuild to train a matching archive. |
| Unknown mutation outcome | Refresh state before retrying. Bridge mutations never automatically replay. |
| Unavailable integration | Check account/device setup. Corrupt keys report unavailable; reconnect iCloud if its password was revoked. |
| Startup failure | Root `.launcher.log`, `.backend-preview.{out,err}.log`, `.frontend-preview.{out,err}.log`; lifecycle requests: `data/runtime-control.log`. |
| `403` Local access only | Open the dedicated window with `start.cmd`. For owner automation, send the window proof described above to port 4173, read the API token from the authenticated health response, and include both on API requests. |

Readiness checks native `/_live/ready`, direct/proxied `/health` and dashboard `/` for up to 60 seconds; integrations may finish later. `.startup-metrics.jsonl` records cumulative stages/reuse: do not add stages or compare reused starts with fresh launches. A current-user mutex deduplicates starts; Job Object cleanup handles owned descendants on shutdown, supervisor exit or service failure.

## Documentation

- [Project working guide](docs/PROJECT-WORKING-GUIDE.md): development, design, security, validation, and release procedures for contributors and agents.
- [Backend](backend/README.md), [frontend](frontend/README.md), [native runtime](native/README.md): implementation contracts.
- [Validation/performance](docs/VALIDATION.md): checks, diagnostics and evidence limits.
- [System information](docs/SYSTEM_INFORMATION.md), [Windows controls](docs/WINDOWS_CONTROL_CAPABILITIES.md): sources and capability boundaries.
- [Release notes 3.5.0](docs/RELEASE_3.5.0.md). Earlier release notes remain in their corresponding Git tags.
- [Product](PRODUCT.md), [design system](DESIGN.md), [selected reference](docs/redesign/README.md).

Update affected READMEs whenever setup/behavior changes. Synthetic tests do not establish authenticated accounts, hardware changes, real audio, sleep/resume or independent-user isolation. Shipping to `main` requires project security review and a separate release decision.
