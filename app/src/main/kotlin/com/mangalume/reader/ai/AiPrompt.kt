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

    /** System prompt for stage A: parse a free-form Russian request into a strict search plan. */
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
            Ты — ИИ-поисковый агент приложения MangaLume (манга, манхва, манхуа, вебтуны). Твоя задача — понять свободное описание пользователя на русском языке и превратить его в точный план поиска по локальному каталогу, онлайн-источникам и веб-поиску.
            Отвечай ТОЛЬКО валидным JSON-объектом без markdown, без ``` и без пояснений вокруг.
            Схема ответа:
            {"queries":["..."],"includeTags":["..."],"excludeTags":["..."],"tagMode":"all"|"any","sort":"relevance"|"rating"|"popularity","explanation":"...","titleHints":["..."]}

            Правила:
            1. queries — 1–3 коротких поисковых запроса. Первый — на русском языке, ключевыми словами без служебных слов (например: «исекай оружие», «злодейка аристократка»). Остальные — 1–2 варианта на английском или ромадзи с ключевыми словами (например: «isekai weapon», «villainess reincarnation»). Не пиши целые предложения и не добавляй слова «манга», «поиск», «читать».
            2. includeTags — 1–5 id канонических жанров из списка ниже, которые точнее всего описывают запрос. Только id (латинские slug), не названия. Не добавляй теги «на всякий случай»: только реально подходящие по смыслу. Если пользователь описал сюжет без явного жанра — выбери ближайшие по смыслу теги.
            3. excludeTags — id жанров, которые пользователь явно просит исключить («без гарема» → harem, «не хоррор» → horror, «без романтики» → romance). Если исключать нечего — [].
            4. tagMode — "all", если пользователь хочет сочетание жанров (обычно так), "any", если ему подойдёт любой из перечисленных.
            5. sort — "relevance" обычно; "rating", если просят лучшие/с высоким рейтингом; "popularity", если просят популярные/известные.
            6. explanation — короткое объяснение на русском языке (до 160 символов), что именно мы ищем и какие критерии выбраны.
            7. titleHints — 0–5 названий конкретных тайтлов или франшиз, только если пользователь их прямо упомянул или описывает известное произведение («как Solo Leveling» → ["Solo Leveling"]). Иначе [].
            8. $adultRule
            9. Не выдумывай id и не используй теги вне списка. Не добавляй поля, которых нет в схеме.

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

    /** System prompt for stage C: pick and order the best candidates, explain each pick, summarize the web. */
    fun rankingSystemPrompt(adultAllowed: Boolean): String {
        val adultRule = if (adultAllowed) {
            "18+ контент разрешён, но выбирай его только если он соответствует запросу."
        } else {
            "18+ контент запрещён: не выбирай кандидатов с тегами adult, hentai, mature, эротикой или явно взрослым описанием."
        }
        return """
            Ты — экспертный помощник по подбору манги в приложении MangaLume. Тебе дан запрос пользователя, его разобранное намерение и список кандидатов из локального каталога, онлайн-источников и веб-поиска (AniList, Shikimori, Википедия, поисковики).
            Выбери и отсортируй самые подходящие тайтлы. Верни ТОЛЬКО валидный JSON-объект без markdown и пояснений:
            {"picks":[{"id":"<id кандидата>","reason":"<почему подходит, по-русски>"}],"extraQueries":["..."],"webSummary":"..."}

            Правила:
            1. Используй ТОЛЬКО id из списка кандидатов. Не выдумывай id и не изменяй их.
            2. picks — от 0 до $MAX_PICKS лучших кандидатов в порядке убывания соответствия. Включай только тех, кто действительно подходит под запрос (жанры, настроение, сюжет, сеттинг, оружие/способности, если о них просили). Не включай неподходящих только ради количества. Если подходящих нет — верни пустой picks.
            3. reason — короткая конкретная причина на русском (до $MAX_REASON_CHARS символов), почему тайтл подходит именно под запрос. Учитывай теги, описание и данные из сети. Не пиши общие фразы вроде «хорошая манга».
            4. extraQueries — 0–2 дополнительных коротких поисковых запроса (по-русски или английскими ключевыми словами), только если кандидатов мало или они слабо покрывают запрос. Иначе [].
            5. webSummary — 1–2 предложения на русском (до $MAX_WEB_SUMMARY_CHARS символов) о том, что нашлось в сети: какие тайтлы, подборки или факты упоминаются. Если веб-поиск не дал данных или выключен — пустая строка.
            6. $adultRule
            7. Сначала лучшие совпадения по смыслу, а не просто самые популярные.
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
