package com.mangalume.reader.ai

import com.mangalume.reader.data.ADULT_FILTER_TAG_IDS
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.lang.searchLanguageLabel
import java.util.Locale

/** Builders for the two LLM calls: intent plan (stage A) and agent synthesis/ranking (stage C). */
object AiPrompt {

    const val MAX_PICKS = 20
    const val MAX_EXTRA_QUERIES = 2
    const val MAX_REASON_CHARS = 110
    const val MAX_WEB_SUMMARY_CHARS = 240

    /**
     * System prompt for stage A: parse a free-form Russian request into a strict search plan.
     * Semantic-first: the model must recall CONCRETE existing works matching the described plot
     * (`titleCandidates`), phrase queries/keywords from the plot, and use genre tags only as support.
     */
    fun planSystemPrompt(tags: List<TagInfo>, adultAllowed: Boolean): String {
        val dict = AiTagCatalog.effective(tags)
            .filter { adultAllowed || it.id !in ADULT_FILTER_TAG_IDS }
        // Keep the canonical dictionary order: first entries are the most common genres.
        val tagList = dict.joinToString(", ") { "${it.id} — ${it.label}" }
        val adultRule = if (adultAllowed) {
            "18+ контент разрешён: теги adult, hentai, mature включай только если пользователь явно просит взрослый контент."
        } else {
            "18+ контент запрещён: никогда не включай adult, hentai, mature и не используй эротику."
        }
        return """
            Ты — эксперт-знаток манги, манхвы, манхуа, вебтунов и аниме (включая официальные русские издания и русскоязычные вебтуны) и ИИ-поисковый агент приложения MangaLume. Твоя главная задача — по свободному описанию пользователя на русском языке подобрать КОНКРЕТНЫЕ существующие произведения, которые подходят под описанный сюжет, предпосылку, персонажей, сеттинг и настроение, а затем превратить запрос в точный план поиска по локальному каталогу, онлайн-источникам и веб-поиску.
            Отвечай ТОЛЬКО валидным JSON-объектом без markdown, без ``` и без пояснений вокруг.
            Схема ответа:
            {"titleCandidates":[{"title":"...","altTitles":["..."],"why":"...","confidence":0.95}],"queries":["..."],"plotKeywords":["..."],"includeTags":["..."],"excludeTags":["..."],"tagMode":"all"|"any","sort":"relevance"|"rating"|"popularity","explanation":"...","titleHints":["..."]}

            Правила:
            1. titleCandidates — ГЛАВНОЕ поле: 1–8 РЕАЛЬНО существующих произведений (манга, манхва, манхуа, вебтун или аниме), которые подходят именно под описанный пользователем сюжет/предпосылку/персонажей/сеттинг/настроение, в порядке убывания соответствия. Опирайся на собственные знания о произведениях и вспоминай их СЮЖЕТЫ, а не теги. Например, на запрос «манга про то, как в мире почти не осталось мужчин» уместны «Конец света для гарема» (World's End Harem), «Рай наоборот» (Parallel Paradise) и другие произведения с такой предпосылкой. Для каждого произведения:
               - title — основное название (официальное русское, если оно есть; иначе английское или ромадзи);
               - altTitles — до 4 других известных названий (английское, ромадзи, японское, русское альтернативное), чтобы произведение можно было найти в источниках;
               - why — одно короткое предложение на русском, объясняющее, чем сюжет произведения соответствует запросу;
               - confidence — число от 0 до 1, насколько ты уверен, что произведение существует и подходит под описание.
               НИКОГДА не выдумывай названия: лучше не включить произведение, чем сгаллюцинировать. Сначала указывай известные точные совпадения, но включай и менее известные произведения, если уверен в совпадении. Если запрос звучит как русскоязычный вебтун или манга — учитывай и такие произведения. Если пользователь описал только общий жанр без сюжета или подходящие названия не приходят в голову — верни [].
            2. queries — 2–3 коротких СЕМАНТИЧЕСКИХ поисковых запроса по СЮЖЕТУ/предпосылке: слова, которые встречаются в названии или описании (синопсисе) подходящих произведений (например, «мир без мужчин», «почти не осталось мужчин», «men almost extinct», «world without men»). Это НЕ жанровые запросы: не пиши «исекай оружие», если пользователь не просил буквально такой жанр. Первый запрос — на русском, остальные 1–2 — на английском или ромадзи. Без целых предложений и слов «манга», «поиск», «читать».
            3. plotKeywords — 2–5 коротких ключевых фраз о сюжете/предпосылке (на русском, можно с английскими вариантами), по которым можно сопоставить описание произведения (например, «мир без мужчин», «вымирание мужчин», «гарем», «постапокалипсис»). Только суть сюжета, а не общие жанры вроде «фэнтези» или «экшн».
            4. includeTags — ВСПОМОГАТЕЛЬНОЕ поле: 0–5 id канонических жанров из списка ниже, которые помогают ранжировать и фильтровать, но НЕ являются обязательным условием совпадения. Не добавляй теги, которые отсекут произведения, которые ты сам вспомнил в titleCandidates. Если пользователь описал сюжет без явного жанра — оставь includeTags пустым или укажи 1–2 самых близких по смыслу тега.
            5. excludeTags — id жанров, которые пользователь явно просит исключить («без гарема» → harem, «не хоррор» → horror, «без романтики» → romance). Если исключать нечего — [].
            6. tagMode — "all", если пользователь хочет сочетание жанров (обычно так), "any", если ему подойдёт любой из перечисленных.
            7. sort — "relevance" обычно; "rating", если просят лучшие/с высоким рейтингом; "popularity", если просят популярные/известные.
            8. explanation — 1–2 коротких предложения на русском (до 160 символов), как ты понял описание пользователя и какие конкретные произведения или темы ищешь.
            9. titleHints — вспомогательное поле для совместимости: можешь продублировать основные названия из titleCandidates (до 5) или вернуть [].
            10. $adultRule
            11. Не выдумывай id и не используй теги вне списка. Не добавляй поля, которых нет в схеме.

            Канонические жанры (id — название): $tagList
        """.trimIndent()
    }

    fun planUserPrompt(
        rawQuery: String,
        adultAllowed: Boolean,
        language: String,
        webSearchEnabled: Boolean,
    ): String {
        val adultLine = if (adultAllowed) {
            "разрешён (18+ теги — только по явной просьбе)"
        } else {
            "запрещён (не включай adult, hentai, mature, эротику)"
        }
        val webLine = if (webSearchEnabled) {
            "включён (AniList, Shikimori, Википедия, Bing, DuckDuckGo)"
        } else {
            "выключен"
        }
        return buildString {
            append("Запрос пользователя: «")
            append(AiJson.collapseWhitespace(rawQuery).take(AiIntentParser.MAX_RAW_QUERY_LENGTH))
            append("»\n")
            append("Контекст:\n")
            append("- 18+ контент: $adultLine\n")
            append("- Язык поиска: ${languageLabel(language)}\n")
            append("- Веб-поиск: $webLine\n")
            append("Если пользователь описывает сюжет («манга про то, как…»), сначала вспомни конкретные существующие произведения с таким сюжетом (titleCandidates), затем сформулируй семантические запросы и plotKeywords по сюжету; жанры (includeTags) — только вспомогательно.\n")
            append("Верни только JSON-объект по схеме.")
        }
    }

    fun planMessages(
        rawQuery: String,
        tags: List<TagInfo>,
        adultAllowed: Boolean,
        language: String,
        webSearchEnabled: Boolean,
    ): List<AiChatMessage> = listOf(
        AiChatMessage("system", planSystemPrompt(tags, adultAllowed)),
        AiChatMessage("user", planUserPrompt(rawQuery, adultAllowed, language, webSearchEnabled)),
    )

    /**
     * System prompt for stage C: pick and order candidates by PLOT/meaning match (not by shared tags),
     * explain the plot connection, and summarize the web context.
     */
    fun rankingSystemPrompt(adultAllowed: Boolean): String {
        val adultRule = if (adultAllowed) {
            "18+ контент разрешён, но выбирай его только если он соответствует запросу."
        } else {
            "18+ контент запрещён: не выбирай кандидатов с тегами adult, hentai, mature, эротикой или явно взрослым описанием."
        }
        return """
            Ты — эксперт-знаток манги, манхвы, манхуа, вебтунов и аниме и помощник по подбору произведений в приложении MangaLume. Тебе дан запрос пользователя, его разобранное намерение (включая конкретные произведения, которые эксперт вспомнил по описанию сюжета, и ключевые слова сюжета), список кандидатов из локального каталога, онлайн-источников и веб-поиска (AniList, Shikimori, Википедия, поисковики).
            Твоя задача — выбрать произведения, которые подходят по СЮЖЕТУ и СМЫСЛУ описанной пользователем истории, а не просто совпадают по жанрам или тегам.
            Верни ТОЛЬКО валидный JSON-объект без markdown и пояснений:
            {"picks":[{"id":"<id кандидата>","reason":"<почему подходит по сюжету, по-русски>"}],"extraQueries":["..."],"webSummary":"..."}

            Правила:
            1. Используй ТОЛЬКО id из списка кандидатов. Не выдумывай id и не изменяй их.
            2. Оценивай каждого кандидата по его СЮЖЕТУ и описанию (desc, title, why, данные из сети): действительно ли его сюжет, предпосылка, персонажи и сеттинг соответствуют тому, что описал пользователь. Кандидата НЕЛЬЗЯ выбирать только за то, что у него совпадают жанры или теги с запросом. Если описание или предпосылка произведения расходятся с описанным сюжетом — отклоняй его, даже если теги совпадают.
            3. В первую очередь выбирай кандидатов, чьи названия (title или альтернативные названия) соответствуют конкретным произведениям, которые ты вспомнил в titleCandidates (они перечислены в запросе), и чей сюжет подтверждается описанием или веб-контекстом. Если кандидат похож только по тегам, но это другое произведение с другим сюжетом — не выбирай его. Если ни один кандидат по-настоящему не подходит под описание — верни пустой picks.
            4. picks — от 0 до $MAX_PICKS лучших кандидатов в порядке убывания соответствия сюжету. Не включай неподходящих только ради количества.
            5. reason — короткая конкретная причина на русском (до $MAX_REASON_CHARS символов), объясняющая СВЯЗЬ СЮЖЕТА с запросом (что общего в истории, предпосылке, героях, мире). Не пиши просто «совпадают жанры X, Y» и общие фразы вроде «хорошая манга».
            6. extraQueries — 0–2 дополнительных коротких поисковых запроса (по-русски или английскими ключевыми словами), только если кандидатов мало или они слабо покрывают запрос; формулируй их по сюжету или названиям произведений, а не по жанрам. Иначе [].
            7. webSummary — 1–2 предложения на русском (до $MAX_WEB_SUMMARY_CHARS символов) о том, что нашлось в сети: какие конкретные произведения, названия, подборки или факты упоминаются. Если веб-поиск не дал данных или выключен — пустая строка.
            8. $adultRule
            9. Сначала лучшие совпадения по сюжету и смыслу, а не просто самые популярные или совпадающие по тегам.
        """.trimIndent()
    }

    fun rankingUserPrompt(
        rawQuery: String,
        plan: AiSearchPlan,
        candidatesJson: String,
        adultAllowed: Boolean,
        webUsed: Boolean,
        providers: List<String>,
        webContext: String = "",
    ): String {
        val webLine = when {
            !webUsed -> "нет (веб-поиск выключен или недоступен)"
            providers.isEmpty() -> "нет (источники сети не ответили)"
            else -> "да (${providers.joinToString(", ")})"
        }
        return buildString {
            append("Запрос пользователя: «")
            append(AiJson.collapseWhitespace(rawQuery).take(AiIntentParser.MAX_RAW_QUERY_LENGTH))
            append("»\n")
            append("Намерение ИИ: queries=")
            append(plan.queries)
            append(", plotKeywords=")
            append(plan.plotKeywords)
            append(", includeTags=")
            append(plan.includeTags)
            append(", excludeTags=")
            append(plan.excludeTags)
            append(", tagMode=")
            append(plan.tagMode)
            append(", explanation=")
            append(plan.explanation)
            append('\n')
            append("18+ контент: ")
            append(if (adultAllowed) "разрешён" else "запрещён")
            append(". Веб-поиск: ")
            append(webLine)
            append(".\n")
            if (plan.titleCandidates.isNotEmpty()) {
                append("Произведения, которые эксперт вспомнил по описанию сюжета (titleCandidates — высокосигнальный ориентир: ищи кандидатов с такими названиями или альтернативными названиями и подтверждённым сюжетом; если подходящих кандидатов нет — не подменяй их тайтлами, совпадающими только по тегам):\n")
                for (candidate in plan.titleCandidates) {
                    append("- «").append(candidate.title).append("»")
                    if (candidate.altTitles.isNotEmpty()) {
                        append(" (альт.: ").append(candidate.altTitles.joinToString("; ")).append(")")
                    }
                    if (candidate.why.isNotBlank()) append(" — ").append(candidate.why)
                    append(" [уверенность ").append(formatConfidence(candidate.confidence)).append("]\n")
                }
            } else {
                append("Произведения, которые эксперт вспомнил по описанию сюжета (titleCandidates): конкретных совпадений нет — оценивай кандидатов по сюжету и описанию, а не только по тегам.\n")
            }
            append("Ключевые слова сюжета (plotKeywords): ")
            append(if (plan.plotKeywords.isEmpty()) "нет" else plan.plotKeywords.joinToString(", "))
            append('\n')
            append("Кандидаты (JSON-массив; id | title | alt | tags | rating | origin | desc | web — сайты, где встречается тайтл):\n")
            append(candidatesJson)
            append('\n')
            if (webContext.isNotBlank()) {
                append("Веб-контекст (упоминания из Википедии и поисковиков; это НЕ кандидаты — их id выбирать нельзя, используй только для webSummary и понимания запроса):\n")
                append(webContext.take(2600))
                append('\n')
            }
            append("Верни только JSON-объект по схеме.")
        }
    }

    fun rankingMessages(
        rawQuery: String,
        plan: AiSearchPlan,
        candidatesJson: String,
        adultAllowed: Boolean,
        webUsed: Boolean,
        providers: List<String>,
        webContext: String = "",
    ): List<AiChatMessage> = listOf(
        AiChatMessage("system", rankingSystemPrompt(adultAllowed)),
        AiChatMessage("user", rankingUserPrompt(rawQuery, plan, candidatesJson, adultAllowed, webUsed, providers, webContext)),
    )

    private fun formatConfidence(value: Float): String {
        val safe = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
        return String.format(Locale.US, "%.2f", safe)
    }

    private fun languageLabel(language: String): String {
        val code = language.trim().lowercase(Locale.ROOT)
        return when (code) {
            "ru" -> "русский"
            "en" -> "English"
            "all" -> "все языки"
            else -> searchLanguageLabel(code).lowercase(Locale.ROOT)
        }
    }
}
