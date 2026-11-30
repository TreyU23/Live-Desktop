# Live Desktop 3.2.1

This release contains all changes since 3.1.3. Version 3.2.0 was not published: a high-severity security issue in the assistant's file workspace was found before release, and 3.2.1 includes the completed fix.

## Security

- **Assistant file writes are isolated from the installation and profile data** ([#2](https://github.com/TreyU23/Live-Desktop/issues/2)). The production launcher now places the assistant workspace under `%LOCALAPPDATA%\Live Desktop\Workspace`. The backend rejects a workspace that is missing, not absolute, or overlaps the installation or profile data directories. File-write approvals are bound to the canonical workspace identity, relative path and exact content hash, and a changed workspace requires a new proposal. This closes the prior path where an assistant write could modify files used to run Live Desktop and a previous approval could authorize different content at that path.
- **Known workspace configuration files are blocked.** The write policy excludes named agent, build and application configuration files alongside the existing installation, credential and executable-file restrictions. This is a denylist, so it does not identify every configuration file from every tool.

## Fixes and reliability

- **More accurate dashboard context matching.** Topic matching uses whole words or phrases, with optional plurals, and locale-independent case conversion. Blank and one-character memory-search terms are discarded.
- **More reliable system and Phone Link readings.** Battery data is cached with a shorter retry window after failed reads; Phone Link battery parsing reads its battery container rather than an unrelated percentage in the metadata.
- **Conversation and profile state stays current.** Refresh reloads the open conversation. Profile deletion handles browser-storage failures without losing the active profile. Damaged assistant state is set aside for recovery and the user is notified. An approval interrupted by a process exit is returned as failed so the action must be proposed again.
- **Assistant requests respect their remaining time budget.** OpenAI and Anthropic calls use the remaining request budget; automatic retries are limited to quick failures, and calls with an unknown outcome are not sent again. OpenAI reasoning is preserved between tool rounds, and incomplete output is reported instead of being presented as a complete answer.
- **The dedicated dashboard window displays after startup.** The WebView controller is marked visible after its parent window opens, so it paints following asynchronous initialization.
- **Local Host opens the desktop app through the supported launcher flow.** It no longer directly launches the dashboard process.

## Compatibility

No profile-data migration is required. The production assistant workspace now lives at `%LOCALAPPDATA%\Live Desktop\Workspace`, separate from the installation and profile data. In development, set `WORKSPACE_ROOT` to an existing absolute directory separate from the checkout and profile data. Files left in the old installation-root workspace are not moved or deleted. Ports, the local API, and saved profile data format are unchanged.

## Install or upgrade

Download `Live-Desktop-windows-x64.zip` and its `.sha256` from the [3.2.1 release](https://github.com/TreyU23/Live-Desktop/releases/tag/v3.2.1), then verify the ZIP against its signed tag:

```powershell
.\scripts\verify-release.ps1 -Zip .\Live-Desktop-windows-x64.zip -Tag v3.2.1
```

Shut down the running instance, back up `data/` and any private `.env`, extract the complete `Live-Desktop` folder to a writable directory private to your Windows account, restore your data, and run `start.cmd`. Windows 10/11 x64 and Microsoft Edge WebView2 Runtime are required; Java 21 is included.

Once published, the same archive is available as `com.localassistant:live-desktop-windows-x64:3.2.1:zip`. See [package documentation](PACKAGES.md).

## Evidence limits

The release was reviewed by targeted static reading of the workspace, approval, local API and native-host changes, not by a formal security scan. That review found no additional release blocker; the workspace configuration denylist remains intentionally incomplete, as described above.

On Windows, the native binaries compiled, the backend 3.2.1 JAR packaged, runtime extraction/CDS preparation completed, and the frontend plus Sites build succeeded. Backend and frontend test suites were not re-run for this release. The native build emitted MSB8028 shared-intermediate-directory warnings; compilation completed. The final ZIP is packaged with the Java 21 runtime and its manifest; its checksum is attached and recorded in the signed release tag.

The packaged dashboard smoke loaded through the native host, reached the local backend/system API, and reported no page errors. The broader `test-production-startup.ps1` run did not finish cleanly: after the runtime and lifecycle checks it reported a missing artifact in its isolated missing-artifact scenario. Trey manually reviewed process behavior for this release. The script result is not reported as a pass. No authenticated assistant, iCloud, or music service, Phone Link device, physical radio change, independent Windows user, screen reader, or actual browser zoom was verified.

Changes since 3.1.3: https://github.com/TreyU23/Live-Desktop/compare/v3.1.3...v3.2.1
