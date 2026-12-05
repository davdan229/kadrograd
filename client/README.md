# CloudStream для Кадрограда

[English](README.en.md)

Приложение на основе CloudStream 4.8.0 со встроенным расширением Кадроград и загрузчиком DASH и HLS с отдельным звуком. Сборка сохраняет название и интерфейс CloudStream. У неё собственный идентификатор `ru.kadrograd.cloudstream`, поэтому её можно установить рядом с официальным приложением.

В APK 1.0.0-beta.8 встроено расширение Кадроград 1.2.0. Установка клиента поверх beta.7 с сохранением данных проверена на Android 13. [Скачать APK](https://github.com/davdan229/kadrograd/releases/tag/client-v1.0.0-beta.8) · [Проверки выпуска](https://github.com/davdan229/kadrograd/actions/runs/47497839286)

## Скачивание и офлайн-просмотр

Кнопка скачивания открывает выбор качества и озвучки. Автоматический выбор остаётся отдельным действием в меню. Загрузчик сохраняет исходное разрешение и выбранный звук без перекодирования. VP9 и Opus сохраняются в WebM с помощью Media3, совместимые MP4-потоки сохраняются в MP4.

Пауза DASH и HLS с отдельным звуком останавливает чтение до возобновления загрузки. После аварийного завершения очередь сохраняется, а незавершённый экспорт можно запустить заново вручную. Для экспорта нужно свободное место во внутреннем хранилище. Готовый файл копируется в выбранную папку.

## Сборка клиента

В [upstream.json](upstream.json) закреплены ревизия исходного CloudStream и версия APK. [prepare.py](prepare.py) проверяет контрольные суммы изменяемых файлов, применяет изменения и добавляет файлы из [overlay](overlay/). [bundle_sources.py](bundle_sources.py) встраивает собранный пакет Кадрограда с контрольной суммой.

Чтобы собрать опубликованную версию, используйте исходники её тега. Команды для сборки из корня репозитория Кадрограда.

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

В [GitHub Actions](https://github.com/davdan229/kadrograd/actions/workflows/client.yml) собирается подписанный APK, проверяются встроенный пакет и сертификат, затем запускаются проверки на Android. [Архитектура репозитория и правила версий](../docs/architecture.md).

CloudStream и доработки клиента распространяются по GNU GPL v3. Сведения об авторах и сторонних компонентах сохраняются в сборке. [Лицензия](../LICENSE)
