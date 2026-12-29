# Новые источники и NSFW-аудит парсеров (v0.7.0)

Аудит 30.12.2026 с хоста (IP 46.191.225.56, Cloudflare определяет регион RU). Jar `kotatsu-parsers-redo` `df7873874d`: 1405 парсеров, 34 `ru` (3 `isBroken`: BEST_MANGA, NINEMANGA_RU, HENTAILIB), 292 типа `HENTAI` (57 `isBroken`), 92 adult в `OK_ADULT_SOURCE_IDS`, 18 RU в `OK_RU_SOURCE_IDS`. Код не менялся; проба моста для 16 RU взята от main-агента.

## Итоги
- Главная находка: сайты Grouple (`20.allhen.online`, `2.mintmanga.one`, `web.usagi.one`, `3.readmanga.ru`) отдают **404 без `Referer: https://<host>/` и 200 с ним** (списки, поиск, детали). `MintMangaParser.getRequestHeaders()` добавляет referer, но interceptor парсера не ставится в общий OkHttp (та же причина, что Site-Id у LibSocial). Фикс в мосте (1 функция) возвращает в строй ALLHENTAI (18+ RU), MINTMANGA, USAGI.
- `DEFAULT_ADULT_IDS_BY_LANGUAGE["ru"] = emptyList()`, а `ensureAdultDefaults()` без фильтра включает лишь 6 ID (`DEFAULT_ADULT_IDS`). 92 проверенных adult уже в `OK_ADULT_SOURCE_IDS`, но AI-поиск идёт только по enabled-источникам: расширение adult-дефолтов (и `"ru"` → HENCHAN) даёт прирост выдачи без новых парсеров.
- Русских 18+ парсеров с рабочими списками+страницами в jar сейчас нет: HENCHAN — только поиск (списки старого движка «technical maintenance.»), HENTAILIB — страницы 404 (старый endpoint), остальные мертвы/геоблок. Новый движок Хентай-тян `z.hentaichan.skin` жив, но несовместим с ChanParser; YaoiPoisk.net и hentai-manga.ru — живые RU NSFW без парсеров.
- Upstream `Kotatsu-Redo/kotatsu-parsers-redo` (GPL-3.0): HEAD = `df7873874d` (26.12.2026) = наш jar; коммитов/новых RU-NSFW парсеров после него нет, релиз-тег `parsers-bundle` (ассеты `parsers-v2-*.zip` от 22.12.2026) новее не даёт.

## Таблица A. Все непроверенные RU-парсеры (проба main + проверка сайтов 30.12)

| ID | 18+ | Проба моста (main) | Сайт с хоста (HTTP, факт) | Вывод и рекомендация |
|---|---|---|---|---|
| ALLHENTAI | да | FAILED 404 `/list` | 20.allhen.online: без Referer 404, с `Referer: https://20.allhen.online/` → 200, 50 тайтлов, детали 200; 24/2023/z.ahen.me → 20.allhen.online | ЖИВ; фикс Referer → `RU_PROBE_IDS`; 18+ RU |
| MINTMANGA | нет* | FAILED 404 2.mintmanga.one | без Referer 404, с Referer → 200 `/list?sortType=rate&offset=0`; 24.mintmanga.one/live/com тоже 200 | ЖИВ; фикс Referer; *сайт «для взрослых» |
| USAGI | нет | FAILED 404 web.usagi.one | без Referer 404, с Referer → 200 `/list?...` | ЖИВ; фикс Referer |
| YAOICHAN | нет** | WORKS: 20/20/9, 28 тегов, pages 23 | v18.yaoi-chan.me 200 (5 с); новые тайтлы без глав («Главы пока не загружены»), старые — главы `div.manga`; бывают 502 и пустые 15–19 б | Верифицировать (план main); **BL/яой с тегами 18+ |
| HENCHAN | да | PARTIAL(search): 27 OK, details/pages 31 OK | x17.h-chan.me 200; `/mostviews`,`/mostfavorites` → 200 `technical maintenance.` (22 б), `/manga/new` 404, `/tags/` 200, DLE-поиск 200 | В adult-RU как search-only; списки старых путей не вернуть |
| HENTAILIB | да, broken | PARTIAL: pages 404 | api.cdnlibs.org (Referer+Site-Id 4): `/chapter?number=1&volume=1` → 404 при Site-Id 1–6, разных Referer, `branch_id=0/55118` (None → 422); главы отдают `branches:[{id,branch_id:null}]` | Не фиксится мостом; нужен новый endpoint в upstream |
| NUDEMOON | да | FAILED UnknownHost b.nude-moon.fun | b.nude-moon.fun — NXDOMAIN (1.1.1.1/8.8.8.8); nude-moon.org/.net → g.nude-moon.fun, все за Cloudflare «Just a moment…» (403) | Дроп: CF-челлендж + битый дефолтный домен; CF-автоматики в мосте нет |
| MANGAZAVR | да | FAILED SSLHandshake | mangazavr.ru DNS 185.9.144.142, TCP ok, TLS EOF, :80 пусто (curl тоже) | Дроп/низкий: не фикс, лежит или геоблок |
| BEST_MANGA | нет, broken | не в пробе/SSL fail | bestmanga.club 200 «Redirecting…» → router.parklogic.com (парковка, 162.4.84.235) | Дроп: домен припаркован |
| MANGA_WTF | нет | FAILED SSL hostname | manga.wtf / api.manga.wtf отдают дефолтный сертификат Fastly `m.sni-311-default.ssl.fastly.net` | Дроп: домен не обслуживается |
| MANGAMAMMY | нет | FAILED SocketTimeout | 162.4.84.239: TCP ok, TLS handshake timeout 10 с; HTTP timeout | Хост-сеть/сервер; низкий, проверить с устройства |
| MANGAONELOVE | нет | FAILED SocketTimeout | 185.44.66.8: TLS handshake timeout; HTTP timeout | То же |
| ACOMICS | нет | FAILED empty | acomics.ru 200, 334 б: заглушка РКН «сайт недоступен в вашем регионе… регион RU» | Не парсер: геоблок RU-IP (ремонт сайта уже в jar); дроп для RU |
| WEEBDEX_RU | нет | FAILED UnknownHost | api.weebdex.org и weebdex.org — NXDOMAIN в публичном DNS | Дроп: домена нет |
| NINEMANGA_RU | нет, broken | FAILED UnknownHost | ru.niadd.com, niadd.com, ru.ninemanga.com — NXDOMAIN | Дроп |
| NOVELCOOL_RU | нет | FAILED UnknownHost api.novelcool.com | ru.novelcool.com DNS 185.225.115.6, TLS EOF / :80 пусто | Геоблок/сеть; не NSFW; дроп/низкий |

### Фикс Referer (Grouple) в `parsers-bridge/.../RuSourceOverrides.kt` — добавить в `refererInterceptor()`
```kotlin
val grouple = host.endsWith(".allhen.online") || host.endsWith(".mintmanga.one") ||
    host in setOf("mintmanga.live", "mintmanga.com", "web.usagi.one", "3.readmanga.ru")
if (grouple && request.header("Referer") == null) {
    return@Interceptor chain.proceed(request.newBuilder().header("Referer", "https://$host/").build())
}
```
- `a.zazaza.me` (READMANGA_RU), `1.selfmanga.live`, `1.seimanga.me` работают и без Referer — их можно не трогать.
- HENTAILIB: в `chapters` JSON ветки `branches[].id/branch_id`, старый `/chapter?number=&volume=` для site 4 мёртв (404); чинить только в upstream (`isBroken=true`), в мосте менять нечего.

## Таблица B. Adult-парсеры в jar вне `OK_ADULT_SOURCE_IDS` — живые по HTTP-корню (30.12)

| ID | locale | Сайт (HTTP) | Заметка |
|---|---|---|---|
| NHENTAI_TO | "" → other | nhentai.to 200 CF | зеркало nhentai; додзинси с RU-переводами (тег языка), не проверен |
| HENTAIROX | "" → other | hentairox.com 200 CF | хентай-манга/додзинси, EN-интерфейс |
| HITOMILA | "" → other | hitomi.la 404 с хоста (аудит: EMPTY) | фильтр языков вкл. русский; геоблок/парсер |
| HENTAIWEBTOON, HENTAIXCOMIC, HENTAIXDICKGIRL | en | 200 CF (3 сайта) | adult-вебтуны/комиксы, EN |
| MANHWAHENTAI | en | manhwahentai.me 200 CF | manhwa 18+, EN |
| MANHWARAW, MANHWARAW_COM | "" / en | manhwaraw.com 200 nginx | manhwa 18+, EN |
| HIPERDEX | en | hiperdex.com 200 CF | манхва/манга, EN |
| MANGA18X | en | manga18x.net 200 CF | adult manhwa, EN |
| DEXHENTAI, MANYTOONME, PORNCOMIXONLINE | en | 200 Angie (157.90.33.73) | adult-комиксы, EN |
| MANGACRAZY | "" → other | mangacrazy.net 200 CF | uncensored manhwa, EN |
| MILFTOON, HENTAI4FREE | en | milftoon.xxx, hentai4free.net — 200 CF | EN-комиксы |

- Cloudflare-челлендж (OkHttp получит 403, только WebView): ERO18X, MANHWA68, TOONGOD, WEBTOONXYZ, ALLPORN_COMIC, MANHWAREAD, MANHWA_RAW, LUVYAA, MANHWASMEN (TLS timeout). Парковка/мертвы: MANYTOON_CLUB, MANYTOON, MANHWA18ORG, MANHWALAND_INK, SUMMANGA, ZINCHANMANGA, MANGADOP (→казино), HEYTOON (NXDOMAIN), DOUJINDESUUK (404), KOHARU (niyaniya.moe теперь страница зеркал Koakuma), MANHWAHENTAI_TO (self-signed), ADULT_WEBTOON (цепочка сертификатов).
- 92 проверенных adult уже в `OK_ADULT_SOURCE_IDS` (NHENTAI, NHENTAI_XXX, HENTAIFOX, HENTAI3, HENTAI3ZCC, HENTAIENVY, HENTAI20, HENTAIERA, HENTAIFORCE, HENTAIPAW, HENTAIREADER, IMHENTAI, EXHENTAI, ASMHENTAI, MANGA18, MANGA18FX, MANGA_DISTRICT, MANHWA18/18CC/18COM, PORNCOMIC18, HENTAINEXUS, MIHENTAI, LIANSCANS, YURILAB, KANZENIN, HANMAN18, HENTAITOKYO, HENTAIUKR, MULTPORN, …). Русских 18+ среди них нет (HENTAIUKR — украинский). Это готовый резерв для `DEFAULT_ADULT_IDS`/`..._BY_LANGUAGE`; язык у большинства `""` (бакет `other`), поэтому при фильтре «ru» они не видны — нужны именно ru-locale источники (HENCHAN, после фикса ALLHENTAI, YAOICHAN).
- RU-переводы в не-RU adult: реально есть у галерей-додзинси (NHENTAI, IMHENTAI, EXHENTAI, HITOMILA, NHENTAI_TO) по тегу языка, но парсеры не дают надёжного language-фильтра; массив русских 18+ тайтлов сейчас — MANGALIB (18+), DESUME (жанр «Хентай», 704 тайтла на desu.uno), YAOICHAN (BL), YAOILIB (BL); ZENMANGA = inkstory.

## Новые сайты из веба (в jar парсеров нет; нужен upstream-парсер, лицензия GPL-3.0)
- **YaoiPoisk.net** — RU яой/BL-читалка, активна (обновления «сегодня», 2026): curl 200 за 0.8 с, 340 КБ, каталог `/manga`, Laravel-подобная (CSRF, `/build/assets/app-*.js`); Python TLS-таймаут — особенность хоста, curl работает.
- **z.hentaichan.skin** — новый движок Хентай-тян (77.220.213.104, nginx, 200, тайтлы 2026): шаблон `thumb d-flex fd-column grid-item` / `thumb__title`, `/manga/new?offset=0` 200, `/mostviews`,`/mostfavorites`,`/tags/` 404; ChanParser не подходит (ждёт DLE `div.item`/`title_link`). `xxl.hentaichan.live` — просроченный сертификат.
- **hentai-manga.ru** — RU 18+ WordPress 6.8.1 (тема Reboot, nginx 81.90.180.114, 200 за 0.55 с): русские порно-комиксы (посты-галереи, не главы); кастомный WP-парсер. `hentaimanga.ru` — блог-рейтинг, не читалка.
- Прочее RU: OpenManga.net (Next.js, CF 200) — жив, но не NSFW-фокус; x-manga.ru 403 «Работа сайта приостановлена», mcrc.uk 404, nimanga.com припаркован (162.4.84.215), manga.ovh → inkstory.net (=ZENMANGA), hentaichan.ru → bongacams4.com, manga-komiks.com 404; hentaierotica.ru / eromanga.ru / hentai-online.ru — NXDOMAIN.

## Upstream (GitHub API, 30.12.2026)
- `Kotatsu-Redo/kotatsu-parsers-redo` (редирект с `clquwu`, GPL-3.0): HEAD `df7873874d` (26.12.2026 14:23 UTC, merge PR #369 «Refactor Luvyaa parser…») = собранный jar; коммитов после него нет; новых RU/NSFW классов нет (в master те же 15 файлов `site/ru`, 4 `site/madara/ru`, 11 `site/galleryadults/all`).
- Релиз-тег `parsers-bundle` (13.11.2026): плавающие ассеты `parsers-v2-1797945831.zip` (22.12.2026, 2.53 МБ) и `parsers-v2-1797891825.zip` — обновление парсеров без релиза приложения; наш jar уже на HEAD.
- Уже в jar: `731fea52c6` AComics repair (01.11), `135c79a18b` Grouple new engine API (05.12), `f8c5964234` Grouple dedupe tags (08.12); galleryadults: редизайн HentaiEnvy/Hentai3 (06–07.12), теги NHentai (05.12).
- Открытые PR: #368 «Review fixes new sources» (23.12, 25 файлов, новых источников и RU/NSFW нет), #357 TheBlank. Открытых issue/PR про HENCHAN/HENTAILIB/pages нет — апстрим их сейчас не чинит.

## RU_PROBE_IDS
- Все 34 ru-парсера уже покрыты (18 verified + 16 пробой main): новых ru-ID для первой пробы нет.
- После фикса Referer (порядок = приоритет): `RU_PROBE_IDS=ALLHENTAI,MINTMANGA,USAGI,YAOICHAN,HENCHAN,HENTAILIB`.
- Не-RU adult через `RussianSourcesProbeTest` не проверить (он берёт только `locale=ru`); для них — `SourceAuditTest.auditSpotCheck` (список в `scripts/source-audit-spot.txt`, только списки/поиск): NHENTAI_TO, HENTAIROX, HENTAIWEBTOON, HENTAIXCOMIC, HENTAIXDICKGIRL, HENTAI4FREE, MANHWAHENTAI, MANHWARAW, MANHWARAW_COM, HIPERDEX, DEXHENTAI, MANYTOONME, PORNCOMIXONLINE, MANGA18X, MANGACRAZY, MILFTOON.

## Топ-5 действий
1. Расширить `RuSourceOverrides.refererInterceptor()` на Grouple-хосты (код выше), перепроверить ALLHENTAI/MINTMANGA/USAGI.
2. Adult-RU: HENCHAN в `OK_SOURCE_IDS`/`OK_ADULT`/`OK_RU` и в `DEFAULT_ADULT_IDS_BY_LANGUAGE["ru"]` (search-only, каталог его пропускает), YAOICHAN — в verified RU; помнить про BL/18+ теги и периодические 502/пустые ответы.
3. Заполнить `DEFAULT_ADULT_IDS`/`..._BY_LANGUAGE` проверенными adult-ID (92 в резерве; сейчас авто-включаются 6, для «ru» — 0): самый дешёвый прирост выдачи AI-поиска при 18+.
4. Spot-check не-RU adult из таблицы B; живые добавить в `OK_SOURCE_IDS` + `OK_ADULT_SOURCE_IDS` (и в дефолты для en/other).
5. Задачи в upstream (GPL): новый парсер z.hentaichan.skin, актуальный endpoint страниц HentaiLib, парсеры YaoiPoisk.net и hentai-manga.ru; HITOMILA — проверить причину EMPTY/геоблока.

## Ограничения
- Хост в RU (46.191.225.56): RKN-геоблок AComics, возможны геоблоки/DPI (TLS-таймауты MangaMammy/MangaOneLove, TLS EOF Mangazavr/NovelCool, Python-TLS-таймаут YaoiPoisk при рабочем curl). Один прогон 30.12.2026, таймауты 10–12 с.
- HTTP 200 корня не доказывает работу парсера: нужны проба моста/spot-check (детали, главы, страницы).
- Cloudflare-челлендж непроходим для OkHttp и host-пробы; `requestBrowserAction` в мосте бросает UnsupportedOperationException.
- Проба `RussianSourcesProbeTest` берёт только `locale=ru`; adult-ID из таблицы B ею не проверяются.

## Реализовано в v0.7.0 (итог main-агента)
- **Grouple-фикс внедрён** в `parsers-bridge`: `RuSourceOverrides.refererInterceptor()` добавляет same-origin `Referer: https://<host>/` для `*.allhen.online`, `*.mintmanga.one`, `mintmanga.live/com`, `web.usagi.one`, `3.readmanga.ru`; новый `groupleReaderQueryInterceptor()` (`cleanGroupleUrl`) убирает legacy `?mtr=1` на Grouple-хостах (подключены в `KotatsuSourcesFacade.buildMangaLumeHttpClient` и в `RussianSourcesProbeTest`). Тесты моста: `RuSourceOverridesTest` 5 тестов, быстрый набор — 34 теста, все зелёные.
- **Повторная проба после фикса** (ALLHENTAI, MINTMANGA, USAGI): все три — `PARTIAL(popular+details+chapters, pages_fail)`: списки/поиск/теги/детали OK (ALLHENTAI 50/50/24/32 тега/147 глав; MINTMANGA 50/50/8/36/34; USAGI 50/50/39/42/522). Страницы всё ещё не читаются: ALLHENTAI и USAGI отдают 404 на URL глав (`/vol1/2`), MINTMANGA отдаёт 200, но встроенный парсер не находит список страниц в новом движке (`window.__PAGE_DATA__` → `ParseException: Pages list not found`). Поэтому **в verified они не добавлены** (остаются выключенными); нужен апстрим-фикс парсера под новый reader.
- **YAOICHAN** добавлен в `OK_SOURCE_IDS` + `OK_RU_SOURCE_IDS` (non-adult, подтверждён пробой) и в курируемые RU-дефолты (v5: 21 источник, миграция нетронутых v4-наборов).
- **HENCHAN** добавлен в `OK_SOURCE_IDS` + `OK_ADULT_SOURCE_IDS` (НЕ в `OK_RU_SOURCE_IDS`, чтобы 18+ не попал в обычные RU-дефолты) и в `DEFAULT_ADULT_IDS` (первым, закрепляется) + `DEFAULT_ADULT_IDS_BY_LANGUAGE["ru"] = ["HENCHAN"]` — при включении 18+ с русским фильтром добавляется автоматически; live-search only (каталог пропускает, списки сайта на обслуживании).
- **HENTAILIB** остаётся `isBroken=true` / непроверенным (endpoint страниц для Site-Id 4 мёртв; ветки в `branches[]`). Остальные 13 RU-парсеров не добавлены (причины в таблице A). Не-RU adult из таблицы B не проверялись и не добавлялись. `CatalogIndexer`: профиль `YAOICHAN` (popular 12/newest 4/tagPages 8/tagBudget 32).
