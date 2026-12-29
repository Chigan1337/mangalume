# Глубокий аудит каталога и тегов RU-источников (v0.3.0)

Дата: 29.12.2026. Парсеры: `com.github.clquwu:kotatsu-parsers-redo:df7873874d`. Полные сырые данные:
`catalog-deep-audit.json` (секции `capabilitiesAndTags`, `catalogDepth`, `paginationFix` по каждому источнику,
сводка `summary.rows`). Харнесс: `parsers-bridge/src/test/kotlin/com/mangalume/reader/sources/CatalogDeepAuditTest.kt`
(host-JVM, тот же `MangaLoaderContext` и PublicSuffix-обход, что в `SourceAuditTest.kt`).

## Как снимали
- 22 цели: 16 рабочих RU-источников из `SOURCE_AUDIT.md` (SEIMANGA, MANGABUFF, READMANGA_RU, REMANGA, SELFMANGA,
  MANGACHAN, ZENMANGA, XCOMIC_RU, TOMILOLIB, WAMANGA, DESUME, MANGABALL_RU, COMX, SENKURO, MANGAPLUSPARSER_RU,
  TWOKINDS_RU, TWOKINDS, YAKSHACOMICS) + MANGALIB, ACOMICS, USAGI, HENCHAN. `getList(offset, sort, filter)` напрямую,
  OkHttp connect 10 / read 15 / call 20 с, повторы на 502/таймаут (1 ретрай), concurrency 4.
- `probeCapabilitiesAndTags`: `availableSortOrders`, `filterCapabilities`, `getFilterOptions()`, поиск нативных тегов
  «Этти/Ecchi», «Исекай/Isekai/Исэкай», «Фэнтези», «Романтика» (точное нормализованное совпадение по title/key, как в
  мосте), затем до 30 страниц адаптивным offset по каждому тегу и по паре тегов (если оба есть).
- `probeCatalogDepth`: характеристика первых 10 страниц при шаге фикс. `+20` и адаптивном `offset += size`, затем
  глубокий проход (до 80 страниц или 95 с на сортировку) popular и newest, объединение ключей, подсчёт тегов по
  `manga.tags` карточек.
- `probeBridgePaging`: 8 страниц через реальный `SearchPaging` (как в мосте после фикса) против старого `page*20`.
- Запуск:
  ```
  gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.CatalogDeepAuditTest.probeCapabilitiesAndTags"
  gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.CatalogDeepAuditTest.probeCatalogDepth"
  gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.CatalogDeepAuditTest.probeBridgePaging"
  ```
  Переменные: `CATALOG_AUDIT_SOURCES=SEIMANGA,MANGACHAN`, `CATALOG_AUDIT_MAX_PAGES`, `CATALOG_AUDIT_TAG_PAGES`,
  `CATALOG_AUDIT_LOG_HOSTS` (лог URL в `%TEMP%/catalog-audit-urls.log`).

## Почему приложение показывало мало тайтлов (корневые причины)
1. **Фиксированный шаг `offset = page * 20` при реальных размерах страниц 24/30/36/50/60.**
   - Grouple (SEIMANGA, READMANGA_RU, SELFMANGA) отдают по **50** тайтлов на `/list?offset=N`: шаг 20 повторяет
     30 из 50. Замер: 8 страниц старым способом — 190 уникальных и **210 дублей**; адаптивно (0, 50, 100…) —
     **400 уникальных, 0 дублей**. На 10 страницах: 230 уникальных против 500.
   - XCOMIC_RU (36/стр.): старый шаг — 180 уник./108 дублей против 288/0.
   - TOMILOLIB, DESUME, MANGABALL_RU (24/стр.): 168 уник./24 дубля против 192/0; на длинном проходе старый шаг
     после 7 страниц начинает повторять страницы.
   - COMX, SENKURO (10/стр.): старый шаг 20 через `Paginator` перепрыгивает страницы (offset 20 → page 3),
     т.е. **теряет половину каталога**; адаптивный шаг 10 идёт подряд.
   - ZENMANGA (30/стр., `firstPage=0`): старый шаг на 4-й странице повторяет ту же страницу (89 уник. за 4 стр.),
     адаптивно — 291 за 10 стр., 2391 за 80 стр.
2. **Кэш `Paginator` внутри `PagedMangaParser` ключуется только по offset.** Один инстанс парсера на источник
   использовался для разных запросов с разным размером страницы (popular 50, тег 20, поиск 40): `onListReceived`
   перезаписывал `pages[offset+size] = page+1` чужого запроса → пропуск страниц. Исправлено пулом парсеров
   «источник + подпись запроса» (см. `KotatsuSourcesFacade`).
3. **Поиск/индексация читали только 1–2 страницы.** Старый `SearchCoordinator` для непринятых источников делал
   `maxPages=1`, а локальный индекс наполнялся только из результатов поиска (~2500 тайтлов по RU). Глубина
   каталога RU-источников — десятки тысяч (см. таблицу).
4. **MANGACHAN и «Этти + Исекай» → 4 тайтла.** У MANGACHAN 41 нативный тег, «Этти» есть (`key="этти"`), а
   **«Исекай» нативного тега нет** (есть только свободные теги карточек вроде `Isekai`). Мост применял только
   «Этти», старый код брал страницу 0 = 20 тайтлов, из которых лишь **4** имели тег Isekai на карточке → 4 после
   проверки. Весь нативный тег «Этти» — **22 страницы, 414 тайтлов**, из них **68** имеют тег Isekai на карточке.
5. **Разреженные теги на карточках Grouple/XCOMIC/ZENMANGA.** На SEIMANGA из 1500 тайтлов выдачи по тегу «Этти»
   только 20 имеют «Этти» в `manga.tags` карточки (на карточке печатаются 2–3 жанра), на XCOMIC — 22 из 1080.
   Строгая проверка Rust (`filter.evaluate`) отвергала бы такие тайтлы как `rejected`. Теперь мост (и индексатор)
   добавляет в `tags` нативный тег, реально применённый в запросе; для тегового прохода индексатора это
   гарантирует попадание в `catalog.search`.
6. **Нет метаданных индексации.** Каждый запуск заново индексировал источники. Добавлены `MIGRATION_3`
   (`source_index_state`), методы `index.status` / `index.mark` и режим `CatalogIndexer.indexNow(deep=false)` —
   инкрементальное обновление только для источников прочитанных/открытых тайтлов.

## Возможности источников и глубина тегов
`multi` — `isMultipleTagsSupported`, `excl` — `isTagsExclusionSupported`, `search` — `isSearchSupported`,
`swf` — `isSearchWithFiltersSupported`. Теги: `уник/всего` за ≤30 страниц адаптивно, `стоп` — причина остановки.
«Этти+Исекай» — нативный совместный запрос (если оба тега есть) либо пересечение по тегам карточек.

| Источник | Стр./page | Сортировки | multi/excl/search/swf | Тегов | Этти | Исекай | Фэнтези | Романтика | Этти+Исекай |
|---|---:|---|---|---:|---|---|---|---|---|
| SEIMANGA | 50 | UPDATED, POPULARITY, RATING, NEWEST, ALPHABETICAL, ADDED | T/T/T/T | 35 | 1500+/cap (30 стр.) | 299 (7 стр., конец) | 1500+/cap | 1500+/cap | **135** (AND, 4 стр., конец) |
| READMANGA_RU | 50 | те же | T/T/T/T | 42 | 982 (21 стр., конец) | 1500+/cap | 1500+/cap | 1500+/cap | **111** (AND, конец) |
| SELFMANGA | 50 | те же | T/T/T/T | 34 | **70** (3 стр., конец) | нет тега | 947 (конец) | 979 (конец) | 0 (нет isekai) |
| MANGABUFF | 60* | UPDATED, POPULARITY | T/T/T/T | 40 | 58 уникальных, фильтр игнорируется | нет | то же | то же | — (фильтр сломан) |
| REMANGA | 20 | UPDATED, POPULARITY, RATING, NEWEST | T/T/T/F | 41 | 600+/cap | нет тега | 600+/cap | 600+/cap | 0 (нет isekai) |
| MANGACHAN | 20 | POPULARITY, RATING, NEWEST, ALPHABETICAL | T/T/T/F | 41 | **414** (22 стр., конец) | нет тега | 600+/cap | 460+ (time) | **68** (Этти ∩ тег Isekai на карточке) |
| ZENMANGA | 30 | UPDATED, POPULARITY, RATING, NEWEST (+ASC) | T/T/T/T | 33 | 0 (пусто) | 900+/cap* | 900+/cap | 900+/cap | 0* (API: повтор `labelsInclude` = последний тег) |
| XCOMIC_RU | 36 | UPDATED, POPULARITY, RATING, NEWEST, ALPHABETICAL | T/T/T/T | 144 | 1080+/cap | 668 (20 стр., конец) | 1080+/cap | 1080+/cap | **205** (AND, конец; теги карточек разрежены) |
| TOMILOLIB | 24 | UPDATED…POPULARITY_MONTH | F/F/T/T | 0 | — | — | — | — | — (нет нативных тегов; Isekai в тегах карточек у 176) |
| WAMANGA | 20 | ALPHABETICAL | F/F/T/F | 0 | — | — | — | — | — (нет нативных тегов; в карточках 71 Этти / 85 Isekai / 9 оба) |
| DESUME | 24 | UPDATED, POPULARITY, NEWEST, ALPHABETICAL | T/F/T/F | 140 | 512 (23 стр., конец) | 720+/cap | 720+/cap | 720+/cap | **54** (AND, конец; 53 подтверждено тегами) |
| MANGABALL_RU | 24 | UPDATED…RELEVANCE | T/T/T/T | 96 | 2 (конец) | 123 (конец) | 267 (конец) | 348 (конец) | **1** (подтверждён) |
| COMX | 10 | 10 сортировок | T/T/T/F | 0 (404) | — | — | — | — | — |
| SENKURO | 10 | UPDATED, POPULARITY | T/T/T/T | 1112 | 300+/cap | 90+ (429) | 429 | 429 | — (429) |
| MANGAPLUSPARSER_RU | — | UPDATED, POPULARITY, ALPHABETICAL | T/F/T/T | 15 | нет | нет | нет | 0 (конец) | — |
| TWOKINDS_RU / TWOKINDS | 1 (SinglePage) | NEWEST | F/F/T/F | 4 | нет | нет | 1 | 1 | — |
| YAKSHACOMICS | 20 | 11 сортировок | н/д (filterOptions ParseException) | 0 | — | — | — | — | — |
| MANGALIB / USAGI / HENCHAN | — | — | — | — | 403 `api.cdnlibs.org` / 404 / ParseException popular | — | — | — | — |
| ACOMICS | — | UPDATED, POPULARITY, ALPHABETICAL | T/F/T/F | 0 | пустые списки | — | — | — | — |

\* MANGABUFF: сайт отдаёт 60 карточек на странице (два блока карточек, 58 уникальных), но `sort=popular` ломает
пагинацию (`?sort=popular&page=2` возвращает ту же страницу) **и** игнорирует `genres[]`. `sort=latest` (UPDATED) ведёт
себя так же. Проверено curl: без `sort` или с `sort=rating` сайт постраничен и фильтрует жанры — это баг парсера/сайта,
мост его обойти не может; индексатор пропускает теги MANGABUFF по проверке «первая страница тега = первая страница
popular».
\* ZENMANGA: `api.inkstory.net/v2/books?labelsInclude=a&labelsInclude=b` применяет **последний** тег (не AND):
`ecchi&isekai` вернул выдачу `isekai`. Поэтому ZENMANGA в мосте помечен как однотеговый (`MULTI_TAG_UNSAFE_SOURCES`),
а тег «Этти» (`labelsInclude=ecchi`) отдаёт 0 тайтлов — на ZenManga действительно нет Этти; `isekai`/`fantasy`/`romance`
работают по отдельности (≥900+ каждый, cap 30 стр.). В `catalog-deep-audit.json` поле `tagBothUnique=900` для ZENMANGA —
артефакт этого бага API, не настоящее пересечение.

## Глубина каталога (popular + newest, cap 80 страниц на сортировку)
`step20`/`adaptive` — уникальные за первые 10 страниц; `перекрытие 0-1` — сколько тайтлов страницы 1 совпало со
страницей 0. `deep` — адаптивный проход (80 стр. или конец/ошибка). `union` — объединение popular+newest.

| Источник | Стр. | popular deep | newest deep | stop | step20 vs adaptive (10 стр.) | union | Этти / Isekai / оба в union |
|---|---:|---|---|---|---|---:|---|
| SEIMANGA | 50 | 4000 (cap) | 4000 (cap) | cap | 230 (ov 30) / 500 (ov 0) | **5327** | 1468 / 0* / 0* (теги карточек разрежены) |
| READMANGA_RU | 50 | 4000 (cap) | 4000 (cap) | cap | 230 / 500 | **6628** | 295 / 0 / 0 |
| SELFMANGA | 50 | **3295** | 3295 (тот же порядок) | empty (67 стр.) | 230 / 500 | **3295** (полный) | 70 / 0 / 0 |
| MANGABUFF | 60* | 58 | 58 (sort→POPULARITY) | repeat page 2 | 58 / 58 | **58** | 0 / 0 / 0 |
| REMANGA | 20 | 1600 (cap) | 478 (error на 24 стр.) | cap/error | 200 / 200 | **2072** | 48 / 0 / 0 |
| MANGACHAN | 20 | 1600 (cap) | 1600 (cap) | cap | 200 / 200 | **3198** | 200 / 428 / 48 |
| ZENMANGA | 30 | 2391 | 2387 | cap | 89 (repeat) / 291 | **4703** | 0 / 0 / 0 (теги в списке пустые) |
| XCOMIC_RU | 36 | 2880 (cap) | 2880 (cap) | cap | 108 (repeat) / 360 | **4801** | 38 / 23 / 4 |
| TOMILOLIB | 24 | **958** | 953 | empty (41 стр.) | 144 (repeat) / 240 | **958** (полный) | 0 / 176 / 0 |
| WAMANGA | 20 | 1600 (cap, ALPHABETICAL) | 1600 | cap | 200 / 200 | **1600** | 71 / 85 / 9 |
| DESUME | 24 | 1920 (cap) | 1920 (cap) | cap | 144 (repeat) / 240 | **3365** | 353 / 514 / 47 |
| MANGABALL_RU | 24 | **745** | 745 | empty (33 стр.) | 144 (repeat) / 240 | **745** (полный) | 2 / 123 / 1 |
| COMX | 10 | 800 (cap) | 800 (cap) | cap | 100 / 100 | **1600** (сортировки не пересекаются) | 0 / 0 / 0 |
| SENKURO | 10 | 230 (429) | 0 (429) | error | 100 / 100 | **230** | — (429) |
| MANGAPLUSPARSER_RU | 2 | 2 | 2 | empty | 2 / 2 | 2 | 0 / 0 / 0 |
| TWOKINDS_RU, TWOKINDS | 1 | 1 | 1 | empty | 1 / 1 | 1 + 1 | 0 / 0 / 0 |
| YAKSHACOMICS | 20 | **63** | 63 | empty (5 стр.) | 63 / 63 | **63** | 0* (теги не парсятся) |
| MANGALIB, USAGI, HENCHAN, ACOMICS | — | 0 | 0 | error/empty | — | 0 | — |

\* На SEIMANGA/READMANGA_RU/XCOMIC_RU/ZENMANGA теги в `manga.tags` из списка неполные; «Этти/Исекай» в union — нижняя
оценка. Реальные размеры теговых выборок — в таблице тегов выше (SEIMANGA: Этти ≥1500, Исекай 299, оба 135;
READMANGA_RU: Этти 982, Исекай ≥1500, оба 111; ZENMANGA: Исекай ≥900).
Итог по `summary.totalUnionUniqueAcrossSources`: **38 647** уникальных тайтлов, измеренных на 22 целях (по 16 рабочим
RU-источникам — практически столько же; крупные источники SEIMANGA, READMANGA_RU, MANGACHAN, ZENMANGA, XCOMIC_RU,
WAMANGA, REMANGA, DESUME, COMX не исчерпаны на cap 80 страниц). Это нижняя оценка реального каталога.

## Поведение offset по типам парсеров (что реализовано в мосте)
- **`PagedMangaParser`** (MANGABUFF, REMANGA, ZENMANGA, XCOMIC, TOMILOLIB, WAMANGA, DESUME, MANGABALL_RU, COMX,
  SENKURO, MANGAPLUSPARSER_RU): `offset` — item-offset; `Paginator.getPage(offset)` = `offset/pageSize + firstPage`
  (+1 при остатке), а `onListReceived` запоминает `pages[offset + returnedSize] = page + 1`. Адаптивный шаг
  `nextOffset = offset + returnedSize` попадает в этот кэш и запрашивает следующую страницу независимо от
  объявленного `pageSize` (важно для ZENMANGA `firstPage=0`, XCOMIC 36, TOMILOLIB/DESUME 24, COMX 10, ZENMANGA 30).
  Кэш безопасен только пока парсер обслуживает одну подпись запроса → пул парсеров по подписи.
- **`AbstractMangaParser` с прямым offset** (Grouple: SEIMANGA/READMANGA_RU/SELFMANGA; Chan: MANGACHAN): offset
  передаётся как `?offset=N`; размер страницы 50 (Grouple) / 20 (Chan); адаптивный шаг = 50/20, дублей нет.
- **`SinglePageMangaParser`** (TWOKINDS/TWOKINDS_RU): `offset > 0` → пустой список, адаптивный шаг `0 → 1 → пусто`.
- **MANGABUFF**: `page=1` без параметра, `page=2` добавляет `&page=2`; сайт с `sort=popular` отдаёт ту же страницу →
  `SearchPaging` обнаруживает страницу из одних уже виденных ключей (`repeated page`) и возвращает пустой результат
  с `hasMore=false`; индексатор останавливается после 2 страниц вместо 8+ пустых запросов.

## Проверка фикса пагинации моста (`paginationFix`, 8 страниц)
| Источник / запрос | Новый `SearchPaging` | Старый `page*20` |
|---|---|---|
| SEIMANGA, READMANGA_RU, SELFMANGA popular/newest/Этти | 400 уник., 0 дублей (offset 0,50,…,350) | 190 уник., **210 дублей** |
| SELFMANGA тег Этти (всего 70) | 70 уник., 0 дублей, 3 запроса (0,50,70) | 70 уник., 70 дублей, 5 запросов |
| XCOMIC_RU popular/newest/Этти | 288 уник., 0 дублей (0,36,…,252) | 180 уник., 108 дублей |
| TOMILOLIB / DESUME / MANGABALL_RU | 192 уник., 0 дублей (0,24,…,168) | 168 уник., 24 дубля |
| ZENMANGA popular / newest | 231/227 уник., 9/13 дублей (0,30,…,210) | 179/167 уник., 61/73 дубля |
| MANGABUFF popular | 58 уник., остановка после 2 стр. (`repeated-page`) | 58 уник., 420 дублей за 8 стр. |
| COMX popular (10/стр.) | 80 уник. за 8 стр. (0,10,…,70) | 80 за 8 стр., но offset 20,40… = страницы 3,5… — **каждая вторая страница пропущена** |
| MANGACHAN / REMANGA / WAMANGA (20/стр.) | совпадает со старым (0,20,…), 160 уник./0 дублей | так же |

## Известные ограничения хоста и источников
- **PublicSuffix**: `okhttp-android` ищет `assets/PublicSuffixDatabase.list`; на host-JVM тест подставляет список из
  `parsers-bridge/src/test/resources/okhttp-publicsuffix/`. Без него Grouple-источники (SEIMANGA, READMANGA_RU,
  SELFMANGA, MANGALIB и др.) ложно падают. Прод-код не затронут (на Android ассет на месте).
- **WebView/Bitmap** для списков не требуются; JS-источники (WESTMANGA и др.) на хосте `HOST_INCONCLUSIVE`.
- **MANGALIB**: `api.cdnlibs.org` отдаёт 403 на `tags` и списки с этого хоста (в прошлом аудите поиск иногда работал);
  **USAGI** — 404 (`web.usagi.one`), **ACOMICS** — пустые списки, **HENCHAN** — `ParseException` на popular/newest
  (работает только текстовый поиск), **YAKSHACOMICS** — списки работают (63 тайтла), но `getFilterOptions()` падает
  (`Root not found`), теги недоступны.
- **SENKURO** aggressively rate-limits (429 после ~10–20 запросов) — индексатор держит для него малые лимиты.
- **MANGABUFF** — см. выше: популярное/новинки/теги через парсер фактически не листаются; поиск по тексту работает.

## `CatalogIndexer` (v0.3.0)
Контракт: `com.mangalume.reader.catalog.CatalogIndexer(scope, facade, core)` + `CatalogIndexProgress`
(`active, language="ru", doneSources, totalSources, indexedTitles, currentSource, phase, lastIndexedAt, message`),
`start(sources, deep=true, tagIds=emptyList()): Boolean`, `cancel()`, `indexNow(...): Int`, `state: StateFlow`.

- **`deep = true` (полный индекс, режим `full`)**:
  1. `popularity` — `profile.popularPages` страниц; 2. `newest` — `profile.newestPages` (пропускается, если у
  источника нет сортировок NEWEST/ADDED/UPDATED); 3. теги — для `tagIds + DEFAULT_TAG_IDS` (isekai, fantasy, romance,
  ecchi, harem, adventure, action, comedy, drama, reincarnation, system, magic, school, supernatural, martial-arts,
  slice-of-life, shoujo, shounen, seinen, yuri, yaoi), по одному каноническому тегу на запрос
  (`NativeFilterRequest(includeTagAliases=[алиасы], sort="popularity")`), `profile.tagPages`/`tagPagesById` страниц,
  общий бюджет `tagBudgetPages`. Алиасы берутся из `core.tagsAliases()` (кэшируются на прогон), нативный тег
  ищется тем же точным нормализованным совпадением, что в мосте.
  - Нет нативного тега (`findNativeTag == null`) или `nativeFiltersApplied == false` → проход пропускается.
  - Первая страница тега совпадает по множеству ключей с первой страницей popular → фильтр игнорируется
    источником (MANGABUFF) → проход отклоняется, остальные теги источника пропускаются.
  - Результаты тега индексируются с добавленным нативным `RawTagDto` в `tags` (идемпотентно; при повторной
    встрече тайтла в другом проходе теги объединяются и тайтл переиндексируется) → разреженные карточки
    Grouple/XCOMIC/ZENMANGA перестают терять теги в `catalog.search`/`filter.evaluate`.
  - Страницы: остановка на пустой, ошибке, идентичной предыдущей странице, 2 страницах подряд без новых ключей;
    батчи `core.catalogIndex` по ≤100; дедуп по `TitleDto.key`.
  - По завершении источника: `core.indexMark(sourceId, "full", success=true, indexedCount=уникальных тайтлов источника
    за прогон, at=now)`; если 0 страниц и была ошибка — `success=false, error=короткая ошибка`; отмена источник не
    помечает.
- **`deep = false` (инкрементальное обновление, режим `refresh`)**: только `sort="newest"` страницы 0..1 (≤2
  запросов), без тегов и без popular; `core.indexMark(sourceId, "refresh", true, indexedCount=уникальных за прогон,
  at=now)`; ошибка на первой странице → `"refresh", false, error`; пустой список — не ошибка (`refresh, true, 0`).
- Профили по источникам подобраны по этому аудиту (страницы на сортировку/тег/бюджет):
  SEIMANGA 40/24/12 (бюджет 160), READMANGA_RU 40/24/12 (160; isekai 30, ecchi 20), SELFMANGA 30/6/10 (120),
  MANGABUFF 2/2/2 (4), REMANGA 30/12/12 (140), MANGACHAN 30/20/12 (180; ecchi 24), ZENMANGA 30/12/10 (140; isekai 24),
  XCOMIC_RU 24/12/10 (140; ecchi 24, isekai 20), TOMILOLIB 41/4/8 (40), WAMANGA 40/4/8 (40), DESUME 24/12/12 (160;
  ecchi 24, isekai 30), MANGABALL_RU 32/4/12 (120), COMX 20/20/4 (8), SENKURO 10/6/6 (40), YAKSHACOMICS 5/4/4 (16),
  мелкие 2–4 страницы, по умолчанию 12/8/8 (бюджет 100). Прогресс обновляется после каждой страницы
  (`phase`: Подготовка/Популярное/Новинки/Теги/Обновление/Готово/Отменено/Ошибка), `message` — только короткое
  «Источник X: ошибка» / «Отменено». Параллелизм по источникам 2, страницы источника — последовательно.
- **Ожидаемый объём за один полный прогон**: ~17,3 тыс. страничных слотов popular+newest по профилям → после
  дедупликации ≈ **13–14,5 тыс.** уникальных тайтлов + теговые проходы (≈1,4 тыс. страниц суммарного бюджета,
  в основном пересекаются с популярным, но добавляют Этти/Исекай/Фэнтези/Романтику вне топов) → ориентировочно
  **15–18 тыс.** уникальных тайтлов за прогон против ~2,5 тыс. до v0.3.0; потолок каталога ≥38,6 тыс. (можно
  поднять лимиты профилей без изменения кода моста/ядра). Время полного прогона на устройстве/хосте — порядка
  5–10 минут (2 источника параллельно); обновление `deep=false` — 2 страницы на источник (~0,3–1,5 с на источник).

### До/после по жалобе («Этти + Исекай», RU)
| Источник | Было (v0.2.0) | Стало (глубокий индекс + фикс) |
|---|---|---|
| MANGACHAN | **4** (стр. 0 тега Этти = 20 тайтлов, 4 с тегом Isekai) | **68** (все 22 стр. тега Этти = 414 тайтлов; тег Этти проиндексирован, Isekai берётся из тегов карточек) |
| SEIMANGA | 0–4 (нативный AND-тег есть, но карточки отдают 2–3 жанра → строгая проверка отвергала почти всё; плюс 1 страница) | **135** (нативный AND «Этти+Исекай», теги моста/индексатора) |
| READMANGA_RU | единицы/0 (разреженные карточки + 1 стр.) | **111** (нативный AND; индексатор: ecchi 20 стр. + isekai 30 стр.) |
| DESUME | 0–4 (1 стр. по 24) | **54** (53 подтверждено тегами; полный проход тегов) |
| XCOMIC_RU | 0 (разреженные карточки) | **205** по нативному AND (в карточках подтверждено только 4, поэтому в индексе теги проставлены теговыми проходами) |
| MANGABALL_RU | 1 | **1** (подтверждён) |
| WAMANGA | 0 (нет нативных тегов; в индексе не было) | **9** (по тегам карточек в глубоком индексе: 71 Этти, 85 Isekai в union) |
| ZENMANGA / SELFMANGA / REMANGA / MANGABUFF / TOMILOLIB | 0 | 0 (нативно нет Этти или Isekai; см. таблицы) |

Итого по RU: **≥378 подтверждённых** (SEIMANGA 135 + READMANGA_RU 111 + DESUME 54 + MANGACHAN 68 + MANGABALL_RU 1 +
WAMANGA 9) и до **≈583** с учётом нативного AND XCOMIC_RU (205), против «4 на MANGACHAN» в жалобе.

## Персистентность каталога и инкрементальное обновление (требование v0.3.0)
- Строки каталога (`series`, `series_tags`, `series_fts`) уже лежат в SQLite и переживают перезапуск.
- `MIGRATION_3` добавляет `source_index_state(source_id PK, last_full_at, last_refresh_at, indexed_count,
  last_error)`. Методы ядра: `index.status` → `{"items":[{sourceId,lastFullAt,lastRefreshAt,indexedCount,lastError}]}`
  (сортировка по `sourceId`), `index.mark` → `{"ok":true}` (см. `docs/CONTRACTS.md` §5). Kotlin:
  `CoreRepository.indexStatus()`, `CoreRepository.indexMark(...)`, модели `IndexSourceStateDto`, `IndexStatusResponse`,
  `CatalogStats`, `CatalogSourceStat` в `data/CoreFeatureModels.kt`.
- Рекомендуемый сценарий запуска приложения (Agent F):
  - при старте **не** вызывать полную индексацию: `core.indexStatus()`; для источников, у которых `lastFullAt == 0`,
    при необходимости один раз запустить `catalogIndexer.start(deep = true)` (или по кнопке пользователя);
  - для источников, содержащих прочитанные/открытые тайтлы (история/библиотека), запустить
    `catalogIndexer.start(refreshSources, deep = false)` — 2 страницы `newest` на источник, `indexMark(..., "refresh")`;
  - периодически (например, раз в N дней) или по кнопке — `start(allRuSources, deep = true)`.
- `CatalogIndexer.indexNow(sources, deep=false)` и `start(sources, deep=false)` полностью поддерживают этот режим;
  `CatalogIndexProgress.lastIndexedAt` обновляется по завершении и сохраняется после отмены/ошибки.

## Замечания для интеграции (Agent F/G)
- `SourcePageResult` получил поле `nextOffset: Int? = null` (в конце, с дефолтом) — существующие конструкторы/копии
  совместимы. `SourcesFacade` получил методы с реализацией по умолчанию: `searchAtOffset(sourceId, query,
  nativeFilter, offset)` и `nativeTags(sourceId)` — `UnavailableFacade` и другие реализации продолжат компилироваться.
- `search(page)` теперь адаптивный: страницы 0,1,2… одного запроса возвращают различные результаты; повторяющаяся
  страница (все ключи уже видны в сессии) возвращает пустой `titles` и `hasMore=false`.
- Если включённые нативные теги реально отправлены источнику, мост добавляет их в `TitleDto.tags` — строгая проверка
  `core.filterEvaluate` перестаёт отвергать тайтлы Grouple/XCOMIC с разреженными тегами карточек.
- ZENMANGA в мосте трактуется как однотеговый (`MULTI_TAG_UNSAFE_SOURCES`): для фильтра «Этти + Исекай» будет
  отправлен только первый смапленный тег (Этти → 0 результатов, что правдиво для ZenManga).
