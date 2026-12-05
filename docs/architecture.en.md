# Kadrograd architecture

[Русский](architecture.md)

The extension handles catalogs, title details, audio, subtitles, and stream discovery. The Android client provides the CloudStream interface, plays the selected stream, and saves downloads. Each APK release ties together a pinned CloudStream revision, the client modifications, and the extension package.

```mermaid
flowchart LR
    sources["Catalogs and media servers"] --> extension["Kadrograd extension"]
    extension --> cs3["Kadrograd.cs3"]
    cs3 --> repo["Extension repository"]
    repo --> stock["Standard CloudStream"]
    cs3 --> apk["APK with the bundled extension"]
    upstream["CloudStream and client modifications"] --> apk
```

## Repository layout

| Path | Purpose |
| --- | --- |
| [Kadrograd/src/main](../Kadrograd/src/main) | Source registration, catalog requests, title details, and stream discovery |
| [Kadrograd/src/test](../Kadrograd/src/test) | Local extension tests |
| [Kadrograd/src/liveCheck](../Kadrograd/src/liveCheck) | Checks against live catalogs, title pages, and sample streams |
| [client/upstream.json](../client/upstream.json) | Pinned CloudStream revision, APK version, and application ID |
| [client/overlay](../client/overlay) | Client UI and download changes, plus Android tests |
| [client/prepare.py](../client/prepare.py) | Preparation and patching of the pinned CloudStream checkout |
| [scripts](../scripts) | Extension repository packaging and source checks |
| [.github/workflows](../.github/workflows) | Builds, Android checks, and 4K catalog updates |

## Sources and region

Kadrograd ships with Russian-language sources intended for Russia. There are no dedicated US or European profiles in the current release. The app connects directly to the providers. Fallback DNS and mirrors for some sources can help with outages. Availability on a given network depends on the network and the providers.

The unified catalog is optional. It merges verified title matches and collects available streams from multiple providers. A merged title keeps its season and episode numbering. Editions without a verified match continue to open separately. Individual providers remain available from the source selector.

The extension reports available quality, audio, and subtitle choices. For downloads that require additional client support, it checks that the client has the required downloader. The Kadrograd APK passes your selection to the downloader and shows the results in **Downloads**. The embedded extension package is verified by SHA-256.

## Published artifacts

**Extension.** The `main` branch contains [repo.json](../repo.json), the URL you add to CloudStream. The `builds` branch holds the plugin list and the `.cs3` packages. Each list references its package by SHA-256, so a cached list can continue to load its matching version. Standalone extension releases use `vX.Y.Z` tags in GitHub Releases.

**APK.** The application includes the modified client and the extension package. GitHub Releases carries the APK and its SHA-256 file under a `client-vX.Y.Z` or `client-vX.Y.Z-beta.N` tag. The tag points to the source for that release. [Client builds and Android checks](../client/README.en.md).

## Versions and upgrades

The extension and APK have separate versions. Bug fixes increment the patch number, compatible features increment the minor number, and incompatible changes increment the major number. APK prereleases are numbered within their upcoming stable version as `X.Y.Z-beta.N`.

Android uses the increasing `versionCode` in [client/upstream.json](../client/upstream.json) and the signing certificate. CloudStream compares the integer extension version in [Kadrograd/build.gradle.kts](../Kadrograd/build.gradle.kts). The release title and filename show the public version.

## Build the extension

Install JDK 21 and Android SDK Platform 35. On Windows, run from the repository root.

```powershell
.\gradlew.bat :Kadrograd:testDebugUnitTest :Kadrograd:make makePluginsJson
python -m unittest discover -s scripts -p test_package_repo.py
python scripts/package_repo.py
```

On Linux, use `./gradlew`. The built package is at `Kadrograd/build/Kadrograd.cs3`, and the repository files are in `dist/`. Live-source checks run separately with `-PliveSources`.

Local diagnostic reports go to `dist/reports/`. GitHub Actions retains the checks for published builds.

## Before publishing

1. Run `python scripts/check_release_docs.py`. Both build workflows run the same version and link checks for both languages.
2. Verify the source list, regional coverage, and limitations against the current build.
3. Check the signed APK, its bundled extension, upgrades from the previous release, and the changed Android flows. Describe verified features in the release notes.
4. Download the public assets without signing in and compare the SHA-256 digests. For the extension, confirm that the current list from `repo.json` resolves to the correct package.

[Extension build and publication](https://github.com/davdan229/kadrograd/actions/workflows/build.yml) · [Catalog checks](https://github.com/davdan229/kadrograd/actions/workflows/catalog-health.yml) · [4K index updates](https://github.com/davdan229/kadrograd/actions/workflows/uhd-catalog.yml)
