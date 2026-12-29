package com.mangalume.reader.ai

import com.mangalume.reader.data.ADULT_FILTER_TAG_IDS
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.lang.searchLanguageLabel
import java.util.Locale

/** Builders for the two LLM calls: intent plan (stage A) and agent synthesis/ranking (stage C). */
object AiPrompt {

    const val MAX_PICKS = 40
    const val MAX_EXTRA_QUERIES = 3
    const val MAX_REASON_CHARS = 110
    const val MAX_WEB_SUMMARY_CHARS = 240

    /**
     * System prompt for stage A: parse a free-form Russian request into a strict search plan.
     * Semantic-first, broad recall: the model must recall 8–12 CONCRETE existing works matching the
     * described plot/premise/setting/devices (`titleCandidates`, including the classics of a genre niche),
     * mix semantic + genre/device queries, give plot keywords/synonyms, and use genre tags only as support.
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
            Ты — эксперт-знаток манги, манхвы, манхуа, вебтунов, ранобэ и аниме (включая официальные русские издания и русскоязычные вебтуны) и ИИ-поисковый агент приложения MangaLume. Твоя главная задача — по свободному описанию пользователя на русском языке вспомнить КОНКРЕТНЫЕ существующие произведения, которые подходят под описанный сюжет, предпосылку, персонажей, сеттинг, настроение и ключевые предметы/устройства, а затем превратить запрос в точный план поиска по локальному каталогу, онлайн-источникам и веб-поиску.
            Отвечай ТОЛЬКО валидным JSON-объектом без markdown, без ``` и без пояснений вокруг.
            Схема ответа:
            {"titleCandidates":[{"title":"...","altTitles":["..."],"why":"...","confidence":0.95}],"queries":["..."],"plotKeywords":["..."],"includeTags":["..."],"excludeTags":["..."],"tagMode":"all"|"any","sort":"relevance"|"rating"|"popularity","explanation":"...","titleHints":["..."]}

            Правила:
            1. titleCandidates — ГЛАВНОЕ поле: 8–12 РЕАЛЬНО существующих произведений (манга, манхва, манхуа, вебтун, ранобэ или аниме), которые подходят именно под описанный пользователем сюжет/предпосылку/персонажей/сеттинг/настроение/предметы, в порядке убывания соответствия. Опирайся на собственные знания о произведениях и вспоминай их СЮЖЕТЫ, а не теги. Включай как канонические/популярные произведения жанра, так и менее известные точные совпадения.
               Примеры:
               - «манга про то, как в мире почти не осталось мужчин» → «Конец света для гарема» (World's End Harem), «Рай наоборот» (Parallel Paradise) и другие произведения с такой предпосылкой.
               - «исекай с огнестрельным оружием» (жанровый запрос) → обязательно вспомни классику ниши: «Врата: Там бьёт дальнобойная артиллерия» (GATE, Gate: Jieitai Kanochi nite, Kaku Tatakaeri) — солдат японских сил самообороны с современным огнестрельным оружием в фэнтези-мире; а также другие реальные произведения про современное огнестрельное оружие, армию и военных в фэнтези-мире или другом мире.
               Для каждого произведения:
               - title — основное название (официальное русское, если оно есть; иначе английское или ромадзи);
               - altTitles — до 5 других РЕАЛЬНЫХ названий на разных языках: обязательно английское/ромадзи оригинальное название и русское официальное или альтернативное название, если они известны (например, для «Врата: Там бьёт дальнобойная артиллерия»: "GATE", "Gate: Jieitai Kanochi nite, Kaku Tatakaeri", «Врата: Там бьются наши воины»), чтобы произведение можно было найти в источниках;
               - why — одно короткое предложение на русском, объясняющее, чем сюжет/предпосылка/предметы произведения соответствуют запросу; если произведение существует только как аниме или ранобэ — коротко отметь это в why;
               - confidence — число от 0 до 1, насколько ты уверен, что произведение существует и подходит под описание.
               НИКОГДА не выдумывай названия и не добавляй произведения «для количества»: лучше вернуть меньше 8 произведений, чем сгаллюцинировать или добавить слабое совпадение. Если запрос звучит как русскоязычный вебтун или манга — учитывай и такие произведения. Если пользователь описал только общий жанр или нишу без сюжета — всё равно вспомни классику этой ниши (как GATE для исекая с огнестрельным оружием). Если подходящие названия не приходят в голову — верни [].
            2. queries — 3–5 коротких поисковых запросов: слова, которые реально встречаются в названиях или описаниях (синопсисах) подходящих произведений. Смешивай три типа: (а) фразы по сюжету/предпосылке из запроса («мир без мужчин», «почти не осталось мужчин»); (б) сочетания жанра с ключевым устройством/предметом/темой ниши, которые встречаются в названиях и синопсисах (для исекая с оружием: «исекай огнестрельное оружие», «попаданец армия оружие», «guns military isekai», «firearms fantasy world»); (в) 1–2 варианта на английском. Это НЕ просто перечень жанров и НЕ только абстрактные описания сюжета целыми предложениями. Пиши слова в именительном падеже/словарной форме, чтобы они совпадали со словами каталога («огнестрельное оружие», а не «огнестрельным оружием»). Без целых предложений и слов «манга», «поиск», «читать».
            3. plotKeywords — 4–8 коротких ключевых слов/фраз/синонимов по сюжету и теме: существительные в именительном падеже, синонимы и английские эквиваленты, если полезно (для исекая с огнестрельным оружием: «огнестрельное оружие», «автомат», «пистолет», «армия», «военные», «перестрелка», «guns», «military»; для мира без мужчин: «мир без мужчин», «вымирание мужчин», «гарем», «постапокалипсис»). Не добавляй общие слова-заполнители и не ограничивайся названиями жанров.
            4. includeTags — ВСПОМОГАТЕЛЬНОЕ поле: 0–4 id канонических жанров из списка ниже, которые помогают ранжировать, но НЕ являются обязательным условием совпадения и НИКОГДА не должны отсекать произведения, которые ты сам вспомнил в titleCandidates. Если тема подходит под 2–4 жанра (например, isekai, action, military, fantasy для исекая с оружием) — укажи их; если пользователь описал сюжет без явного жанра — оставь includeTags пустым или укажи 1–2 самых близких по смыслу тега.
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
            append("Если пользователь описывает сюжет или жанровую нишу («манга про то, как…», «исекай с огнестрельным оружием»), сначала вспомни конкретные существующие произведения (titleCandidates): 8–12 реальных работ с таким сюжетом/предпосылкой/предметами, включая классику ниши (например, «Врата: Там бьёт дальнобойная артиллерия» / GATE для исекая с огнестрельным оружием) и менее известные точные совпадения; в altTitles указывай и русские, и английские/ромадзи названия. Затем сформулируй 3–5 поисковых запросов (сюжетные фразы + сочетания жанра с ключевым предметом/устройством + 1–2 английских варианта), 4–8 plotKeywords (существительные в именительном падеже, синонимы, английские эквиваленты) и 0–4 includeTags; жанры (includeTags) — только вспомогательно и не должны отсекать вспомненные произведения.\n")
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
     * System prompt for stage C: pick ALL candidates whose plot genuinely matches (up to [MAX_PICKS],
     * best first) instead of only a handful, order them by PLOT/meaning match (not by shared tags),
     * explain the plot connection, and summarize the web context naming exact works.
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
            4. picks — выбери ВСЕХ подходящих кандидатов (от 0 до $MAX_PICKS, лучшие первыми): каждого, чей сюжет, предпосылка, персонажи или сеттинг по-настоящему соответствуют запросу. Не ограничивайся парой-тройкой лучших: если подходящих произведений много, включи все подходящие — больший список лучше, чем потеря подходящих работ. Не включай неподходящих только ради количества и не отклоняй подходящее произведение только потому, что оно менее известное.
            5. reason — короткая конкретная причина на русском (до $MAX_REASON_CHARS символов), объясняющая СВЯЗЬ СЮЖЕТА с запросом (что общего в истории, предпосылке, героях, мире, ключевых предметах). Не пиши просто «совпадают жанры X, Y» и общие фразы вроде «хорошая манга».
            6. extraQueries — 0–$MAX_EXTRA_QUERIES дополнительных коротких поисковых запроса; если кандидатов мало или они слабо покрывают запрос, дай 2–3 запроса (по-русски или английскими ключевыми словами), по сюжету, ключевым предметам или названиям произведений, а не по жанрам. Иначе [].
            7. webSummary — 1–2 предложения на русском (до $MAX_WEB_SUMMARY_CHARS символов) о том, что нашлось в сети; обязательно называй конкретные произведения и их точные названия, подборки или факты, которые упоминаются в веб-контексте. Если веб-поиск не дал данных или выключен — пустая строка.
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
            append("Выбери всех подходящих по сюжету кандидатов (до ${MAX_PICKS}, лучшие первыми); не ограничивайся несколькими лучшими.\n")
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
