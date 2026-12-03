# Windows runtime distribution

Download the ZIP/checksum from [GitHub Releases](https://github.com/TreyU23/Live-Desktop/releases/latest), extract the whole folder and follow its `INSTALL.md` or the [root README](../README.md). Packages built from the dedicated-window source require Windows 10/11 x64 and the installed Microsoft Edge WebView2 Runtime. CMake verifies the pinned Microsoft WebView2 SDK archive during the native build. The loader is linked into the host.

## Build and verify

```powershell
.\scripts\build-production.ps1
.\scripts\package-production.ps1 -SkipBuild -IncludeJavaRuntime
.\scripts\test-production-startup.ps1 -PackagePath .\dist\Live-Desktop-windows-x64.zip
$releaseHash = (Get-FileHash .\dist\Live-Desktop-windows-x64.zip -Algorithm SHA256).Hash.ToLowerInvariant()
"$releaseHash  Live-Desktop-windows-x64.zip" | Set-Content .\dist\Live-Desktop-windows-x64.zip.sha256 -Encoding ascii
```

Omit `-IncludeJavaRuntime` only when recipients already have Java 21. The ZIP contains four native binaries, extracted backend JAR/libraries/CDS, client assets, documentation, bootstrap script, `.env.example` and a SHA-256 manifest. It excludes saved data, credentials, `.env`, logs and dependency caches. Packaging writes a temporary ZIP, verifies its entries, and calculates its checksum before replacing an existing runtime ZIP. A failed write or verification leaves the previous package in place. Source rebuild commands require a full checkout. `-SkipBuild` reuses artifacts and runs no tests.

Run `.\scripts	est-package-preservation.ps1` to verify that a packaging failure preserves the prior ZIP. It uses synthetic files and does not touch the working distribution.

## Publish and download through Maven

`.github/workflows/publish-runtime-package.yml` runs on release publication or manual dispatch with an existing stable `vMAJOR.MINOR.PATCH` tag. Attach the ZIP and `.sha256` first. The job checks the downloaded release checksum and publishes the same bytes using repository `GITHUB_TOKEN` (`contents: read`, `packages: write`). It performs no build/tests. Treat package versions as immutable.

Coordinates: `com.localassistant:live-desktop-windows-x64:<version>:zip`, registry `https://maven.pkg.github.com/treyu23/live-desktop`. This is an application distribution, not a Java library. Registry downloads require authentication; ordinary release downloads need no Maven credentials.

Configure private Maven `settings.xml` with server ID `github` and a classic GitHub token with `read:packages`, following [GitHub's registry instructions](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry). Never commit credentials. For example, with a published version:

```powershell
mvn dependency:copy "-Dartifact=com.localassistant:live-desktop-windows-x64:3.5.0:zip" "-DremoteRepositories=github::default::https://maven.pkg.github.com/treyu23/live-desktop" "-DoutputDirectory=downloads"
```

Replace the example version with the intended release. Check Actions for checksum, authentication or duplicate-version failures. [Validation scope](VALIDATION.md).

## Verify a download

The `.sha256` asset only detects a damaged download: anyone who can change the release can change both files. From 3.0.3 the ZIP's SHA-256 is also written into the annotated release tag (`Live-Desktop-windows-x64.zip SHA-256: <hash>`), and the tag is SSH-signed on the release PC with the maintainer's registered signing key. To check a download against it:

```powershell
.\scripts\verify-release.ps1 -Zip .\Live-Desktop-windows-x64.zip -Tag v3.5.0
```

The script requires GitHub to report the tag signature as verified and the hash in the tag to match the file. With a clone and the maintainer's public key in an allowed-signers file, `git tag -v v3.0.3` checks the same signature without trusting GitHub's verification. Before it publishes the Maven package, the publish workflow requires a verified annotated tag for every version (no version is exempt), checks the tag's SSH signature against the pinned release key in `.github/release-signers` (read from the default branch) instead of accepting any key registered to the tagger's account, and requires the hash in the tag to match the ZIP. Replacing the release key means committing a new `.github/release-signers` before tagging. Its `actions/setup-java` step is pinned to a commit SHA.

The native binaries (launcher, page host, bridge, credentials DLL) are not Authenticode-signed, so Windows SmartScreen may warn on first run. Signing them needs a code-signing certificate, which the project does not have yet.
