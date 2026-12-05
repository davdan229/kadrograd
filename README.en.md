# Kadrograd

[Русский](README.md)

Movies, series, animation, and anime from Russian-language catalogs in CloudStream for Android.

**Current release region: Russia.** Dedicated US and European profiles are not available yet. Outside Russia, access to catalogs, streams, and downloads depends on your network and each provider's restrictions.

## Installation

- **CloudStream is already installed.** [Install the extension](#standard-cloudstream)
- **You want the bundled extension and a choice of quality and audio when downloading.** [Download the APK](#cloudstream-with-the-bundled-extension)

### Standard CloudStream

[Open the repository in CloudStream](https://cs.repo/?raw.githubusercontent.com/davdan229/kadrograd/main/repo.json). Confirm the repository in the app, then open it and install **Kadrograd (Кадроград)**.

If the link does not open the app, add the repository manually.

1. In CloudStream, go to **Settings → Extensions → Add repository**.
2. Paste this address into **Repository URL** and confirm.

   ```text
   https://raw.githubusercontent.com/davdan229/kadrograd/main/repo.json
   ```

3. Open the **Кадроград** repository, select **Kadrograd (Кадроград)**, and tap **Install**.
4. Open the source selector on the CloudStream home screen and choose a Kadrograd source.

Extension updates come through the same repository.

### CloudStream with the bundled extension

1. Download and open [CloudStream 1.0.0-beta.9 for Android](https://github.com/davdan229/kadrograd/releases/download/client-v1.0.0-beta.9/CloudStream-Kadrograd-1.0.0-beta.9.apk).
2. After installation, open the app and choose a Kadrograd source on the home screen.
3. If you already have the Kadrograd build, install the new APK over it. Official CloudStream can remain installed alongside it.

[Client documentation](client/README.en.md). The project identifier is `KG-RU-2026`.

## Search and playback

Open **Search** and enable the sources you want in its filter. Stream options appear when you select a movie or episode.

- **Quality and audio.** Choose an available combination in **Sources**. When a stream contains multiple tracks, use the player's **Audio** menu to switch tracks. The extension's **1080p and above only** filter is off by default. CloudStream's quality profile can also affect the available choices.
- **4K and dubbing.** Card badges depend on provider data and CloudStream settings. The **4K Movies** row lists verified UHD streams. A badge on a series may refer to a particular episode.
- **Downloads.** The APK's download button opens the available quality and audio choices. Download support and available options depend on the provider and stream format.
- **Subtitles.** Choose a subtitle track in the player when the provider supplies one.
- **Aspect ratio.** Use **Fit** in the player to preserve the original aspect ratio.

## Sources

| Source | Catalog and availability |
| --- | --- |
| **Zona** | Movies, series, animation, and anime. Includes a 4K row. Supported streams can be downloaded with the Kadrograd APK. |
| **AniLibria and AnimeVost** | Anime. Downloads also work in standard CloudStream when the provider offers a suitable stream. |
| **Kadrograd · Ladybug** | The animated series can be found by its Russian or English title. When the unified catalog is enabled, its title page appears under **Кадроград**. |
| **Mosfilm** | Films and multipart editions published by the studio, available in the unified catalog. |
| **KinoVibe, HDRezka, Filmix** | Optional sources, disabled by default. |

Source addresses and optional providers are configured in the extension settings. Restart CloudStream after changing the enabled providers.

To search the unified catalog, enable **Единый каталог** in the extension settings, restart CloudStream, and select **Кадроград**. Audio options are listed for each episode.

## Support

Include the extension and client versions, source, title, season and episode if applicable, the error message, and whether a VPN was in use. [Report an issue](https://github.com/davdan229/kadrograd/issues).

## Development

[Extension release](https://github.com/davdan229/kadrograd/releases/tag/v1.2.1) · [CloudStream 1.0.0-beta.9](https://github.com/davdan229/kadrograd/releases/tag/client-v1.0.0-beta.9)

- [Architecture, source layout, extension build, and versioning](docs/architecture.en.md)
- [Upstream CloudStream, client changes, and Android checks](client/README.en.md)
- [Extension builds](https://github.com/davdan229/kadrograd/actions/workflows/build.yml) and [Android client checks](https://github.com/davdan229/kadrograd/actions/workflows/client.yml)
- [Third-party notices](NOTICE.md) · [GPL-3.0](LICENSE)
