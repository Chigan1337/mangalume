# Разделение языков контента (MangaLume v0.3.0)

Модель: у `TitleDto` нет поля языка, поэтому язык тайтла выводится в два шага (`app/src/main/kotlin/com/mangalume/reader/lang/LanguagePreferences.kt`):
1. **Язык источника** — `baseLanguage(SourceDto.locale)` (делегирует в `languageCodeOf` из `SourceRepository.kt`): `ru-RU`→`ru`, `en-US`→`en`, `pt-BR`→`pt`; пустой locale, `und`/`unknown`/`multi` и не-выбираемые базы (`uk`, `vi`, …) → `other` (неоднозначный).
2. **Язык контента** — для источника с конкретным языком решает он (`titleLanguageHint`); для `other` — детекция письменности `detectScriptLanguage(title.title)`: кириллица (≥2 букв и >50% всех букв) → `ru`, кана → `ja`, хангыль → `ko`, хань без каны → `zh`, латиница/иное → `null` (никогда не угадываем `en`). `altTitles` намеренно не используются (там часто оригинальные названия).

Ограничения: парсеры почти не отдают язык глав/тайтлов; мультиязычные агрегаторы (MangaDex, ComicK и др. с пустым locale) помечаются `other`; детекция покрывает только кириллицу/японский/корейский/китайский; латиница без locale источника не отличает `en` от ромадзи/транслита; японские заголовки только из кандзи выглядят как `zh`.

## Настройки по умолчанию
`mangalume_prefs`: `search_language="ru"`, `strict_language_search=true`, `library_language_filter="all"`.
У существующих установок ключей нет → после обновления включается строгий русский режим; изменить: Настройки → «Язык контента» (или онбординг). `search_language` нормализуется (`ru`/`en`/`all`, неизвестное → `ru`); `strict` игнорируется при `all`.

## Поведение
| Режим | Источники (`sourceMatchesLanguage`) | Тайтлы (`languageVerdict` / `titlesMatchingLanguage`) |
|---|---|---|
| strict + `ru` | только `baseLanguage(locale)=="ru"`; `other`/`multi` и др. языки исключены | MATCH (источник `ru` или `other`+кириллица) остаются; `en`/др. источники — MISMATCH; латиница из `other` — UNKNOWN → исключается |
| strict + `en` | только `baseLanguage(locale)=="en"` | `en`-источники — MATCH; латиница из `other` (UNKNOWN) допускается best-effort; кириллица/кана/хангыль из `other` — MISMATCH; `ru`/др. источники исключены |
| strict + `all` | все | без ограничений (список возвращается как есть), `strict` не применяется |
| non-strict + `lang` | `lang` + `other`; явно другой язык (напр. `en` при `ru`) исключён всегда | MATCH + UNKNOWN; MISMATCH исключён; порядок «русские первыми» сохраняет вызывающий код |

- **Поиск**: `SearchCoordinator.runSearch` — отфильтровать выбранные источники (`sourceMatchesLanguage`), затем `baseCatalog` (кэш) и live-выдачу (`titlesMatchingLanguage`). Если источников для языка не осталось — не расширять область до всех: сообщение «Нет источников для языка …» + подсказка включить их в «Настройки → Источники» (кнопка «Открыть» есть в секции «Язык контента»).
- **Каталог/Discover**: `CatalogIndexer` выбирает источники тем же `sourceMatchesLanguage`, выдачу/кэш фильтрует `titlesMatchingLanguage`; `languageFilter`/`defaultScopeAll` языковой фильтр не отменяют.
- **Обновления**: тайтлы библиотеки фильтруются по `languageVerdict(title, locale, wanted)`: strict — только MATCH (для `en` допускается UNKNOWN-латиница), non-strict — MATCH+UNKNOWN; английские источники не попадают в русские обновления.
- **Библиотека/История**: чипы «Все / Русский / English / …» (только реально присутствующие языки; скрыты, если язык один), выбор в `library_language_filter`; фильтруются сетка, история, счётчики и «Продолжить чтение»; бакет — `titleLanguageBucket` (`hint ?: "other"`). Устаревший фильтр (языка больше нет в данных) не применяется.

## Интеграция (Agent F / main)
```kotlin
val prefs = container.prefs // "mangalume_prefs"
val s = LanguagePreferences.searchSettings(prefs) // s.language: "ru"|"en"|"all", s.strict: Boolean
val localeOf: (String) -> String? = { id -> sources.state.value.sources.firstOrNull { it.id == id }?.locale }
// SearchCoordinator.runSearch: после sources.state.first { loaded }, до selectSourcesForSearch:
val scoped = rawSelected.filter { sourceMatchesLanguage(it.locale, s.language, s.strict) }
if (scoped.isEmpty() && s.language != LANGUAGE_ALL) { /* сообщение + подсказка включить источники языка */ }
val catalog = titlesMatchingLanguage(baseCatalog, localeOf, s.language, s.strict)
// live по каждому источнику: titlesMatchingLanguage(results, { locales[it] }, s.language, s.strict)
// CatalogIndexer: targets = targets.filter { sourceMatchesLanguage(it.locale, s.language, s.strict) }
// Обновления: keep = titlesMatchingLanguage(items, localeOf, s.language, s.strict) (или languageVerdict == MATCH/UNKNOWN)
```
API: `LanguagePreferences.searchSettings(prefs)` → `SearchLanguageSettings(language, strict)`; `setSearchLanguage`, `setStrictLanguageSearch`, `libraryLanguageFilter`, `setLibraryLanguageFilter` (есть и одноимённые top-level функции); константы `KEY_SEARCH_LANGUAGE="search_language"`, `KEY_STRICT_LANGUAGE_SEARCH="strict_language_search"`, `KEY_LIBRARY_LANGUAGE="library_language_filter"`, `LANGUAGE_RU/EN/ALL`. Чистые функции: `baseLanguage`, `displayLanguage`, `detectScriptLanguage`, `titleLanguageHint`, `titleLanguageBucket`, `languageVerdict`, `titlesMatchingLanguage`, `sourceMatchesLanguage`. `AppViewModel.setLanguageFilter` по-прежнему синхронизирует `source_language_filter` для экрана «Источники».

## UI
- **Настройки → «Язык контента»** (`SettingsScreen.kt`): выбор «Русский / English / Все языки», пояснение, статус («Сейчас: Русский · строго» / «Сейчас: Все языки»), переключатель «Строго разделять языки» (неактивен при «Все языки»), «Источники языка → Открыть». Смена языка также вызывает `vm.setLanguageFilter(if (lang == "all") null else lang)`.
- **Онбординг** (`OnboardingScreen.kt`): карточка «Что искать?» с сегментами «Русский / English / Всё»; выбор сразу пишется в `search_language`; `onLanguageChange` подключён в `AppRoot.kt` к `vm.applyOnboardingLanguage(language)` — синхронизирует фильтр «Источники», а для не-русского языка включает проверенные источники выбранного языка. При старте поиска язык читается из `search_language` (`LanguagePreferences.searchSettings`).
- **Библиотека** (`LibraryScreen.kt`): ряд чипов языка под вкладками; выбор сохраняется в `library_language_filter`.
