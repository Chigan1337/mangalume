# MangaLume 0.7.0

Обновление **ИИ-поиска**: переработаны план и промпты (ИИ вспоминает больше реальных произведений и сюжетных ключей), добавлены стемминг русских слов и явные префиксные запросы FTS в Rust-ядре, подняты лимиты пула и каталога, а описания тайтлов теперь **лениво догружаются** перед финальным ранжированием — ИИ судит по сюжету, а не только по названию и тегам. На запрос «манга про исекай с огнестрельным оружием» приложение находит **48 тайтлов** (в 0.6.0 — 17) с GATE на первом месте. Также добавлены проверенные русские источники **YAOICHAN** и **HENCHAN** (18+, live-поиск), стартовый набор источников обновлён до **v5**, а в мосте исправлены `Referer` для Grouple-сайтов и очистка устаревшего `?mtr=1`: AllHentai, MintManga и Usagi теперь отдают списки, поиск, детали и главы, но страницы пока не читаются, поэтому в проверенные они не добавлены.

## Что нового

### ИИ-поиск: план и промпты (стадии A и C)

- **Стадия A** (`AiPrompt.kt`, `AiIntent.kt`): план просит **8–12 реально существующих произведений** в `titleCandidates` (упорядочены по релевантности, канонические и менее известные названия). Обязательный пример на «исекай + огнестрельное оружие»: «Врата: Там бьёт дальнобойная артиллерия» ↔ `GATE` / `Gate: Jieitai Kanochi nite, Kaku Tatakaeri` / «Врата: Там бьются наши воины»; прежний пример «Конец света для гарема» / World's End Harem + «Рай наоборот» / Parallel Paradise сохранён.
- `altTitles` — до **5** названий на разных языках (RU + EN/ромадзи); `queries` — **3–5** фраз, смешивающих сюжетные описания и комбинации «жанр + устройство/антураж» в именительном падеже («исекай огнестрельное оружие», «попаданец армия оружие», «guns military isekai»); `plotKeywords` — **4–8** существительных/синонимов/EN-слов («огнестрельное оружие», «автомат», «пистолет», «армия», «военные», «перестрелка», «guns», «military»); `includeTags` — **0–4**, только поддерживающие. Правила `excludeTags` и 18+ не изменились.
- **Стадия C**: `MAX_PICKS` **20 → 40** — ИИ выбирает **все** реально подходящие кандидаты (до 40, лучшие первыми), отклоняет чисто теговые совпадения с неправильной завязкой; `reason` объясняет связь с сюжетом (≤ 110 символов); `MAX_EXTRA_QUERIES` **2 → 3**; `webSummary` называет конкретные произведения.
- **Капы и парсер**: `MAX_TITLE_CANDIDATES` **8 → 12**, `MAX_TITLE_ALT` **4 → 5**, `MAX_QUERIES` **3 → 5**, `MAX_PLOT_KEYWORDS` **5 → 8**, `MAX_TITLE_CANDIDATE_CHARS` **120 → 140**; `MAX_CATALOG_TERMS = 14`, `MAX_CATALOG_TOKENS = 6`, `MAX_STEM_TERMS = 6`, `MAX_STEM_TOKENS_PER_TERM = 6`. Ключ кэша планов `planCacheKey` поднят `v2|` → **`v3|`**: старые планы инвалидированы, первый запрос после обновления строит новый план.
- **Стемминг** (чистые помощники в `AiIntentParser`):
  - `russianStemToken(token)` — для кириллических токенов от 4 символов, 49 окончаний (самые длинные первыми), основа ≥ 3 символов; латиница и цифры не меняются. Примеры: «огнестрельным/огнестрельное/огнестрельного» → «огнестрельн», «оружием/оружие/оружия» → «оруж», «мужчины» → «мужчин», «мире» → «мир», «армия» → «арм».
  - `stemmedSearchTerms(plan, rawQuery)` — до 6 стем-терминов через пробел: «исекай с огнестрельным оружием» → «исекай огнестрельн оруж».
  - `catalogSearchTerms` теперь включает `plotKeywords` (лимит 14).

### Rust FTS: явные префиксные запросы

- В `rust/src/store.rs` добавлен `parse_starred_fts_query(query)`: токены, оканчивающиеся на `*` (длина ≥ 3 символов), превращаются в FTS5-термины-префиксы (`"огнестрельн"* "оруж"*` находит «огнестрельное оружие» и «огнестрельным оружием»), остальные токены остаются точными фразами. Префиксный запрос выполняется **до** обычного точного FTS.
- Обычный поиск без `*` сохраняет прежнее поведение: точный FTS + LIKE-fallback (существующие LIKE/partial-token тесты не изменены).
- Новые тесты (+2): `parse_starred_fts_query_builds_prefix_terms`, `catalog_search_matches_stemmed_prefix_plot_words`. Всего тестов Rust **96 → 98** (lib 23 → 25). Android-библиотека `.so` пересобрана для `arm64-v8a` и `x86_64`.

### ИИ-поиск: лимиты, пул и каталог

- **Лимиты** (`AiSearchController.kt`, `AiRanking.kt`): `MAX_LOCAL_RESULTS` **24 → 48**, `MAX_LLM_LOCAL` **26 → 48**, `MAX_LLM_WEB` **12 → 16**, `MAX_WEB_ONLY` **6 → 8**; `AI_TITLE_LLM_ENSURE` **12 → 20**, `AI_TITLE_MAX_CANDIDATES` **6 → 10**, `AI_TITLE_MAX_NAMES` **12 → 20**, `AI_TITLE_MAX_MATCH_NAMES` **24 → 40**, `AI_TITLE_LIVE_NAMES` **3 → 4**, `AI_TITLE_LIVE_SOURCES` **6 → 8**, `CATALOG_TITLE_LIMIT` **30 → 40**, `CATALOG_PAGE_LIMIT` **60 → 80**, `CATALOG_BROWSE_LIMIT` **60 → 80**; `AI_LIVE_SOURCES` **8 → 12**, `AI_LIVE_BUDGET_MS` **7 с → 8,5 с** (4,5 с на источник и параллельность 8 сохранены), `AI_TITLE_LIVE_BUDGET_MS` **5 с → 6 с** (3,5 с на вызов сохранено); `AI_RATINGS_LIMIT` **40 → 48**; новые `AI_SEMANTIC_TERMS_MAX = 14`, `AI_STEMMED_TERMS_MAX = 6`, `AI_PLOT_STEM_TOKENS_MAX = 6`.
- **Бюджет LLM**: `PLAN_MAX_TOKENS` **8000 → 10 000**, `PLAN_TIMEOUT_MS` **30 → 40 с**, `RANKING_MAX_TOKENS` **6500 → 9000**, `RANKING_TIMEOUT_MS` **20 → 30 с**.
- **Этап каталога** (`runCatalogStage`):
  - проход 1 — FTS по названиям кандидатов (10 кандидатов / 20 имён, лимит 40);
  - проход 2 — FTS по `plotKeywords + catalogSearchTerms` (≤ 14 терминов, лимит 80);
  - проход 2b — звёздчатые стемы: `stemmedSearchTerms`, каждому токену добавляется `*` (`starredStems`: «огнестрельн* оруж*», лимит 80), плюс отдельные стемы `plotKeywords` (≤ 6, лимит 80);
  - проход 3 — обзор по тегам теперь выполняется **всегда**, когда `includeTags` не пуст (раньше — только если набрано < 6): обзор с объединёнными топ-3 тегами + по одному обзору на каждый топ-тег (`tagMode any`, `excludeTags`, `sort=rating`, если сортировка плана — релевантность, лимит 80, происхождение `CATALOG`).
  - FTS-проходы по-прежнему используют только `excludeTags` и релевантность: `includeTags` никогда не отсекают FTS жёстко.

### Ленивое обогащение описаний

- **Проблема**: в каталоге описания были только у **3 из 26 440** тайтлов, поэтому ИИ-ранжирование и синтез видели в основном названия и теги.
- После сбора пула (каталог + резолв названий в каталоге/live) в контроллере параллельно с live-разветвлением и веб-этапом запускается `async`-обогащение:
  - предварительное ранжирование — `AiRanking.rankLocalTitles`;
  - выбор целей — новый `AiRanking.selectDescriptionEnrichmentTargets`: сначала до `ENRICH_MAX_AI_TITLES = 20` тайтлов `AI_TITLE`, всего до `ENRICH_MAX_TARGETS = 40`, только с пустым описанием или короче `ENRICH_MIN_DESCRIPTION_CHARS = 20`, видимые и с известным `sourceId`;
  - `fetchTitleDetails`: `Semaphore(6)`, на вызов `withTimeoutOrNull(2_800ms) { withContext(IO) { facade.details(sourceId, title) } }`, общий лимит `withTimeoutOrNull(5_000ms)`; задачи запускаются в `scope` контроллера и отменяются в `finally`; ошибки тихие, без штрафов здоровью источников; проверяется `isCurrent`.
- **Слияние**: чистая функция `mergeEnrichedTitle(base, details)` (`AiWebSearch.kt`) сохраняет идентичность (`key`, `sourceId`, `sourceName`, `url`, `publicUrl`) и берёт более богатые `description`, `tags`, `rating`, `altTitles`, `authors`, `state` и контентные поля, если в базе их нет. Записи пула заменяются, выполняется best-effort сохранение `core.catalogIndex(enriched, preserveEnriched = true)` (только видимые тайтлы), предварительные результаты публикуются заново, а финальное ранжирование идёт уже по обогащённому пулу. Для `mergeEnrichedTitle` добавлены unit-тесты.

### Финальная сборка, короткие названия и веб-этап

- `AiRanking.assembleFinalResults`: при валидных выборах LLM сначала идут `picks` (локальные ≤ 48, веб ≤ 8), затем оставшиеся локальные кандидаты с `hasSemanticMatch || origin == AI_TITLE` (чисто теговые исключены) до 48 с причиной `local.reason`, затем оставшиеся веб-упоминания `AI_TITLE` до 8 (дедуп по `id` + нормализованному названию). Fallback при пустых `picks` не изменился.
- **Матчер коротких названий**: позиционное правило для одного слова — слово длиной ≥ 4 символов должно совпадать с **самым первым** словом названия из ≥ 3 слов (стоп-слова учитываются). Так `Gate` находит «GATE: Where the JSDF Fought», «GATE - Jieitai Kanochi nite, Kaku Tatakaeri», «Gate 0: Jieitai...», но отклоняет «Steins;Gate 0», «The New Gate», «Врата Штейна», «Gatekeeper»; «Врата» находит «Врата: Там бьются наши воины».
- То же позиционное правило применяется в `AiRanking.matchTitleCandidates` (уровень вложенности `62 + 16c`) и `titlesLikelySame`. `candidateSearchNames` по умолчанию 10/20, `candidateMatchNames` — 10/40, `liveResolutionNames` учитывает `maxNames` (4-й кандидат).
- **Веб-этап**: ищутся топ-3 кандидата по названию (AniList — 3 вызова по названиям + тематический тег-запрос, всего до 4; Shikimori — до 3); Jikan, Википедия, Bing и DuckDuckGo без изменений; таймауты 6,8 с на вызов / 9,5 с общий сохранены.
- **Веса ранжирования** не менялись с 0.6.0: точное название `90 + 10c`, вложенность `62 + 16c`, Jaccard `42 + 12c`, `titleHints` 24–40, сюжетная фраза в названии 44/38, в описании 24, покрытие токенов `22 * …`, порог семантики +28, теги ≤ 8, `AI_TITLE` +8, рейтинг ≤ 2.

### UI ИИ-экрана

- Чип-пример «Исекай с огнестрелом» (был «Исекай с оружием») подставляет «манга про исекай с огнестрельным оружием»; список fallback-подсказок обновлён аналогично. Остальной UI ИИ-экрана из 0.6.0 не менялся.

### Новые проверенные источники и фикс Grouple

Первичная host-bridge проба `RussianSourcesProbeTest.probeCandidates`: 16 непроверенных RU-парсеров, бандл парсеров `df7873874d`, длительность 3 мин 13 с. До фикса: **1 WORKS + 2 PARTIAL + 13 FAILED**.

**Находка скаута (Grouple Referer + legacy `mtr`)** — подробности в `docs/NEW_SOURCES_v0.7.0.md`: сайты Grouple (AllHentai `20.allhen.online`, MintManga `2.mintmanga.one` / `mintmanga.live` / `mintmanga.com`, Usagi `web.usagi.one`, `3.readmanga.ru`) отвечают **404** без `Referer: https://<host>/` (та же причина, что у LibSocial: `MintMangaParser` добавляет referer в собственных заголовках, но общий OkHttp никогда не ставил парсер интерсептором). Новый движок также отвергает устаревший читательский параметр `?mtr=1` с 404, тогда как тот же URL без `mtr` отдаёт 200 (HTML нового движка с `window.__PAGE_DATA__`).

- **Фикс в мосте** (`parsers-bridge/.../RuSourceOverrides.kt`): `refererInterceptor()` теперь добавляет same-origin `Referer: https://<host>/` и для Grouple-хостов (помощники `groupleRefererFor(host)` / `refererForHost(host)`; для cdnlibs сохранён `https://mangalib.org/`); добавлены `cleanGroupleUrl(url)` и `groupleReaderQueryInterceptor()`, подключённые в `KotatsuSourcesFacade.buildMangaLumeHttpClient` (и в `RussianSourcesProbeTest`). `cleanGroupleUrl` удаляет только `mtr` и только на Grouple-хостах, остальные параметры и не-Grouple URL не трогает.
- **Повторная проба** (`RU_PROBE_IDS=ALLHENTAI,MINTMANGA,USAGI`) после фикса: все три — **PARTIAL(popular+details+chapters, pages_fail)**, поэтому **никто из них не добавлен в проверенные** (остаются unverified/disabled):
  - `ALLHENTAI` (18+ RU): popular 50, latest 50, search 24, `filterOptions` 32 тега, details OK (147 глав), pages → 404 на `/macheha_i_ee_podrugi___/vol1/2`;
  - `MINTMANGA`: popular 50, latest 50, search 8, 36 тегов, details OK (34 главы), pages → HTTP 200, но `ParseException: Pages list not found at /mir_bojii/vol1/2` — bundled-парсер не умеет читать новый движок `window.__PAGE_DATA__`;
  - `USAGI`: popular 50, latest 50, search 39, 42 тега, details OK (522 главы), pages → 404.
- **Причина** отказа в верификации — нечитаемые страницы глав; для upstream нужны парсинг читалки нового движка и актуальные URL глав AllHentai/Usagi.
- **HENTAILIB** остаётся **UNVERIFIED**: главы/списки отвечают (136 глав), но эндпоинт глав `/chapter?...` мёртв для Site-Id 4 (404), главы отдают `branches:[{id,branch_id:null}]`; мостом не чинится, нужен новый endpoint в upstream.

| ID | Название / аудитория | Вердикт | Результат пробы |
|---|---|---|---|
| `YAOICHAN` | Яой-тян · ru · non-adult (BL/yaoi) | **WORKS** | popular 20, latest 20, search 9, `filterOptions` 28 тегов, details OK (1 глава), pages 23 OK — исправлено по сравнению с v0.4.0, где было 0 глав |
| `HENTAILIB` | HentaiLib · adult · `isBroken=true`, `v1.hentailib.org` | **PARTIAL** | popular 60, latest 60, search 29, details 136 глав OK; pages → 404 на `https://api.cdnlibs.org/api/manga/{slug}/chapter?number=2&volume=1` (Site-Id 4), `/api/manga/{slug}/chapters?...` → 200 (эндпоинт глав мёртв для Site-Id 4, ветки `branches` JSON); остаётся **UNVERIFIED** |
| `HENCHAN` | Хентай-тян · adult · ru, `x17.h-chan.me` | **PARTIAL(search)** | search 27 OK (2,9 с), details OK, pages 31 OK (host `mimg4.imgschan.xyz`); popular/latest/`filterOptions` падают: `/mostviews` и `/manga/newest` возвращают 22-байтное тело `technical maintenance.` → `ParseException` (root not found). Только live-поиск |
| `NUDEMOON` | Nude-Moon · adult | FAILED | UnknownHost `b.nude-moon.fun` + AuthRequired |
| `MANGAZAVR` | Mangazavr · adult | FAILED | SSLHandshake |
| `ALLHENTAI` | AllHentai · 18+ RU | **PARTIAL** (после фикса) | до фикса 404; после Referer/`mtr`-фикса: popular 50, latest 50, search 24, 32 тега, details OK (147 глав), pages → 404 (`/macheha_i_ee_podrugi___/vol1/2`) → не верифицирован |
| `MANGAMAMMY` | MangaMammy | FAILED | SocketTimeout |
| `MANGAONELOVE` | MangaOneLove | FAILED | SocketTimeout |
| `MANGA_WTF` | MangaWtf | FAILED | SSL hostname mismatch `api.manga.wtf` |
| `MINTMANGA` | MintManga · ru (сайт «для взрослых») | **PARTIAL** (после фикса) | до фикса 404 `2.mintmanga.one`; после фикса: 50/50/8/36 тегов, details OK (34 главы), pages HTTP 200, но `ParseException: Pages list not found at /mir_bojii/vol1/2` (новый движок `window.__PAGE_DATA__`) → не верифицирован |
| `WEEBDEX_RU` | WeebDex (Русский) | FAILED | UnknownHost `api.weebdex.org` |
| `NOVELCOOL_RU` | NovelCool (Russian) | FAILED | UnknownHost `api.novelcool.com` |
| `USAGI` | Usagi · ru | **PARTIAL** (после фикса) | до фикса 404 `web.usagi.one`; после фикса: 50/50/39/42 тега, details OK (522 главы), pages → 404 → не верифицирован |
| `ACOMICS` | AComics | FAILED | пустые списки |
| `NINEMANGA_RU` | NineManga Русский | FAILED | UnknownHost `ru.niadd.com` |
| `BEST_MANGA` | BestManga | FAILED | сломанный SSL; в библиотеке был `isBroken=true` |

Итог после фикса и повторной пробы: **1 WORKS + 5 PARTIAL + 10 FAILED**; в проверенные добавлены только YAOICHAN (RU non-adult) и HENCHAN (adult, live-search).

- **Интеграция**: `VerifiedSources` — `OK_COUNT` **402 → 404**, `OK_NON_ADULT_COUNT` **310 → 311**, `OK_ADULT_COUNT` **92 → 93**, `OK_RU_COUNT` **18 → 19**, новый `V07_RU_ADDED = 2`. `YAOICHAN` добавлен в `OK_SOURCE_IDS` и `OK_RU_SOURCE_IDS` и включён в стартовый набор; `HENCHAN` — в `OK_SOURCE_IDS` и `OK_ADULT_SOURCE_IDS` (не в `OK_RU_SOURCE_IDS`, чтобы не попасть в не-18+ наборы). `HENTAILIB`, `ALLHENTAI`, `MINTMANGA` и `USAGI` не добавлены и остаются непроверенными.
- **Скаут-отчёт** (`docs/NEW_SOURCES_v0.7.0.md`): upstream `Kotatsu-Redo/kotatsu-parsers-redo` HEAD `df7873874d` = наш jar, более новых RU/NSFW-парсеров нет; HENCHAN — старый движок списков на обслуживании (`technical maintenance.`); новые живые сайты без парсеров — `z.hentaichan.skin` (новый движок Хентай-тян, несовместим с `ChanParser`), YaoiPoisk.net и hentai-manga.ru; в `OK_ADULT_SOURCE_IDS` — 92 проверенных adult в резерве (до добавления HENCHAN).
- **Инвентарь**: в библиотеке по-прежнему **34** RU-парсера, из них **3** `isBroken=true` (BEST_MANGA, HENTAILIB, NINEMANGA_RU), не-сломанных — 31; проверенных RU — **20** (19 non-adult в `OK_RU_SOURCE_IDS` + HENCHAN adult в `OK_ADULT_SOURCE_IDS`). В UI при включённом 18+ это «Русский: 20 из 31 · проверенных 20», при выключенном — 19 из 31.
- **`SourceRepository`**: `DEFAULTS_VERSION` **4 → 5**, `MAX_DEFAULT_ENABLED` **20 → 21**. Детектор нетронутого набора теперь также принимает курируемый набор v0.4.0–v0.6.0 (v2 ids + YAOILIB): такие пользователи один раз пересеиваются на 21 источник, включая YAOICHAN; ручные выборы не трогаются. `DEFAULT_ADULT_IDS = [HENCHAN, NHENTAI, HENTAIFOX, HENTAI3, MANGA18, MANGA_DISTRICT, EXHENTAI]` (7, HENCHAN первый → закреплён). `DEFAULT_ADULT_IDS_BY_LANGUAGE["ru"] = ["HENCHAN"]` (было пусто): при включении 18+ с русским фильтром HENCHAN добавляется и закрепляется.
- **`CatalogIndexer`**: `YAOICHAN` — профиль popular 12 / newest 4 / tagPages 8 / tagBudget 32; профиль `HENCHAN` не менялся (1/1/2/4 — списки недоступны, индексатор его не обходит).
- **Тесты источников и моста**: обновлены `SourceHealthStoreTest` (404/311/93/19), `VerifiedSourcesRuTest` (+`v07RussianAdditionsAreVerifiedForTheirAudience`, формула счётчиков + `V07_RU_ADDED`), `SourceLanguageTest` (adult-дефолты 7, ru = `[HENCHAN]`, покрытие en + other + ru), `SourceRepositorySelectionTest` (фейковый каталог + YAOICHAN/HENCHAN, 17 курируемых в фейковом каталоге, версия 5, adult-списки с HENCHAN, новый `untouchedV4CuratedSetIsUpgradedToV5AddingYaoiChan`, тест ru adult-дефолтов). В мосте `RuSourceOverridesTest` теперь **5** тестов (+`refererOverrideCoversCdnlibsAndGroupleHosts`, +`cleanGroupleUrlDropsLegacyMtrParamOnGroupleHostsOnly`); быстрый набор моста — **34** теста (SearchPaging 9, FilterTagMapping 5, FilterOptionsCache 6, WebViewCookieSync 9, RuSourceOverrides 5), все зелёные.

## Проверено на эмуляторе Android 16

Release 0.7.0 (versionCode 8) установлен поверх 0.6.0 с сохранением данных.

- **Сценарий пользователя**: чип «Исекай с огнестрелом» подставил «манга про исекай с огнестрельным оружием». Свежий план **v3** (~18–25 с, `high` reasoning, 11 кандидатов): «ИИ вспомнил похожие произведения» — #1 **«Врата: Там бьёт дальнобойная артиллерия» (GATE)** (уверенность 0.98; альт. `GATE` / `Gate: Jieitai Kanochi nite, Kaku Tatakaeri` / «Врата: Там бьются наши воины»), «Оружейный отяку перерождается в мире магии (Gun-Ota...)», «Арифурэта: Сильнейший ремесленник в мире», «Лучший в мире убийца перерождается в другом мире как...»; теги Исекай / Экшен / Военное / Фэнтези; фразы «исекай огнестрельное оружие», «попаданец современное оружие фэнтези», «военный исекай автомат», «isekai firearms», «guns fantasy world»; сюжетные ключи «огнестрельное оружие», «пистолет», «автомат», «армия», «военные»; пояснение: «Ищу исекаи, где герой попадает в другой мир и использует современное огнестрельное оружие, армию или военную технику.»
- **Источники и веб в прогоне**: **14 совпадений** (8 источников в запросе / 12 попыток); веб — «Википедия, DuckDuckGo · найдено 6 упоминаний» (AniList/Shikimori на медленной сети эмулятора могут отваливаться по таймауту; host-JVM проба веб-этапа: 5,9 с, провайдеры OK [AniList, Shikimori, Википедия, Bing], 32 упоминания).
- **Результат**: **«Найдено 48 тайтлов»** (в 0.6.0 на тот же запрос — 17), подзаголовок «подбор по сюжету · онлайн-источники: 14 · сеть: Википедия, DuckDuckGo». В топе — несколько изданий GATE на разных источниках (Манга-тян «Врата: там бьются наши воины», XComic `GATE: Where the JSDF Fought`, Desu, SeiManga, InkStory, MangaBuff) с метками «Почему подходит · подбор ИИ» + «Точное совпадение с описанием» и сюжетными причинами («Солдаты сил самообороны через врата попадают в фэнтези-мир и воюют современным оружием…», «Японские военные с огнестрельным оружием и бронетехникой действуют в ином мире», «Исекай про врата, откуда выходит армия с современным стрелковым вооружением»). Далее: Arifureta (XComic, ReadManga), «Стать сильнейшим благодаря обычной профессии», «The World's Finest Assassin…», «The Saga of Tanya the Evil» (Manga Ball, XComic), «Военная хроника маленькой девочки», «Вызов для Японии» (Desu) — всё по теме. Лимит списка — 48; дубли — это издания на разных источниках (существующее поведение приложения).
- **Регрессия**: живая проба плана для «Манга про то как в мире почти не осталось мужчин» с новым промптом — 9 кандидатов, включая «Конец света для гарема» #1, «Рай наоборот» и др.; валидный JSON.
- **Источники в UI**: после обновления заголовок «21 источник · закреплено 6»; в настройках «Установлена версия 0.7.0», «Включено источников 21 из 780», «Скрыто: 235 источников 18+ не показываются». Включение 18+ с подтверждением → включено **22 из 1015**, закреплено **7** (HENCHAN автоматически добавлен для русского фильтра); экран источников: «22 включено · Русский: 20 из 31 · проверенных 20», карточка «Хентай-тян» — `HENCHAN · RU · Хентай · 18+ · Проверен` (закреплён). Выключение 18+ обратно → «Контент 18+ скрыт», снова 21 из 780.
- **Скриншоты** (в `docs/screenshots/`): `44-v70-ai-plan.png` (карточка плана: GATE #1, фразы, 14 live-совпадений), `45-v70-ai-results.png` («Найдено 48 тайтлов», карточки GATE с «подбор ИИ»), `46-v70-results-more.png` (Arifureta, Tanya, «Вызов для Японии»), `47-v70-sources-ru.png` (источники: «Хентай-тян» 18+ проверен в русском списке), `48-v70-ai-final-plan.png` (итоговая карточка плана с пояснением и веб-сводкой).

## Тесты

- **231 app unit-тест** (0 ошибок; +18 к v0.6.0): `AiIntentTest` 26, `AiPromptTest` 6, `AiRankingTest` 23, `AiWebSearchTest` 21, `AiConfigTest` 9, `AiSearchDisplayTest` 8 + существующие.
- **98 тестов Rust** (96 + 2 новых FTS-префиксных; lib 23 → 25).
- **34 быстрых теста моста** (было 32; мост изменён — Grouple Referer + `mtr`-фикс): `SearchPagingTest` 9, `FilterTagMappingTest` 5, `FilterOptionsCacheTest` 6, `WebViewCookieSyncTest` 9, `RuSourceOverridesTest` 5 (+`refererOverrideCoversCdnlibsAndGroupleHosts`, +`cleanGroupleUrlDropsLegacyMtrParamOnGroupleHostsOnly`) — все зелёные.

## Установка

1. Скачайте `MangaLume-0.7.0-release.apk` из ассетов релиза на GitHub: https://github.com/Chigan1337/mangalume/releases/tag/v0.7.0 (или обновитесь из приложения: «Настройки → Обновления → Проверить обновления»). Зеркало: https://gofile.io/d/upUk4RCc.
2. Установите APK поверх 0.6.0 (Android 16) — данные и каталог сохраняются; также работает обновление через встроенный апдейтер. **Первый ИИ-поиск после обновления пересобирает план** (кэш v3), при `high` reasoning это ~20–40 с; последующие запросы с кэшированным планом быстрее.
3. Размер: 19.61 МБ (20 560 951 байт). SHA-256: `0F438E95AAEE05420B4ED7924E110FBE5F88959CB0CCDF0B53943602F1388614`. MD5: `7729de07b2f7ff694c71b5a4f7ae474f`.
4. Release (versionCode 8) подписан локальным debug-ключом — это персональная сборка, не для публикации.
5. Для сборки из исходников добавьте в `local.properties` (gitignored): `mangalume.ai.base=https://api.airaw.top/v1`, `mangalume.ai.model=deepseek-v4.1-flash`, `mangalume.ai.reasoning=high`, `mangalume.ai.key=<ваш ключ>`.

## Ограничения и примечания

- **HENCHAN — только live-поиск**: `/mostviews` и `/manga/newest` отдают заглушку `technical maintenance.`, поэтому списков популярного/новинок и тегов нет, каталог этот источник не индексирует; live-поиск может «мягко» отваливаться по таймауту (ошибки тихие, без штрафов здоровью).
- **Grouple-источники (AllHentai, MintManga, Usagi) не верифицированы, пока не работают страницы**: после фикса `Referer` и очистки `?mtr=1` у них работают popular/latest/search/теги/детали/главы, но страницы глав не читаются (404 у AllHentai и Usagi; у MintManga парсер не разбирает новый движок `window.__PAGE_DATA__`). Они остаются unverified/disabled; нужен апдейт upstream-парсеров (читалка нового движка + актуальные URL глав AllHentai/Usagi).
- **HENTAILIB остаётся непроверенным**: списки, поиск и главы отвечают, но эндпоинт глав `/chapter?...` мёртв для Site-Id 4 (404; главы отдают `branches` JSON), страницы дают 404 на API-пути, парсер в библиотеке помечен `isBroken=true`; в проверенные источники не добавлен, нужен новый endpoint в upstream.
- **GATE в выдаче повторяется**: это разные издания/источники (Манга-тян, XComic, Desu, SeiManga, InkStory, MangaBuff) — дубли по источникам являются штатным поведением приложения.
- **Веб-провайдеры keyless и best-effort**: AniList, Shikimori, Википедия, Jikan, Bing и DuckDuckGo на медленной сети эмулятора могут отваливаться по таймауту; поиск продолжается по каталогу, источникам и остальным провайдерам. Веб-этап ищет топ-3 кандидата по названию, но не гарантирует упоминания для каждого.
- **Время и бюджет**: `high` reasoning расходует токены размышлений внутри `max_tokens`; лимиты подняты до 10 000/9000 токенов и 40/30 с, поэтому первый поиск после обновления может занимать ~20–40 с. 48 результатов — верхняя граница; итоговое число зависит от того, сколько подходящих кандидатов подтвердили каталог, live-источники и веб, и от выбора LLM.
- **Старые планы не используются**: ключ кэша поднят до `v3|`; первый запрос после обновления строит новый план, старые записи кэша игнорируются.
- **YAOICHAN — BL/yaoi-источник, помеченный парсером как non-adult**: он входит в проверенные RU и стартовый набор; индивидуальные возрастные рейтинги тайтлов по-прежнему обрабатываются фильтрами 18+. Глобальные adult-источники исключены из строгого русского live-поиска, кроме русского HENCHAN (добавляется при включении 18+ с русским фильтром).
- **18+** выключен по умолчанию; при включении скрытые adult-источники становятся доступны, в настройках отображается «Включено источников 22 из 1015» (для русского фильтра — 20 из 31 проверенных RU, включая HENCHAN).
- Остальные ограничения 0.6.0/0.5.0 сохраняются: ключ ИИ в `BuildConfig` персональной сборки; фильтр по году парсерами не поддерживается; live-сортировки «Новинки» слабые; MANGALIB/YAOILIB без жанров в live-фильтрах; каталог индексирует язык «ru» по умолчанию.
