# Kadrograd

[Русский](README.md)

Movies, series, animation, and anime from Russian-language catalogs in CloudStream for Android.

**Current release region: Russia.** Dedicated US and European profiles are not available yet. Outside Russia, access to catalogs, streams, and downloads depends on your network and each provider's restrictions.

## Installation

| What to install | When to choose it | Release |
| --- | --- | --- |
| **Kadrograd extension** | You already use CloudStream and want the catalogs, search, and playback. | [Kadrograd 1.2.1 extension (.cs3)](https://github.com/davdan229/kadrograd/releases/tag/v1.2.1) |
| **CloudStream for Kadrograd** | You want the built-in extension and a choice of quality and audio when downloading. | [CloudStream 1.0.0-beta.9 APK](https://github.com/davdan229/kadrograd/releases/tag/client-v1.0.0-beta.9) |

### Extension for standard CloudStream

1. In CloudStream, go to **Settings → Extensions → Add repository**.
2. Paste the repository address.

   ```text
   https://raw.githubusercontent.com/davdan229/kadrograd/main/repo.json
   ```

3. Install **Kadrograd**. Extension updates come through the same repository.

[Open the repository in CloudStream](https://cs.repo/?raw.githubusercontent.com/davdan229/kadrograd/main/repo.json). The project identifier is `KG-RU-2026`.

### CloudStream with the bundled extension

1. Download and open [CloudStream-Kadrograd-1.0.0-beta.9.apk](https://github.com/davdan229/kadrograd/releases/download/client-v1.0.0-beta.9/CloudStream-Kadrograd-1.0.0-beta.9.apk).
2. Open the app and select a Kadrograd source on the home screen.
3. To update the client, install the new Kadrograd APK over the previous one. The beta.7 to beta.8 upgrade was tested on Android 13 with app data preserved.

CloudStream for Kadrograd can be installed alongside official CloudStream. The APK and the extension have separate versions. [Client and build documentation](client/README.en.md).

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

- [Architecture, source layout, extension build, and versioning](docs/architecture.en.md)
- [Upstream CloudStream, client changes, and Android checks](client/README.en.md)
- [Extension builds](https://github.com/davdan229/kadrograd/actions/workflows/build.yml) and [Android client checks](https://github.com/davdan229/kadrograd/actions/workflows/client.yml)
- [Third-party notices](NOTICE.md) · [GPL-3.0](LICENSE)
