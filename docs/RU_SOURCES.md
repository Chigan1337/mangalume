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
