# Сторонний код / Third-party notices

Кадроград распространяется по GPL-3.0. Адаптеры HDRezka и Filmix доработаны на основе открытого кода.

Kadrograd is distributed under GPL-3.0. Its HDRezka and Filmix adapters build on the open-source projects listed below.

- [recloudstream/cloudstream](https://github.com/recloudstream/cloudstream). Основа APK / Upstream Android client. [Закреплённая ревизия / Pinned revision](client/upstream.json).
- [recloudstream/TestPlugins](https://github.com/recloudstream/TestPlugins), коммит `d87d65a16e1a1a7e895993b4e254dc00f0519dff`: шаблон сборки и Gradle wrapper; public domain согласно README.
- [lxnhere/cloudstream-ruua-extensions](https://github.com/lxnhere/cloudstream-ruua-extensions), коммит `01bc2b2c76a56f73341c9af8a924ce3834b108ac`: исходные адаптеры HDRezka и Filmix, GPL-3.0. Авторы и предшествующие проекты: lxnhere, hexated, CakesTwix.
- [resoul/filmix](https://github.com/resoul/filmix): исходный формат декодирования Filmix, на который ссылается адаптер lxnhere.
- [recloudstream/gradle](https://github.com/recloudstream/gradle): инструмент упаковки `.cs3`, коммит `7cc64f92d88350ecbf775d6332de14dcaa71dcda`, включён исходниками в `build-logic/` вместе с его лицензией. Это исключает зависимость сборки самого упаковщика от доступности старого артефакта на JitPack.

Изменения Кадрограда: общий парсер потоков, корректные метки качества, объединение серий разных озвучек, ограничение параллельных запросов, отмена операций, настройки адресов, адаптер AniLibria API v1, проверки и публикация.

В `build-logic/build.gradle.kts` зависимость Android Gradle Plugin обновлена до 8.13.2 для совместимости D8 с метаданными Kotlin 2.3.

Runtime-зависимости плагина предоставляет клиент CloudStream. HTTP-тесты используют MockWebServer (Square/OkHttp, Apache-2.0).

Фильмы "Большой Бак", "Синтел" и "Слёзы стали" созданы Blender Foundation. Кадроград открывает опубликованные полные версии с оригинальными титрами. [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) · [Архив Wikimedia Commons](https://commons.wikimedia.org/wiki/Category:Blender_movies).

Big Buck Bunny, Sintel, and Tears of Steel are © Blender Foundation. Kadrograd links to the published films with their original credits. [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) · [Wikimedia Commons archive](https://commons.wikimedia.org/wiki/Category:Blender_movies).


"Заряд", "Наполовину полный" и "Сингулярность" созданы Blender Studio / Blender Foundation. Кадроград открывает полные версии из открытого архива с оригинальными титрами.

Charge, Glass Half, and Singularity are by Blender Studio / Blender Foundation. Kadrograd links to complete archived editions with their original credits.

- [Charge](https://commons.wikimedia.org/wiki/File:Charge_-_Blender_Open_Movie-full_movie.webm), [Glass Half](https://commons.wikimedia.org/wiki/File:Glass_Half_-_Blender_Open_Movie-full_movie.webm), [Singularity](https://commons.wikimedia.org/wiki/File:SINGULARITY_-_Blender_Open_Movie-full_movie.webm). [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
