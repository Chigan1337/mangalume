# Русские источники: инвентаризация и живые пробы (v0.4.0)

Проба выполнена на host-JVM через `parsers-bridge` (`RussianSourcesProbeTest`, Kotatsu parsers `df7873874d`):
для каждого RU-парсера проверялись популярное, новинки, поиск «магия», `getFilterOptions()`, детали (главы) и
страницы первой главы; таймауты 20 с на вызов, до 3 попыток на популярное, общий лимит ~5 минут.

Запуск (сетевой, не входит в быстрый набор):

```powershell
$env:JAVA_HOME='C:\Program Files\Eclipse Adoptium\jdk-21.0.13.9-hotspot'
$env:RU_PROBE_IDS='MANGALIB,YAOILIB,HENTAILIB'   # необязательно; без переменной пробуются все не-verified RU
.\gradlew.bat :parsers-bridge:testDebugUnitTest --tests '*RussianSourcesProbeTest.probeCandidates' --rerun-tasks --console=plain
```

Отчёт пишется в `%TEMP%\mangalume-ru-sources-probe.json`.

## Инвентарь

В библиотеке `ParsersBundleImpl.sources` — **1405** парсеров, из них **34** с локалью `ru` (3 помечены
`isBroken=true`: BEST_MANGA, HENTAILIB, NINEMANGA_RU).

### Уже проверенные (v0.2.0–v0.3.x, 16)

COMX, DESUME, MANGABALL_RU, MANGABUFF, MANGACHAN, MANGAPLUSPARSER_RU, READMANGA_RU, REMANGA, SEIMANGA,
SELFMANGA, SENKURO, TOMILOLIB, TWOKINDS_RU, WAMANGA, XCOMIC_RU, ZENMANGA — все входят в `VerifiedSources.OK_RU_SOURCE_IDS`.
Из них 10 были приоритетными дефолтами (`DEFAULT_RU_SOURCE_IDS`), в v0.4.0 добавлен **MANGALIB**.

### Новые источники v0.4.0 (стали рабочими после исправлений в мосте)

| ID | Название | Тип | Статус после исправлений | Что проверено |
|---|---|---|---|---|
| `MANGALIB` | MangaLib | MANGA, non-adult | **WORKS** | popular 60 / latest 60 / search 60 / details 1209 глав / pages 50 (img2.imglib.info) |
| `YAOILIB` | SlashLib | MANGA (BL), non-adult | **WORKS** | popular 60 / latest 60 / search «магия» 3 / details 697 глав / pages 8 (img2.hentaicdn.org) |
| `HENTAILIB` | HentaiLib | HENTAI, adult, `isBroken=true` | PARTIAL | popular/search/details ок; pages `/api/manga/…/chapter?number=…` → 404; не добавлен (18+ и неполный) |

Оба добавлены в `VerifiedSources.OK_SOURCE_IDS` и `OK_RU_SOURCE_IDS` (итого 402 / 18 RU). MANGALIB добавлен в
`DEFAULT_RU_SOURCE_IDS` (11 приоритетных RU), `DEFAULTS_VERSION` поднят до 4; MANGALIB и YAOILIB попадают в стартовый
набор из 20 источников (11 RU-приоритетов + 7 прочих проверенных RU + MANGAPILL + FLAMECOMICS). Нетронутый набор
v0.3.x (18 источников) автоматически обновляется до v0.4.0; ручные выборы не трогаются.

#### Что мешало MANGALIB / YAOILIB / HENTAILIB

1. **403 от `api.cdnlibs.org`** без разрешённого `Referer`. Добавлен `RuSourceOverrides.refererInterceptor()`
   (`Referer: https://mangalib.org/`) в общий OkHttp-клиент — списки/поиск/главы начали отвечать 200.
2. **404 на деталях и страницах**: эндпоинт `/api/manga/{slug}` требует заголовок `Site-Id` (1 — MangaLib,
   2 — SlashLib, 4 — HentaiLib). Парсер добавляет его в собственном `intercept()`, но наш общий клиент
   никогда не устанавливал парсер как interceptor, поэтому заголовок не отправлялся. `KotatsuSourcesFacade.newParser`
   теперь строит для этих трёх источников производный клиент с `RuSourceOverrides.siteIdInterceptor(siteId)`.
3. **JSONException `JSONObject["summary"] is not a string`**: текущий API отдаёт `data.summary` объектом
   `{"type":…,"content":"…"}`, а парсер ожидает строку. `RuSourceOverrides.detailsResponseShim()` переписывает
   только это поле в текст `content` (остальные поля не трогаются).
4. `getFilterOptions()` (`/api/tags`, `/api/genres`) по-прежнему отвечает 403 даже с Referer — теги/жанры для этих
   источников недоступны: нативные тег-фильтры не отправляются (поиск по названию, популярное, новинки, детали и
   страницы работают; в каталоге эти источники не делают тег-проходы).

## Остальные RU-парсеры, не прошедшие пробу (18)

| ID | Название | Вердикт | Причина |
|---|---|---|---|
| ACOMICS | AComics | FAILED | популярное/поиск пустые (0 элементов), сайт отдаёт пустой список |
| ALLHENTAI | AllHentai | FAILED | 404 на `/list` и `/search/advancedResults` (домен `20.allhen.online`) |
| BEST_MANGA | BestManga | FAILED | SSLHandshakeException (PKIX: сертификат `bestmanga.club`) |
| HENCHAN | Хентай-тян | PARTIAL(search) | поиск работает, но popular/latest/filterOptions — ParseException, details — нет `#dle-content`; 18+ |
| MANGAZAVR | Mangazavr | FAILED | SSLHandshakeException (TLS-хендшейк, 18+) |
| MANGAMAMMY | MangaMammy | FAILED | SocketTimeoutException (read timed out, 14 с) |
| MANGAONELOVE | MangaOneLove | FAILED | SocketTimeoutException (read timed out, 14 с) |
| MANGA_WTF | MangaWtf | FAILED | ошибка парсинга/сети (см. отчёт пробы) |
| MINTMANGA | MintManga | FAILED | ошибка парсинга/сети (см. отчёт пробы) |
| NINEMANGA_RU | NineManga Русский | FAILED | `isBroken=true`, ошибка парсинга |
| NOVELCOOL_RU | NovelCool (Russian) | FAILED | таймаут/ошибка парсинга |
| NUDEMOON | Nude-Moon | FAILED | таймаут (18+) |
| USAGI | Usagi | FAILED | 404 |
| WEEBDEX_RU | WeebDex (Русский) | FAILED | таймаут/ошибка |
| YAOICHAN | Яой-тян | PARTIAL(popular, details_no_chapters) | popular/latest/search/details отвечают, но у найденных тайтлов 0 глав (`details=OK/0ch`), pages недоступны |
| ACOMICS/USAGI и др. | — | — | см. `%TEMP%\mangalume-ru-sources-probe.json` |

Примечание: сетевая среда тестового хоста нестабильна (часть RU-доменов периодически не резолвится: `seimanga.com`,
`xcomic.ru`, CDN `a.zazaza.me`); таймауты MANGAMAMMY/MANGAONELOVE/NUDEMOON наблюдались при 14-секундном read-timeout
и могут быть следствием медленного ответа сайта. Повторная проба: см. команду выше.

## Каталог и фильтры

- `CatalogIndexer` профили: `MANGALIB` — popular 30 стр. + newest 12 стр. (60/стр., тег-проходы пропускаются: нет
  нативных тегов), `YAOILIB` — popular 12 + newest 4.
- `planCatalogRefresh` (v0.4.0): «Обновить каталог RU» быстро обновляет уже проиндексированные источники (2 страницы
  новинок) и в том же запуске глубоко дособирает источники без полного индекса (например, MANGALIB после обновления);
  «Все языки» (`refreshCatalogIndex(null, forceFull = true)`) — полная пересборка.
- Попутно исправлены в `CatalogIndexer`: `planCatalogRefresh` разделяет `full`/`refresh` по источникам;
  `indexMark("refresh", indexedCount = null)` больше не затирает полный счётчик проиндексированных тайтлов.

## Ограничения

- MANGALIB/YAOILIB не отдают список жанров (403) → фильтры по жанрам в live-поиске по ним не применяются; в каталоге
  они участвуют в поиске по названию и в фильтрах, если теги есть на карточках (у MANGALIB карточки списка без тегов).
- HENTAILIB (18+, `isBroken`) и YAOICHAN (без глав) не включены в проверенные.
- Авторизация через WebView-токен (`Authorization`) для LibSocial не реализована: добавлен только `Site-Id`; для
  анонимного чтения этого достаточно.

## v0.7.0: повторная проба RU/NSFW-парсеров и новые источники

Раздел выше фиксирует состояние на v0.4.0. Ниже — повторная host-JVM проба `RussianSourcesProbeTest.probeCandidates`
для 16 непроверенных RU-парсеров (бандл парсеров `df7873874d`, длительность 3 мин 13 с), затем находка скаута по
Grouple, фикс моста и повторная проба ALLHENTAI/MINTMANGA/USAGI. Раздел перекрывает старые вердикты
YAOICHAN, HENCHAN, ALLHENTAI, MINTMANGA и USAGI; HENTAILIB по-прежнему не проходит.
До фикса: **1 WORKS + 2 PARTIAL + 13 FAILED**. После фикса и повторной пробы: **1 WORKS + 5 PARTIAL + 10 FAILED**
(в проверенные добавлены только YAOICHAN и HENCHAN). Подробный скаут-отчёт — `docs/NEW_SOURCES_v0.7.0.md`.

| ID | Название / аудитория | Вердикт | Результат пробы |
|---|---|---|---|
| `YAOICHAN` | Яой-тян · ru · non-adult (BL/yaoi) | **WORKS** | popular 20, latest 20, search 9, `filterOptions` 28 тегов, details OK (1 глава), pages 23 OK — исправлено по сравнению с v0.4.0 (было 0 глав) |
| `HENCHAN` | Хентай-тян · adult · ru, `x17.h-chan.me` | **PARTIAL(search)** | search 27 OK (2,9 с), details OK, pages 31 OK (`mimg4.imgschan.xyz`); popular/latest/`filterOptions` падают: `/mostviews` и `/manga/newest` отдают 22-байтное тело `technical maintenance.` → `ParseException` (root not found) |
| `HENTAILIB` | HentaiLib · adult · `isBroken=true`, `v1.hentailib.org` | **PARTIAL** | popular 60, latest 60, search 29, details 136 глав OK; pages → 404 на `https://api.cdnlibs.org/api/manga/{slug}/chapter?number=2&volume=1` (Site-Id 4), `/api/manga/{slug}/chapters?...` → 200. Эндпоинт глав мёртв для Site-Id 4, главы отдают `branches:[{id,branch_id:null}]`; мостом не чинится, нужен новый endpoint в upstream; остаётся **UNVERIFIED** |
| `ALLHENTAI` | AllHentai · 18+ RU | **PARTIAL** (после фикса) | до фикса 404 `/list`; после Referer/`mtr`-фикса: popular 50, latest 50, search 24, `filterOptions` 32 тега, details OK (147 глав), pages → 404 на `/macheha_i_ee_podrugi___/vol1/2` → не верифицирован |
| `MINTMANGA` | MintManga · ru (сайт «для взрослых») | **PARTIAL** (после фикса) | до фикса 404 `2.mintmanga.one`; после фикса: popular 50, latest 50, search 8, 36 тегов, details OK (34 главы), pages HTTP 200, но `ParseException: Pages list not found at /mir_bojii/vol1/2` — парсер не читает новый движок `window.__PAGE_DATA__` → не верифицирован |
| `USAGI` | Usagi · ru | **PARTIAL** (после фикса) | до фикса 404 `web.usagi.one`; после фикса: popular 50, latest 50, search 39, 42 тега, details OK (522 главы), pages → 404 → не верифицирован |
| `NUDEMOON` | Nude-Moon · adult | FAILED | UnknownHost `b.nude-moon.fun` + AuthRequired |
| `MANGAZAVR` | Mangazavr · adult | FAILED | SSLHandshake |
| `MANGAMAMMY` | MangaMammy | FAILED | SocketTimeout |
| `MANGAONELOVE` | MangaOneLove | FAILED | SocketTimeout |
| `MANGA_WTF` | MangaWtf | FAILED | SSL hostname mismatch `api.manga.wtf` |
| `WEEBDEX_RU` | WeebDex (Русский) | FAILED | UnknownHost `api.weebdex.org` |
| `NOVELCOOL_RU` | NovelCool (Russian) | FAILED | UnknownHost `api.novelcool.com` |
| `ACOMICS` | AComics | FAILED | пустые списки |
| `NINEMANGA_RU` | NineManga Русский | FAILED | UnknownHost `ru.niadd.com` |
| `BEST_MANGA` | BestManga | FAILED | сломанный SSL; в библиотеке был `isBroken=true` |

### Фикс моста: Grouple Referer и legacy `?mtr=1`

- **Находка**: сайты Grouple (`20.allhen.online`, `2.mintmanga.one` / `mintmanga.live` / `mintmanga.com`,
  `web.usagi.one`, `3.readmanga.ru`) отвечают **404** без `Referer: https://<host>/` — та же причина, что у LibSocial:
  `MintMangaParser` добавляет referer в собственных заголовках, но общий OkHttp никогда не ставил парсер интерсептором.
  Новый движок также отвергает устаревший читательский параметр `?mtr=1` (404), тогда как тот же URL без `mtr` отдаёт
  200 (HTML нового движка с `window.__PAGE_DATA__`).
- **Фикс** (`parsers-bridge/.../RuSourceOverrides.kt`): `refererInterceptor()` теперь добавляет same-origin
  `Referer: https://<host>/` и для Grouple-хостов (помощники `groupleRefererFor(host)` / `refererForHost(host)`; для
  `api.cdnlibs.org` сохранён `https://mangalib.org/`); запросы с уже заданным `Referer` и посторонние хосты не
  трогаются. `cleanGroupleUrl(url)` удаляет только параметр `mtr` и только на Grouple-хостах (остальные параметры и
  не-Grouple URL сохраняются); `groupleReaderQueryInterceptor()` применяет очистку и подключён в
  `KotatsuSourcesFacade.buildMangaLumeHttpClient` (и в `RussianSourcesProbeTest`).
- **Повторная проба** (`RU_PROBE_IDS=ALLHENTAI,MINTMANGA,USAGI`): все три — **PARTIAL(popular+details+chapters,
  pages_fail)**, поэтому в проверенные не добавлены (остаются unverified/disabled):
  - `ALLHENTAI`: popular 50, latest 50, search 24, 32 тега, details OK (147 глав), pages → 404 на
    `/macheha_i_ee_podrugi___/vol1/2`;
  - `MINTMANGA`: popular 50, latest 50, search 8, 36 тегов, details OK (34 главы), pages → HTTP 200, но
    `ParseException: Pages list not found at /mir_bojii/vol1/2` — bundled-парсер не умеет читать новый движок
    `window.__PAGE_DATA__`;
  - `USAGI`: popular 50, latest 50, search 39, 42 тега, details OK (522 главы), pages → 404.
- **Что нужно для верификации**: страницы глав не читаются; нужен upstream-фикс — парсинг читалки нового движка и
  актуальные URL глав AllHentai/Usagi.
- **HENTAILIB** остаётся unverified: главы/списки отвечают (136 глав), но эндпоинт глав `/chapter?...` мёртв для
  Site-Id 4 (404; главы отдают `branches:[{id,branch_id:null}]`); мостом не чинится, нужен новый endpoint в upstream.
- **Прочие находки скаута** (`docs/NEW_SOURCES_v0.7.0.md`): upstream `Kotatsu-Redo/kotatsu-parsers-redo` HEAD
  `df7873874d` = наш jar, более новых RU/NSFW-парсеров нет; HENCHAN — старый движок списков на обслуживании
  (`technical maintenance.`); новые живые сайты без парсеров — `z.hentaichan.skin` (новый движок Хентай-тян,
  несовместим с `ChanParser`), YaoiPoisk.net и hentai-manga.ru; 92 проверенных adult в `OK_ADULT_SOURCE_IDS` —
  резерв для расширения adult-дефолтов (до добавления HENCHAN).
- **Тесты моста**: `RuSourceOverridesTest` теперь **5** тестов (+`refererOverrideCoversCdnlibsAndGroupleHosts`,
  +`cleanGroupleUrlDropsLegacyMtrParamOnGroupleHostsOnly`); быстрый набор моста — **34** теста (было 32: SearchPaging 9,
  FilterTagMapping 5, FilterOptionsCache 6, WebViewCookieSync 9, RuSourceOverrides 5), все зелёные. App unit-тесты
  (231) и Rust (98) без изменений.

### Интеграция и счётчики

- **`VerifiedSources`**: `OK_COUNT` **402 → 404**, `OK_NON_ADULT_COUNT` **310 → 311**, `OK_ADULT_COUNT` **92 → 93**,
  `OK_RU_COUNT` **18 → 19**, новый `V07_RU_ADDED = 2`.
  - `YAOICHAN` добавлен в `OK_SOURCE_IDS` и `OK_RU_SOURCE_IDS`, включён в стартовый набор.
  - `HENCHAN` добавлен в `OK_SOURCE_IDS` и `OK_ADULT_SOURCE_IDS` и **не** добавлен в `OK_RU_SOURCE_IDS`, чтобы
    никогда не попадать в не-18+ наборы по умолчанию.
  - `HENTAILIB` не добавлен: эндпоинт глав мёртв для Site-Id 4, страницы 404, парсер `isBroken=true`, статус UNVERIFIED.
  - `ALLHENTAI`, `MINTMANGA`, `USAGI` не добавлены: после фикса Grouple у них работают списки/поиск/теги/детали/главы,
    но страницы глав не читаются; остаются unverified/disabled (нужен upstream-фикс).
- **Инвентарь не изменился**: в библиотеке по-прежнему **34** RU-парсера, из них **3** с `isBroken=true`
  (BEST_MANGA, HENTAILIB, NINEMANGA_RU), не-сломанных — **31**. Проверенных RU теперь **20**: **19 non-adult**
  (`OK_RU_COUNT` / `OK_RU_SOURCE_IDS`) + **1 adult HENCHAN** (`OK_ADULT_SOURCE_IDS`). В UI при включённом 18+ —
  «Русский: 20 из 31 · проверенных 20», при выключенном — 19 из 31.
- **`SourceRepository`**: `DEFAULTS_VERSION` **4 → 5**, `MAX_DEFAULT_ENABLED` **20 → 21**. Детектор нетронутого
  набора теперь также принимает курируемый набор v0.4.0–v0.6.0 (v2 ids + YAOILIB): нетронутые существующие
  пользователи один раз пересеиваются на 21 источник, включая YAOICHAN; ручные выборы не трогаются.
- **Adult-дефолты**: `DEFAULT_ADULT_IDS = [HENCHAN, NHENTAI, HENTAIFOX, HENTAI3, MANGA18, MANGA_DISTRICT, EXHENTAI]`
  (7 источников, HENCHAN первый → закреплён). `DEFAULT_ADULT_IDS_BY_LANGUAGE["ru"] = ["HENCHAN"]` (было пусто):
  при включении 18+ с русским фильтром HENCHAN автоматически добавляется и закрепляется. Глобальные adult-источники
  по-прежнему исключены из строгого русского live-поиска, кроме русского HENCHAN.
- **`CatalogIndexer`**: `YAOICHAN` — профиль popular 12 / newest 4 / tagPages 8 / tagBudget 32; профиль `HENCHAN`
  не менялся (popular 1 / newest 1 / tagPages 2 / tagBudget 4 — списки недоступны, live-only, индексатор его не обходит).
- **Тесты**: `SourceHealthStoreTest` (404/311/93/19), `VerifiedSourcesRuTest` (+`v07RussianAdditionsAreVerifiedForTheirAudience`,
  формула счётчиков + `V07_RU_ADDED`), `SourceLanguageTest` (adult-дефолты 7, ru = `[HENCHAN]`, покрытие en + other + ru),
  `SourceRepositorySelectionTest` (фейковый каталог + YAOICHAN/HENCHAN, 17 курируемых в фейковом каталоге, версия 5,
  adult-списки с HENCHAN, новый `untouchedV4CuratedSetIsUpgradedToV5AddingYaoiChan`, тест ru adult-дефолтов).

### Проверка на эмуляторе Android 16 (release 0.7.0 поверх 0.6.0)

- После обновления: «21 источник · закреплено 6»; «Включено источников 21 из 780», «Скрыто: 235 источников 18+ не показываются».
- Включение 18+ с подтверждением → включено **22 из 1015**, закреплено **7** (HENCHAN добавлен для русского фильтра);
  экран источников: «22 включено · Русский: 20 из 31 · проверенных 20», карточка «Хентай-тян» —
  `HENCHAN · RU · Хентай · 18+ · Проверен` (закреплён). Выключение 18+ → «Контент 18+ скрыт», снова 21 из 780.

### Ограничения v0.7.0

- **Grouple-источники (AllHentai, MintManga, Usagi) не верифицированы, пока не работают страницы**: после фикса
  `Referer` и очистки `?mtr=1` работают popular/latest/search/теги/детали/главы, но страницы глав не читаются
  (404 у AllHentai/Usagi; у MintManga парсер не разбирает новый движок `window.__PAGE_DATA__`). Остаются
  unverified/disabled; нужен upstream-фикс (читалка нового движка + актуальные URL глав AllHentai/Usagi).
- **HENCHAN — только live-поиск**: списки популярного/новинок и теги недоступны из-за заглушки `technical maintenance.`,
  поэтому каталог его не индексирует; live-поиск может «мягко» отваливаться по таймауту (ошибки тихие, без штрафов здоровью).
- **HENTAILIB остаётся сломанным и непроверенным**: главы и списки отвечают, но эндпоинт глав `/chapter?...` мёртв для
  Site-Id 4 (404; ветки `branches` JSON), страницы дают 404 на API-пути; в проверенные не добавлен, нужен новый endpoint
  в upstream.
- **YAOICHAN — BL/yaoi-источник, помеченный парсером как non-adult**: он входит в проверенные RU и стартовый набор;
  индивидуальные возрастные рейтинги тайтлов по-прежнему обрабатываются фильтрами 18+.
- **Старые вердикты в таблице v0.4.0** (ALLHENTAI/MINTMANGA/USAGI — 404, YAOICHAN «0 глав», HENCHAN «details без
  #dle-content») устарели: актуальны результаты пробы v0.7.0 и повторной пробы после фикса Grouple выше. HENTAILIB как
  был `isBroken=true`, так и остаётся.
