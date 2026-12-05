# CloudStream for Kadrograd

[Русский](README.md)

An Android app based on CloudStream 4.8.0 with the Kadrograd extension and a downloader for DASH and HLS streams with separate audio. The app preserves the CloudStream interface. Its application ID, `ru.kadrograd.cloudstream`, lets it install alongside official CloudStream.

APK 1.0.0-beta.8 includes Kadrograd 1.2.0. The beta.7 to beta.8 upgrade was tested on Android 13 with app data preserved. [Download the APK](https://github.com/davdan229/kadrograd/releases/tag/client-v1.0.0-beta.8) · [Release checks](https://github.com/davdan229/kadrograd/actions/runs/47497839286).

## Downloads and offline playback

The download button opens the quality and audio picker for the available streams. Automatic selection remains a separate menu action. Downloads preserve the selected resolution and audio without re-encoding. Media3 saves VP9 and Opus to WebM, and compatible streams to MP4.

Pausing a DASH or separate-audio HLS download pauses network reads until it resumes. After a crash, the queue is preserved and an unfinished export can be restarted manually. Export needs free space in internal storage. The finished file is copied to your chosen folder.

## Build the client

[upstream.json](upstream.json) pins the CloudStream revision and the APK version. [prepare.py](prepare.py) verifies the files it patches, applies the client changes, and adds files from [overlay](overlay/). [bundle_sources.py](bundle_sources.py) embeds the built extension with its checksum.

To build a published version, check out its release tag in Kadrograd and run these commands from the Kadrograd repository root.

```sh
git clone https://github.com/recloudstream/cloudstream.git upstream
git -C upstream checkout 3796406e636356f556c16e04e1da4e37d6a19038
python3 client/prepare.py upstream
./gradlew :Kadrograd:make makePluginsJson
python3 client/bundle_sources.py upstream
python3 client/make_test_media.py upstream/app/src/androidTest/assets/adaptive
cd upstream
./gradlew :app:assembleStableDebug :app:assembleStableDebugAndroidTest
```

GitHub Actions builds the signed APK, verifies the embedded extension and the signing certificate, then runs the Android checks. [Android build workflow](https://github.com/davdan229/kadrograd/actions/workflows/client.yml) · [Repository architecture and versioning](../docs/architecture.en.md).

CloudStream and the client modifications are distributed under GNU GPL v3. Author and third-party notices are preserved in the build. [License](../LICENSE).
