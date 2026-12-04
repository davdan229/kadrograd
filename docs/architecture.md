# Архитектура Кадрограда

Расширение отвечает за каталоги, карточки, озвучки, субтитры и список потоков. Клиент Android отображает интерфейс CloudStream, воспроизводит выбранный поток и сохраняет видео. При выпуске APK пакет расширения собирается из той же ревизии репозитория Кадрограда, что и клиент.

```mermaid
flowchart LR
    sources["Каталоги Zona, AniLibria и AnimeVost"] --> extension["Расширение Кадроград"]
    extension --> cs3["Kadrograd.cs3"]
    cs3 --> repo["Репозиторий расширений"]
    repo --> stock["Обычный CloudStream"]
    cs3 --> apk["APK со встроенным расширением"]
    upstream["CloudStream и доработки клиента"] --> apk
```

## Где находится код

| Путь | Назначение |
| --- | --- |
| [Kadrograd/src/main](../Kadrograd/src/main) | Регистрация источников, запросы к каталогам, карточки и варианты просмотра |
| [Kadrograd/src/test](../Kadrograd/src/test) | Локальные тесты расширения |
| [Kadrograd/src/liveCheck](../Kadrograd/src/liveCheck) | Проверки каталогов, карточек и образцов потоков на источниках |
| [client/upstream.json](../client/upstream.json) | Ревизия исходного CloudStream, версия APK и идентификатор приложения |
| [client/overlay](../client/overlay) | Доработки загрузчика и интерфейса клиента, тесты Android |
| [client/prepare.py](../client/prepare.py) | Подготовка закреплённой ревизии CloudStream и применение доработок |
| [scripts](../scripts) | Упаковка репозитория расширений и проверки источников |
| [.github/workflows](../.github/workflows) | Сборки, проверки Android и задачи по обновлению каталога 4K |

## Что публикуется

**Расширение.** Ветка `main` содержит [repo.json](../repo.json), адрес для добавления репозитория в CloudStream. Ветка `builds` содержит список расширений и пакеты `.cs3`. Список ссылается на пакет по SHA-256, поэтому сохранённая копия списка продолжает работать со своей версией. Отдельные выпуски расширения публикуются в GitHub Releases с тегами `vX.Y.Z`.

**APK.** Сборка включает доработанный клиент и пакет расширения. В GitHub Releases APK и файл SHA-256 публикуются под тегом `client-vX.Y.Z` или `client-vX.Y.Z-beta.N`. Тег указывает на исходники конкретного выпуска. [Сборка и проверки APK](../client/).

## Версии и обновления

У расширения и APK отдельные версии. Исправление увеличивает последний номер, новая совместимая возможность увеличивает средний, несовместимое изменение увеличивает первый. Предварительные выпуски APK нумеруются внутри будущей стабильной версии, например `1.0.0-beta.6`, `1.0.0-beta.7`, затем `1.0.0`.

Android использует возрастающий `versionCode` из [client/upstream.json](../client/upstream.json) и сертификат подписи. CloudStream сравнивает целочисленную версию расширения из [Kadrograd/build.gradle.kts](../Kadrograd/build.gradle.kts). Публичные версии указываются в имени выпуска и файла.

## Сборка расширения

Нужны JDK 21 и Android SDK Platform 35. На Windows выполните из корня репозитория.

```powershell
.\gradlew.bat :Kadrograd:testDebugUnitTest :Kadrograd:make makePluginsJson
python -m unittest discover -s scripts -p test_package_repo.py
python scripts/package_repo.py
```

На Linux используйте `./gradlew`. Пакет появится в `Kadrograd/build/Kadrograd.cs3`, файлы репозитория в `dist/`. Проверки внешних источников запускаются отдельно с флагом `-PliveSources`.

[Сборка и публикация расширения](https://github.com/davdan229/kadrograd/actions/workflows/build.yml) · [Проверки каталогов](https://github.com/davdan229/kadrograd/actions/workflows/catalog-health.yml) · [Обновление индекса 4K](https://github.com/davdan229/kadrograd/actions/workflows/uhd-catalog.yml)
