# Аудит источников MangaLume (v0.2.0)

Дата: 29.12.2026. Парсеры: `com.github.clquwu:kotatsu-parsers-redo:df7873874d`. Полные данные: `source-audit-results.json` (`summary`, массив `results`, `russianDeepCheck`, `spotCheck`). Харнесс: `parsers-bridge/src/test/kotlin/com/mangalume/reader/sources/SourceAuditTest.kt`.

## Как проверяли
- Host-JVM probe всех **1015 не-broken** парсеров (из 1405; 390 помечены библиотекой как broken и скрыты приложением): `getList(0, popularSort, MangaListFilter.EMPTY)`, concurrency 12, таймаут 14.5 с на источник, OkHttp connect 10 / read 12 / call 15 с, UA Android Chrome, локали `ru-RU, en`.
- Статусы: `OK` (непустой список), `EMPTY` (успех, 0 результатов), `HTTP_4xx`, `HTTP_5xx`, `TIMEOUT`, `NETWORK` (DNS/TLS/connect), `PARSER_ERROR`, `HOST_INCONCLUSIVE` (нужен WebView/Bitmap/браузер — проверить на устройстве).
- Deep-check русского: 36 кандидатов (31 с locale `ru` + 5 по ключевым словам): popular + latest + поиск «магия» и «любовь»; для топ-12 — `getDetails` (главы) и `getPages` (первая страница).
- Важно для хоста: `okhttp-android` ищет `assets/PublicSuffixDatabase.list`, которого нет в JVM-тестах. Тест подставляет список из `parsers-bridge/src/test/resources/okhttp-publicsuffix/` (только тест); без этого Grouple-источники (MangaLib, ReadManga, SelfManga, Seimanga и др.) ложно падали бы. Прод-код не менялся.
- Повторные пробы: `scripts/source-audit-spot.txt` + `auditSpotCheck` (секция `spotCheck`).

## Итог по каталогу (1015 не-broken)
| Статус | Всего | Non-adult (780) | Adult (235) |
|---|---:|---:|---:|
| OK | **399 (39.3%)** | 307 | 92 |
| EMPTY | 116 | 86 | 30 |
| HTTP_4xx | 239 | 178 | 61 |
| HTTP_5xx | 22 | 20 | 2 |
| TIMEOUT | 32 | 25 | 7 |
| NETWORK (DNS/TLS) | 188 | 146 | 42 |
| PARSER_ERROR | 13 | 12 | 1 |
| HOST_INCONCLUSIVE | 6 | 6 | 0 |

Детали ошибок: 4xx — 403 ×137 (Cloudflare/WAF), 404 ×70 (мёртвые домены/сменившиеся URL), 400 ×13, 405 ×8, 429 ×7; сеть — `UnknownHostException` 109, TLS/PKIX 63 (в основном истёкшие/невалидные сертификаты), SSLPeerUnverified 4. `HOST_INCONCLUSIVE`: WESTMANGA, LEITORDEMANGA, TEMPLESCAN, COMIX (нужен JS WebView — на устройстве поддержан), MANGALIVRE, GOCTRUYENTRANHVUI (нужен браузер/Cloudflare — в бридже не реализовано).

## По языкам (нормализация locale до base; неизвестные и пустые → other)
| Язык | Тестировано | OK | EMPTY | 4xx | 5xx | TIMEOUT | NET | PARSER | HOST |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| ru | 31 | 15 | 1 | 5 | 2 | 3 | 4 | 1 | 0 |
| en | 286 | 122 | 40 | 58 | 3 | 10 | 51 | 0 | 2 |
| ja | 17 | 6 | 3 | 5 | 0 | 0 | 3 | 0 | 0 |
| ko | 5 | 3 | 1 | 0 | 0 | 0 | 1 | 0 | 0 |
| zh | 13 | 9 | 0 | 3 | 0 | 0 | 1 | 0 | 0 |
| es | 83 | 31 | 5 | 29 | 1 | 2 | 15 | 0 | 0 |
| pt | 110 | 27 | 12 | 26 | 2 | 3 | 36 | 2 | 2 |
| fr | 64 | 17 | 3 | 27 | 5 | 2 | 8 | 2 | 0 |
| id | 89 | 40 | 10 | 21 | 3 | 1 | 13 | 0 | 1 |
| tr | 81 | 12 | 15 | 20 | 4 | 2 | 27 | 1 | 0 |
| ar | 51 | 25 | 3 | 16 | 0 | 1 | 6 | 0 | 0 |
| other | 185 | 92 | 23 | 29 | 2 | 8 | 23 | 7 | 1 |
| **Итого** | **1015** | **399** | **116** | **239** | **22** | **32** | **188** | **13** | **6** |

## Русские источники (locale ru: 31 не-broken; 15 OK в каталоге, MANGACHAN восстановился на повторе; 4 adult)
| Источник | Popular | Поиск «магия»/«любовь» | Детали → главы → страницы | Вердикт |
|---|---|---|---|---|
| **SEIMANGA** (SeiManga) | 50, 713–812 мс | 3 / 50 | 133 гл., 138 стр., первая стр. `sei.one-way.work` | **Работает полностью** (все операции OK) |
| MANGABUFF | 60, 336–353 мс | 18 / 25 | 185 гл., 5 стр. | Работает полностью |
| READMANGA_RU | 50, 584–707 мс | 39 / 50 | 522 гл., страницы: CDN `a.zazaza.me` → 404 с хоста | Каталог/поиск/детали OK; картинки проверить на устройстве |
| REMANGA | 20, 512–579 мс | 20 / 20 | 5 гл., 15 стр. | Работает полностью |
| SELFMANGA | 50, 550 мс | 3 / 25 | 9 гл. | Работает; периодически connect timeout под параллельной нагрузкой |
| MANGACHAN | 20, 670–729 мс | 26–40 при повторе | 374 гл.; страницы 502 | Работает нестабильно: сайт отдаёт 502 на часть запросов |
| ZENMANGA (InkStory) | 30, 403–471 мс | 30 / 30 | 404 гл., 4 стр. | Работает полностью |
| XCOMIC_RU | 36, 110–407 мс | 13 / 36 | 15 гл., 55 стр. | Работает полностью |
| TOMILOLIB | 24, 239–4478 мс | 16 / 24 | 323 гл., 5 стр. | Работает полностью (иногда медленно) |
| WAMANGA | 20, 210–4306 мс | 18 / 20 | 297 гл., 3 стр. | Работает полностью (иногда медленно) |
| DESUME | 24, 634–824 мс | 9 / 20 | 288 гл., 6 стр. | Работает (встречается взрослый контент в выдаче) |
| MANGABALL_RU | 24, 690–1990 мс | 2 / 4 | 0 глав у первого тайтла | Слабый: списки/поиск OK, детали без глав |
| COMX / SENKURO | 10 / 10 | 4xx / OK | детали падают | Только каталог (и поиск у SENKURO) |
| MANGAPLUSPARSER_RU / TWOKINDS_RU | 2 / 1 | 1 / 0 | — | Крошечные каталоги |
| HENCHAN [18+] | ParseException (нет root) | 27 / 40 | — | Частично: поиск работает, популярное — нет |

**Не работают (не включать):** MANGALIB (популярное/latest — 403 `api.cdnlibs.org`; поиск «магия» при повторе вернул 60 — проверить на устройстве), MINTMANGA 404, USAGI 404, ALLHENTAI 404, ACOMICS — пустой список, YAOILIB 403, YAOICHAN 502, MANGAZAVR TLS, NUDEMOON DNS, MANGA_WTF SSL hostname, WEEBDEX_RU DNS, NOVELCOOL_RU / MANGAONELOVE / MANGAMAMMY — таймауты. Помечены библиотекой broken: BEST_MANGA, HENTAILIB, NINEMANGA_RU.

## Глобальные и 18+ источники (проверенные)
- **EN/global OK:** DANKE 656, FLAMECOMICS 155, DYNASTYSCANS 120, ROLIASCAN 116, MANGAPLUSPARSER_EN 100, MANGAHERE 70, MANGADOTNET 56, MANGAPILL 50, MANGAGO 48, HMANGABAT 24 (поиск 403), ASURASCANS 20 (поиск OK), TOONILY 18. Пустой locale (→ `other`): COMICK_FUN 50 (поиск требует WebView — на устройстве должен работать), XBATCAT 20, MANGAPARK 10 (в выдаче adult-тайтлы).
- **MANGADEX:** `PARSER_ERROR` (JSONException — `api.mangadex.org` с этого хоста вернул не-JSON; в раннем пробе был OK, 20 тайтлов). В проверенные дефолты не включён — проверить на устройстве.
- **Не работают:** MANGAFIRE_* (403), MANGAHUB (403), ASURASCANS_US/GG (404), MANGAKAKALOT (404), MANGAREADERTO (таймаут).
- **18+ OK:** MANGA18 120, HACHIRUMI 110, PORNCOMIC18 62, HENTAI3ZCC 62, HENTAI20 30, MANGA_DISTRICT 30, HENTAINEXUS 30 (en); NHENTAI 25, HENTAIFOX 20, HENTAI3 25, EXHENTAI 25 (locale пусто → other); HANMAN18 62 (zh); MIHENTAI 44, LIANSCANS 40, YURILAB 30, KANZENIN 27 (id); HENTAITOKYO 26 (pt). **Проверенных русских 18+ нет.**

## Почему возникало «981 sources with errors»
1. «Включить все» включало все 1015 не-broken (780 обычных + 235 18+), а непустой список отдают только **399** (307 обычных + 92 18+); 116 отвечают пусто, **500 падают** (239 4xx, 188 сеть/DNS/TLS, 32 таймаута, 22 5xx, 13 парсинг, 6 WebView/браузер).
2. `SearchCoordinator` опрашивает все включённые источники с параллелизмом 4 и бюджетом 45 с: при сотнях источников непроверенные получают статус «лимит времени поиска» и тоже считаются ошибками → суммарно ~981.
3. Старые дефолты (10 источников) были англоцентричны: 7 из 10 — английские/мультиязычные, из русских только MangaBuff, MangaChan, SelfManga; Seimanga, Remanga, ReadManga отсутствовали.

## Что изменено в `SourceRepository.kt` (языковой выбор + проверенные дефолты)
- Чистые помощники: `SourceDto.languageCode()`, `languageCodeOf(locale)`, `languageLabel(code)`, `SELECTABLE_LANGUAGES` = `[ru, en, ja, ko, zh, es, pt, fr, id, tr, ar, other]`, `LANGUAGE_OTHER`, `normalizeLanguageFilter(raw)`.
- `languageFilter: MutableStateFlow<String?>` (null = все языки; `"ru"`, `"en"`, …, `"other"`), ключ `KEY_LANGUAGE_FILTER = "source_language_filter"`, `setLanguageFilter(code)` (нормализует `"all"`/пусто → null, `"ru-RU"` → `"ru"`, неизвестное → `"other"`).
- `enableAll()` — без фильтра прежнее поведение; с фильтром включает только источники выбранного языка (18+ — только при `adultEnabled`).
- `enableLanguage(code)` — ставит фильтр, включает все подходящие источники языка и закрепляет проверенные дефолты языка (для `ru` — `DEFAULT_RU_SOURCE_IDS`; для `en` — MANGAPILL, FLAMECOMICS, TOONILY, HMANGABAT, ASURASCANS, MANGAPLUSPARSER_EN; для `other` — COMICK_FUN, XBATCAT).
- `ensureAdultDefaults()`: без фильтра — прежний `DEFAULT_ADULT_IDS` (NHENTAI, HENTAIFOX, HENTAI3, MANGA18, MANGA_DISTRICT, EXHENTAI); с фильтром — только 18+ дефолты этого языка из `DEFAULT_ADULT_IDS_BY_LANGUAGE` (`en`: MANGA18, MANGA_DISTRICT, PORNCOMIC18, HENTAI20, HENTAINEXUS, HENTAI3ZCC; `other`: NHENTAI, HENTAIFOX, HENTAI3, EXHENTAI; `zh`: HANMAN18; `id`: MIHENTAI, LIANSCANS, YURILAB, KANZENIN; `pt`: HENTAITOKYO; `ru`: пусто).
- `curatedDefaults` (первые 12, RU-first): **DEFAULT_RU_SOURCE_IDS** = SEIMANGA, MANGABUFF, READMANGA_RU, REMANGA, SELFMANGA, MANGACHAN, ZENMANGA, XCOMIC_RU, TOMILOLIB, WAMANGA (10) + **MANGAPILL, FLAMECOMICS** (2 из `DEFAULT_SOURCE_IDS` = MANGAPILL, FLAMECOMICS, COMICK_FUN, TOONILY, XBATCAT, HMANGABAT, ASURASCANS, MANGAPLUSPARSER_EN, MANGAHERE, MANGADOTNET). Пины (6): SEIMANGA, MANGABUFF, READMANGA_RU, REMANGA, MANGAPILL, FLAMECOMICS.
- Миграция `KEY_DEFAULTS_VERSION = 2`: один раз пересевает дефолты, только если `enabled` пуст или состоит исключительно из старых дефолтных id (`OLD_DEFAULT_SOURCE_IDS`); ручной выбор и состояние «включено всё» не трогаются.
- Рекомендация для `SearchCoordinator`/UI (вне этого файла): ограничивать веер источников (12–20), авто-отключать/пропускать падающие по health, не запускать «Включить все» без языкового фильтра.

## API для интеграции в UI
`vm.sources.languageFilter` (или `SourceRepository.languageFilter`), `setLanguageFilter(code)`, `enableLanguage(code)`, `enableAll()`, `SELECTABLE_LANGUAGES`, `languageLabel(code)`, `SourceDto.languageCode()`. Все прежние поля/методы (`state`, `enabledVisible`, `pinnedVisible`, `visibleSources`, `isAdultSource`, `KEY_*`, `enableAll()`, `disableAll()` и т.д.) сохранены.

## Ограничения и оговорки
- Host JVM ≠ устройство: JS-парсеры (WESTMANGA, LEITORDEMANGA, TEMPLESCAN, COMIX) и поиск COMICK_FUN на хосте `HOST_INCONCLUSIVE`, на устройстве WebView реализован; Bitmap-redraw страниц на хосте не проверялся; Cloudflare/браузер (MANGALIVRE, GOCTRUYENTRANHVUI, HENCHAN popular) не поддержаны и в бридже.
- Сеть аудита: 403/404/TLS/DNS зависят от региона/провайдера (MangaDex, cdnlibs/MangaLib, CDN Grouple); 502/таймауты у MangaChan/SelfManga плавают между прогонами.
- В полном прогоне — один популярный sort на источник; упавшие в popular могут работать в поиске (HENCHAN, отчасти MANGALIB).
- Бридж-код (`KotatsuSourcesFacade`, `AndroidLoaderContext`, `Mapping`, cookie jar, WebView) не менялся: явных низкорисковых багов, ломающих рабочие источники, не найдено.

## Запуск харнесса
```
gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.SourceAuditTest.auditAllSources"      # ~3.5 мин, перезаписывает results/summary
gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.SourceAuditTest.auditRussianDeepCheck" # ~1 мин, russianDeepCheck
gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.SourceAuditTest.auditSpotCheck"       # точечный retest по scripts/source-audit-spot.txt
gradlew :parsers-bridge:testDebugUnitTest --tests "com.mangalume.reader.sources.SourceAuditTest.auditInventory"       # мгновенно, без сети
```
