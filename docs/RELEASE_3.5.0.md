# Live Desktop 3.5.0

Live Desktop 3.5.0 improves assistant approvals, damaged-state recovery, and dashboard refreshes. It includes all changes since 3.2.1.

## Assistant and profiles

- New first-use assistant approvals are saved with the chat turn that proposed them. The review dialog and Approvals view show the original request when it is available. Reusable approval scopes are unchanged. [#53](https://github.com/TreyU23/Live-Desktop/issues/53)
- Sending a message waits for conversation history to load. Profile changes sync across open tabs without switching the active profile in another tab unless that profile was removed. [#58](https://github.com/TreyU23/Live-Desktop/issues/58), [#59](https://github.com/TreyU23/Live-Desktop/issues/59)
- The assistant preserves OpenAI response item order, handles profile deletion consistently at the request deadline, and retries once after a confirmed connection timeout within the existing budget. It also recognizes more natural music and battery requests. [#54](https://github.com/TreyU23/Live-Desktop/issues/54), [#57](https://github.com/TreyU23/Live-Desktop/issues/57), [#65](https://github.com/TreyU23/Live-Desktop/issues/65), [#67](https://github.com/TreyU23/Live-Desktop/issues/67)

## Recovery and dashboard

- Settings checks for damaged state on its first load and reports the files Live Desktop kept. A named recovery file can be deleted after confirmation from the notice or Settings. Deleting a conversation affects live history. Older recovery copies can still contain it until those files are deleted. Deleting a non-default profile removes its kept files with the rest of its data. [#55](https://github.com/TreyU23/Live-Desktop/issues/55), [#56](https://github.com/TreyU23/Live-Desktop/issues/56), [#66](https://github.com/TreyU23/Live-Desktop/issues/66), [#68](https://github.com/TreyU23/Live-Desktop/issues/68)
- Timed calendar events use the selected day in the PC’s time zone. Manual Phone Link and iCloud refreshes wait for an active poll, then request fresh data. [#61](https://github.com/TreyU23/Live-Desktop/issues/61), [#63](https://github.com/TreyU23/Live-Desktop/issues/63)
- The mute control follows Windows’ default audio output and can work when no music session matches. [#62](https://github.com/TreyU23/Live-Desktop/issues/62)
- Source builds pin pnpm 11.25.0, requiring Node.js 22.13 or newer. A packaging failure preserves the last verified ZIP. Browser layout checks wait for the navigation expected at each viewport. [#60](https://github.com/TreyU23/Live-Desktop/issues/60), [#64](https://github.com/TreyU23/Live-Desktop/issues/64), [#69](https://github.com/TreyU23/Live-Desktop/issues/69)

## Install or upgrade

Download the Windows x64 ZIP and its checksum from the [3.5.0 release](https://github.com/TreyU23/Live-Desktop/releases/tag/v3.5.0). Verify the ZIP against the signed release tag with the verifier from the source checkout.

```powershell
.\scripts\verify-release.ps1 -Zip .\Live-Desktop-windows-x64.zip -Tag v3.5.0
```

Stop Live Desktop and back up `data/` and any private `.env`. Extract the complete `Live-Desktop` folder to a writable directory private to your Windows account, restore your data, and run `start.cmd`. Existing profiles require no migration. Windows 10/11 x64 and Microsoft Edge WebView2 Runtime are required. The ZIP includes Java 21.

## Evidence limits

The underlying changes passed 180 backend tests with one skipped, 38 frontend tests, eight mocked browser suites, the native Windows build and bridge protocol test, and the package-preservation regression. The test suites were not rerun for this release. The security review was targeted and static. Live provider accounts, Phone Link hardware, and physical audio endpoints remain unverified.

[Compare 3.2.1 and 3.5.0](https://github.com/TreyU23/Live-Desktop/compare/v3.2.1...v3.5.0)
