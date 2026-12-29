//! Curated canonical tag dictionary, Russian labels and normalization.
//!
//! Normalization: lowercase, `ё` -> `е`, keep only Unicode alphanumeric
//! characters (spaces, `_`, `-`, punctuation are dropped). A raw tag matches a
//! canonical tag when its normalized title or key equals an alias.

use std::collections::HashMap;
use std::sync::OnceLock;

use serde::Serialize;

#[derive(Debug, Clone, Copy)]
pub struct TagDef {
    pub id: &'static str,
    pub label: &'static str,
    pub aliases: &'static [&'static str],
}

/// `tags.aliases` entry: `{"id":"isekai","label":"Исекай","aliases":[...]}`
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct TagAliasDto {
    pub id: &'static str,
    pub label: &'static str,
    pub aliases: Vec<String>,
}

/// Curated canonical dictionary (89 tags). Ids are lowercase latin slugs.
/// Every required id from CONTRACTS.md is present.
///
/// New aliases are appended at the end of existing alias lists on purpose: the
/// bridge matches native tags by iterating aliases in order (earlier aliases
/// win), so existing mappings keep their precedence.
pub const TAGS: &[TagDef] = &[
    TagDef { id: "isekai", label: "Исекай", aliases: &["Isekai", "Исекай", "Исэкай", "異世界", "isekai", "Isekai Tensei", "Попаданец", "В другом мире", "Other World", "Another World"] },
    TagDef { id: "fantasy", label: "Фэнтези", aliases: &["Fantasy", "Фэнтези", "Фентези", "ファンタジー", "Героическое фэнтези", "Heroic Fantasy"] },
    TagDef { id: "romance", label: "Романтика", aliases: &["Romance", "Романтика", "Романтические отношения", "Love Story", "ラブストーリー", "Любовный роман"] },
    TagDef { id: "adventure", label: "Приключения", aliases: &["Adventure", "Adventures", "Приключения", "冒险", "冒険"] },
    TagDef { id: "action", label: "Экшен", aliases: &["Action", "Экшен", "Экшн", "Боевик", "アクション"] },
    TagDef { id: "comedy", label: "Комедия", aliases: &["Comedy", "Комедия", "Юмор", "ギャグ", "コメディ", "Элементы юмора", "Элементы комедии"] },
    TagDef { id: "drama", label: "Драма", aliases: &["Drama", "Драма", "Драмы", "ドラマ"] },
    TagDef { id: "slice-of-life", label: "Повседневность", aliases: &["Slice of Life", "Slice-of-Life", "SliceOfLife", "Повседневность", "Быт", "日常"] },
    TagDef { id: "harem", label: "Гарем", aliases: &["Harem", "Гарем", "ハーレム", "Обратный гарем", "Мужской гарем", "Reverse Harem"] },
    TagDef { id: "ecchi", label: "Этти", aliases: &["Ecchi", "Этти", "Эчи", "エッチ"] },
    TagDef { id: "erotica", label: "Эротика", aliases: &["Эротика", "Erotica", "Эротикa", "Эротический", "Эротическое", "Smut", "Смут"] },
    TagDef { id: "adult", label: "18+", aliases: &["Adult", "18+", "Взрослое", "NSFW", "Adult Content", "18 плюс", "Взрослый", "Взрослая"] },
    TagDef { id: "hentai", label: "Хентай", aliases: &["Hentai", "Хентай", "ヘンタイ", "Hentai Manga"] },
    TagDef { id: "yaoi", label: "Яой", aliases: &["Yaoi", "Яой", "BL", "Boys Love", "Boys' Love", "やおい", "Сёнэн-ай", "Сенен-ай", "Shounen Ai", "Shounen-Ai"] },
    TagDef { id: "yuri", label: "Юри", aliases: &["Yuri", "Юри", "GL", "Girls Love", "Girls' Love", "百合", "Сёдзё-ай", "Седзе-ай", "Shoujo Ai", "Shoujo-Ai"] },
    TagDef { id: "shounen", label: "Сёнэн", aliases: &["Shounen", "Shonen", "Сёнэн", "Сенэн", "Сёнен", "少年"] },
    TagDef { id: "shoujo", label: "Сёдзё", aliases: &["Shoujo", "Shojo", "Сёдзё", "Седзё", "Сёдзе", "少女", "Shoujo(G)"] },
    TagDef { id: "seinen", label: "Сэйнэн", aliases: &["Seinen", "Сэйнэн", "Сейнэн", "青年", "Сейнен", "Сэйнен"] },
    TagDef { id: "josei", label: "Дзёсэй", aliases: &["Josei", "Дзёсэй", "Дзейсэй", "女性", "Дзёсей", "Josei(W)"] },
    TagDef { id: "supernatural", label: "Сверхъестественное", aliases: &["Supernatural", "Сверхъестественное", "Мистика", "超自然", "Youkai", "Ёкаи", "Екаи"] },
    TagDef { id: "mystery", label: "Тайна", aliases: &["Mystery", "Тайна", "Загадка", "ミステリー"] },
    TagDef { id: "horror", label: "Ужасы", aliases: &["Horror", "Ужасы", "ホラー"] },
    TagDef { id: "sci-fi", label: "Научная фантастика", aliases: &["Sci-Fi", "SciFi", "Science Fiction", "Научная фантастика", "Фантастика", "SF"] },
    TagDef { id: "mecha", label: "Меха", aliases: &["Mecha", "Меха", "Мехи", "Mech", "ロボット", "Роботы"] },
    TagDef { id: "school", label: "Школа", aliases: &["School", "Школа", "Школьная жизнь", "School Life", "学園", "Школьники"] },
    TagDef { id: "magic", label: "Магия", aliases: &["Magic", "Магия", "Волшебство", "Mahou", "魔法", "Волшебники / маги", "Волшебники"] },
    TagDef { id: "demons", label: "Демоны", aliases: &["Demons", "Демоны", "Демон", "Дьяволы", "悪魔", "Демонесса"] },
    TagDef { id: "monsters", label: "Монстры", aliases: &["Monsters", "Монстры", "Монстр", "怪物", "Монстродевушки", "Monster Girls"] },
    TagDef { id: "reincarnation", label: "Перерождение", aliases: &["Reincarnation", "Перерождение", "Реинкарнация", "Возрождение", "転生", "Transmigration", "Переселение"] },
    TagDef { id: "system", label: "Система", aliases: &["System", "Система", "Игровая система", "Game System", "システム", "ЛитРПГ", "ЛитRPG", "LitRPG"] },
    TagDef { id: "martial-arts", label: "Боевые искусства", aliases: &["Martial Arts", "Боевые искусства", "Единоборства", "Ушу", "武術", "功夫"] },
    TagDef { id: "historical", label: "Историческое", aliases: &["Historical", "Историческое", "История", "History", "時代物", "Исторический"] },
    TagDef { id: "psychological", label: "Психологическое", aliases: &["Psychological", "Психологическое", "Психология", "サイコ"] },
    TagDef { id: "thriller", label: "Триллер", aliases: &["Thriller", "Триллер", "サスペンス"] },
    TagDef { id: "sports", label: "Спорт", aliases: &["Sports", "Sport", "Спорт", "スポーツ"] },
    TagDef { id: "music", label: "Музыка", aliases: &["Music", "Музыка", "Musical", "Idol", "Idols", "Айдолы", "音楽"] },
    TagDef { id: "cooking", label: "Кулинария", aliases: &["Cooking", "Кулинария", "Еда", "Food", "Foodie", "Гастрономия", "料理"] },
    TagDef { id: "villainess", label: "Злодейка", aliases: &["Villainess", "Злодейка", "Злодейки", "悪役令嬢", "Villainess Noble Girls"] },
    TagDef { id: "time-travel", label: "Путешествие во времени", aliases: &["Time Travel", "Time-Travel", "Путешествие во времени", "タイムリープ", "Time Loop", "Петля времени"] },
    TagDef { id: "military", label: "Военное", aliases: &["Military", "Военное", "Армия", "Война", "War", "戦争", "Военные", "Военный"] },
    TagDef { id: "post-apocalyptic", label: "Постапокалипсис", aliases: &["Post-Apocalyptic", "Post Apocalyptic", "Постапокалипсис", "Апокалипсис", "Post-Apocalypse", "Постапокалиптика", "Постапокалиптическое", "Апокалиптический"] },
    TagDef { id: "vampire", label: "Вампиры", aliases: &["Vampire", "Vampires", "Вампиры", "Вампир", "ヴァンパイア"] },
    TagDef { id: "detective", label: "Детектив", aliases: &["Detective", "Детектив", "Расследование", "探偵"] },
    TagDef { id: "tragedy", label: "Трагедия", aliases: &["Tragedy", "Трагедия", "Трагическое", "悲劇"] },
    TagDef { id: "gender-bender", label: "Смена пола", aliases: &["Gender Bender", "Gender-Bender", "GenderBender", "Смена пола", "Гендерная интрига", "Gender Swap"] },
    TagDef { id: "webtoon", label: "Вебтун", aliases: &["Webtoon", "Webtoons", "Вебтун", "Веб-тун", "웹툰", "Web Comic", "Webcomic", "Веб-комикс", "Веб", "Long Strip", "Longstrip", "Лонгстрип"] },
    TagDef { id: "manhwa", label: "Манхва", aliases: &["Manhwa", "Манхва", "Korean Manhwa"] },
    TagDef { id: "manhua", label: "Маньхуа", aliases: &["Manhua", "Маньхуа", "Манхуа", "Chinese Manhua"] },
    TagDef { id: "oneshot", label: "Ваншот", aliases: &["Oneshot", "One-shot", "One Shot", "Ваншот", "Однотомник", "読み切り"] },
    TagDef { id: "mature", label: "Для взрослых", aliases: &["Mature", "Для взрослых", "Mature Content"] },
    TagDef { id: "game", label: "Игры", aliases: &["Game", "Games", "Video Game", "Video Games", "Игры", "Видеоигры", "ゲーム", "Игра", "Игровые элементы", "Геймеры", "Gamers"] },
    TagDef { id: "medical", label: "Медицина", aliases: &["Medical", "Медицина", "Медицинское", "Врачи", "Doctor", "Doctors"] },
    TagDef { id: "police", label: "Полиция", aliases: &["Police", "Полиция", "Копы", "Police Officer"] },
    TagDef { id: "ninja", label: "Ниндзя", aliases: &["Ninja", "Ninjas", "Ниндзя", "Нинджи", "忍者"] },
    TagDef { id: "samurai", label: "Самураи", aliases: &["Samurai", "Самураи", "Самурай", "侍"] },
    TagDef { id: "pirate", label: "Пираты", aliases: &["Pirate", "Pirates", "Пираты", "Пират", "海賊"] },
    TagDef { id: "virtual-reality", label: "Виртуальная реальность", aliases: &["Virtual Reality", "VR", "Виртуальная реальность", "VRMMO", "VRMMORPG", "Виртуальный мир"] },
    TagDef { id: "survival", label: "Выживание", aliases: &["Survival", "Выживание", "サバイバル"] },
    TagDef { id: "cultivation", label: "Культивация", aliases: &["Cultivation", "Культивация", "Сянься", "Xianxia", "Wuxia", "Уся", "修仙", "Культивирование", "Xuanhuan", "Сюаньхуань"] },
    TagDef { id: "regression", label: "Регрессия", aliases: &["Regression", "Регрессия", "Возврат в прошлое", "Returner", "Регрессор"] },
    TagDef { id: "academy", label: "Академия", aliases: &["Academy", "Академия", "Магическая академия", "Magic Academy", "Академия магии"] },
    TagDef { id: "nobility", label: "Аристократия", aliases: &["Nobility", "Аристократия", "Знать", "Аристократ", "Aristocracy", "Noble"] },
    TagDef { id: "royalty", label: "Королевская семья", aliases: &["Royalty", "Королевская семья", "Принц", "Принцесса", "Prince", "Princess", "Король", "King", "Royal", "Royal Family"] },
    TagDef { id: "cyberpunk", label: "Киберпанк", aliases: &["Cyberpunk", "Киберпанк", "サイバーパンク"] },
    TagDef { id: "space", label: "Космос", aliases: &["Space", "Космос", "Космическое", "Space Opera", "Космическая опера"] },
    TagDef { id: "aliens", label: "Пришельцы", aliases: &["Aliens", "Alien", "Пришельцы", "Инопланетяне", "Чужие"] },
    TagDef { id: "zombies", label: "Зомби", aliases: &["Zombies", "Zombie", "Зомби", "ゾンビ"] },
    TagDef { id: "ghosts", label: "Призраки", aliases: &["Ghosts", "Ghost", "Призраки", "Призрак", "Духи", "Spirits"] },
    TagDef { id: "otome", label: "Отомэ", aliases: &["Otome", "Отомэ", "Otome Game", "Отомэ-игра", "乙女"] },
    TagDef { id: "philosophical", label: "Философское", aliases: &["Philosophical", "Философское", "Философия", "Philosophy"] },
    TagDef { id: "yandere", label: "Яндэрэ", aliases: &["Yandere", "Яндэрэ", "Яндере", "ヤンデレ"] },
    TagDef { id: "tsundere", label: "Цундэрэ", aliases: &["Tsundere", "Цундэрэ", "Цундере", "ツンデレ"] },
    TagDef { id: "parody", label: "Пародия", aliases: &["Пародия", "Parody", "パロディ"] },
    TagDef { id: "noir", label: "Нуар", aliases: &["Нуар", "Noir", "ノワール"] },
    TagDef { id: "crime", label: "Криминал", aliases: &["Криминал", "Crime", "Криминальный", "犯罪"] },
    TagDef { id: "doujinshi", label: "Додзинси", aliases: &["Додзинси", "Doujinshi", "Доджинши", "同人誌"] },
    TagDef { id: "yonkoma", label: "Ёнкома", aliases: &["Ёнкома", "Енкома", "Yonkoma", "4-Koma", "4 Koma", "4koma", "4コマ"] },
    TagDef { id: "murim", label: "Мурим", aliases: &["Мурим", "Murim", "무협"] },
    TagDef { id: "magical-girls", label: "Махо-сёдзё", aliases: &["Махо-сёдзё", "Махо-сёдзе", "Махо-седзе", "Mahou Shoujo", "Magical Girls", "Magical Girl", "Девочки-волшебницы", "魔法少女"] },
    TagDef { id: "superhero", label: "Супергерои", aliases: &["Супергерои", "Superhero", "Superheroes", "Super Hero", "Super-Hero"] },
    TagDef { id: "super-power", label: "Суперсила", aliases: &["Суперсила", "Супер сила", "Суперспособности", "Super Power", "Superpower", "Superpowers"] },
    TagDef { id: "dementia", label: "Безумие", aliases: &["Безумие", "Dementia", "Madness", "Insanity"] },
    TagDef { id: "steampunk", label: "Стимпанк", aliases: &["Стимпанк", "Steampunk"] },
    TagDef { id: "dystopia", label: "Антиутопия", aliases: &["Антиутопия", "Dystopia", "Антиутопический"] },
    TagDef { id: "kodomo", label: "Кодомо", aliases: &["Кодомо", "Kodomo", "Kids", "Для детей", "Детское"] },
    TagDef { id: "colored", label: "В цвете", aliases: &["В цвете", "Цветное", "Цветной", "Полноцветный", "Full Color", "Colored", "Official Colored", "Fan Colored", "Partially Colored", "Partially Colored Webtoon"] },
    TagDef { id: "mafia", label: "Мафия", aliases: &["Мафия", "Mafia"] },
    TagDef { id: "revenge", label: "Месть", aliases: &["Месть", "Revenge"] },
    TagDef { id: "gyaru", label: "Гяру", aliases: &["Гяру", "Gyaru", "ギャル"] },
];

/// Normalize a raw tag string: lowercase, `ё` -> `е`, keep Unicode
/// alphanumerics only.
pub fn normalize_tag(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        for lower in ch.to_lowercase() {
            let c = if lower == 'ё' { 'е' } else { lower };
            if c.is_alphanumeric() {
                out.push(c);
            }
        }
    }
    out
}

fn alias_map() -> &'static HashMap<String, &'static str> {
    static MAP: OnceLock<HashMap<String, &'static str>> = OnceLock::new();
    MAP.get_or_init(|| {
        let mut map: HashMap<String, &'static str> = HashMap::new();
        for tag in TAGS {
            for raw in std::iter::once(tag.id)
                .chain(std::iter::once(tag.label))
                .chain(tag.aliases.iter().copied())
            {
                let norm = normalize_tag(raw);
                if !norm.is_empty() {
                    // First definition wins; unit tests assert there are no
                    // cross-tag collisions.
                    map.entry(norm).or_insert(tag.id);
                }
            }
        }
        map
    })
}

/// Look up an already normalized string in the alias dictionary.
pub fn lookup_normalized(normalized: &str) -> Option<&'static str> {
    alias_map().get(normalized).copied()
}

/// Canonicalize a single raw string (alias, id, or Russian/romaji label).
pub fn canonicalize_str(raw: &str) -> Option<&'static str> {
    let norm = normalize_tag(raw);
    if norm.is_empty() {
        None
    } else {
        lookup_normalized(&norm)
    }
}

/// Canonicalize `(rawTitle, rawKey)`: the normalized title is checked first,
/// then the normalized key.
pub fn canonicalize_tag(raw_title: &str, raw_key: &str) -> Option<&'static str> {
    canonicalize_str(raw_title).or_else(|| canonicalize_str(raw_key))
}

/// Resolve a filter tag (usually a canonical id, but aliases and mixed case
/// are accepted). Known tags map to their canonical id; unknown non-empty
/// strings fall back to the normalized form so they can never match anything
/// (the item side only ever contains canonical ids). Empty values are ignored.
pub fn resolve_filter_tag(raw: &str) -> Option<String> {
    let norm = normalize_tag(raw);
    if norm.is_empty() {
        None
    } else {
        Some(match lookup_normalized(&norm) {
            Some(id) => id.to_string(),
            None => norm,
        })
    }
}

/// Look up a dictionary entry by canonical id.
pub fn tag_by_id(id: &str) -> Option<&'static TagDef> {
    TAGS.iter().find(|t| t.id == id)
}

/// Build the `tags.aliases` payload.
pub fn alias_entries() -> Vec<TagAliasDto> {
    TAGS.iter()
        .map(|tag| {
            let mut aliases: Vec<String> = tag.aliases.iter().map(|a| a.to_string()).collect();
            let id_norm = normalize_tag(tag.id);
            if !aliases.iter().any(|a| normalize_tag(a) == id_norm) {
                aliases.push(tag.id.to_string());
            }
            TagAliasDto {
                id: tag.id,
                label: tag.label,
                aliases,
            }
        })
        .collect()
}

/// Stable FNV-1a fingerprint of the curated dictionary (ids, labels and aliases
/// in declaration order). The storage layer compares it with the value persisted
/// in the `meta` table and rebuilds `series_tags` when the dictionary changes,
/// so newly added tags/aliases work on an already-indexed catalog immediately.
pub fn dictionary_fingerprint() -> String {
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    let mut feed = |bytes: &[u8]| {
        for byte in bytes {
            hash ^= *byte as u64;
            hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
        }
    };
    feed(b"mangalume-tags-v1");
    for tag in TAGS {
        feed(&[0x1f]);
        feed(tag.id.as_bytes());
        feed(&[0x1e]);
        feed(tag.label.as_bytes());
        for alias in tag.aliases {
            feed(&[0x1d]);
            feed(alias.as_bytes());
        }
    }
    format!("{hash:016x}")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    const REQUIRED: &[&str] = &[
        "isekai", "fantasy", "romance", "adventure", "action", "comedy", "drama", "slice-of-life",
        "harem", "ecchi", "erotica", "adult", "hentai", "yaoi", "yuri", "shounen", "shoujo", "seinen", "josei",
        "supernatural", "mystery", "horror", "sci-fi", "mecha", "school", "magic", "demons",
        "monsters", "reincarnation", "system", "martial-arts", "historical", "psychological",
        "thriller", "sports", "music", "cooking", "villainess", "time-travel", "military",
        "post-apocalyptic", "vampire", "detective", "tragedy", "gender-bender", "webtoon",
        "manhwa", "manhua", "oneshot", "mature", "parody", "crime", "doujinshi", "yonkoma",
        "magical-girls", "superhero", "super-power", "kodomo", "colored", "mafia", "revenge", "gyaru",
    ];

    #[test]
    fn dictionary_size_and_required_ids() {
        assert!(TAGS.len() >= 50, "dictionary too small: {}", TAGS.len());
        assert!(alias_entries().len() >= 50);
        for id in REQUIRED {
            assert!(tag_by_id(id).is_some(), "missing required tag: {id}");
        }
    }

    #[test]
    fn tag_ids_are_unique_lowercase_slugs() {
        let mut seen = std::collections::HashSet::new();
        for tag in TAGS {
            assert!(seen.insert(tag.id), "duplicate id: {}", tag.id);
            assert!(!tag.id.is_empty());
            assert!(
                tag.id.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-'),
                "id is not a lowercase latin slug: {}",
                tag.id
            );
            assert!(!tag.id.starts_with('-') && !tag.id.ends_with('-') && !tag.id.contains("--"));
            assert!(!tag.label.trim().is_empty(), "empty label for {}", tag.id);
            assert!(tag.label.chars().any(|c| ('\u{0400}'..='\u{04FF}').contains(&c) || tag.id == "adult"),
                "label without Cyrillic for {}: {}", tag.id, tag.label);
            assert!(!tag.aliases.is_empty(), "no aliases for {}", tag.id);
        }
    }

    #[test]
    fn aliases_do_not_collide_across_tags() {
        let mut owner: HashMap<String, &'static str> = HashMap::new();
        let mut collisions = Vec::new();
        for tag in TAGS {
            let mut local = std::collections::HashSet::new();
            for raw in std::iter::once(tag.id).chain(tag.aliases.iter().copied()) {
                let norm = normalize_tag(raw);
                if norm.is_empty() || !local.insert(norm.clone()) {
                    continue;
                }
                if let Some(prev) = owner.insert(norm.clone(), tag.id) {
                    if prev != tag.id {
                        collisions.push(format!("{norm:?}: {prev} vs {}", tag.id));
                    }
                }
            }
        }
        assert!(collisions.is_empty(), "alias collisions: {collisions:?}");
    }

    #[test]
    fn normalization_rules() {
        assert_eq!(normalize_tag("Isekai"), "isekai");
        assert_eq!(normalize_tag("  Slice of Life!  "), "sliceoflife");
        assert_eq!(normalize_tag("Slice_of-Life"), "sliceoflife");
        assert_eq!(normalize_tag("Сёдзё"), "седзе");
        assert_eq!(normalize_tag("СЁДЗЁ"), "седзе");
        assert_eq!(normalize_tag("Ёжик-Ёж"), "ежикеж");
        assert_eq!(normalize_tag("18+"), "18");
        assert_eq!(normalize_tag("異世界"), "異世界");
        assert_eq!(normalize_tag("Boys' Love"), "boyslove");
        assert_eq!(normalize_tag("___---!!! "), "");
        assert_eq!(normalize_tag(""), "");
        assert_eq!(normalize_tag("Научная фантастика"), "научнаяфантастика");
    }

    #[test]
    fn canonicalize_by_title_key_and_aliases() {
        assert_eq!(canonicalize_tag("Isekai", ""), Some("isekai"));
        assert_eq!(canonicalize_tag("Исекай", ""), Some("isekai"));
        assert_eq!(canonicalize_tag("異世界", ""), Some("isekai"));
        assert_eq!(canonicalize_tag("ISEKAI!", ""), Some("isekai"));
        assert_eq!(canonicalize_tag("", "Isekai"), Some("isekai"));
        assert_eq!(canonicalize_tag("Some Unknown", "isekai"), Some("isekai"));
        assert_eq!(canonicalize_tag("Slice of Life", ""), Some("slice-of-life"));
        assert_eq!(canonicalize_tag("", "slice_of_life"), Some("slice-of-life"));
        assert_eq!(canonicalize_tag("Сёдзё", ""), Some("shoujo"));
        assert_eq!(canonicalize_tag("Boys Love", ""), Some("yaoi"));
        assert_eq!(canonicalize_tag("Sci-Fi", ""), Some("sci-fi"));
        assert_eq!(canonicalize_tag("Научная фантастика", ""), Some("sci-fi"));
        assert_eq!(canonicalize_tag("Фэнтези", ""), Some("fantasy"));
        assert_eq!(canonicalize_tag("Фентези", ""), Some("fantasy"));
        assert_eq!(canonicalize_tag("Гарем", ""), Some("harem"));
        assert_eq!(canonicalize_tag("18+", ""), Some("adult"));
        assert_eq!(canonicalize_tag("Adult", ""), Some("adult"));
        assert_eq!(canonicalize_tag("Mature", ""), Some("mature"));
        assert_eq!(canonicalize_tag("Неизвестный тег", ""), None);
        assert_eq!(canonicalize_tag("", ""), None);
        // The key is only consulted when the title does not match.
        assert_eq!(canonicalize_tag("Action", "isekai"), Some("action"));
        // Unknown title, known key.
        assert_eq!(canonicalize_tag("Unknown", "romance"), Some("romance"));
    }

    #[test]
    fn filter_tag_resolution() {
        assert_eq!(resolve_filter_tag("isekai").as_deref(), Some("isekai"));
        assert_eq!(resolve_filter_tag("Isekai").as_deref(), Some("isekai"));
        assert_eq!(resolve_filter_tag("Slice_of-Life").as_deref(), Some("slice-of-life"));
        assert_eq!(resolve_filter_tag("Неизвестный Тег!").as_deref(), Some("неизвестныйтег"));
        assert_eq!(resolve_filter_tag("   "), None);
        assert_eq!(resolve_filter_tag("!!!"), None);
    }

    #[test]
    fn erotica_tag_present_with_ru_label_aliases_and_no_ecchi_collision() {
        let erotica = tag_by_id("erotica").expect("erotica tag must exist");
        assert_eq!(erotica.label, "Эротика");
        // The user-visible Russian label, English tag names and the RU source spellings all resolve to erotica.
        for raw in [
            "Эротика", "эротика", "ЭРОТИКА", "Эротикa", "Erotica", "erotica", "Smut", "smut", "Смут",
            "Эротический", "Эротическое",
        ] {
            assert_eq!(canonicalize_str(raw), Some("erotica"), "raw tag {raw:?}");
        }
        // Filter values in any case/spelling resolve to the canonical id.
        for raw in ["Эротика", "Erotica", "Smut", "erotica"] {
            assert_eq!(resolve_filter_tag(raw).as_deref(), Some("erotica"), "filter tag {raw:?}");
        }
        // The alias list exposed to the app contains the Russian label and Smut so the bridge can map
        // native tags on both RU-titled sources (SEIMANGA, MANGACHAN, READMANGA_RU...) and English-titled RU
        // mirrors (XCOMIC_RU, MANGABALL_RU).
        let entry = alias_entries().into_iter().find(|e| e.id == "erotica").expect("erotica entry");
        assert_eq!(entry.label, "Эротика");
        for expected in ["Эротика", "Erotica", "Smut"] {
            assert!(entry.aliases.iter().any(|a| a == expected), "erotica aliases missing {expected}: {:?}", entry.aliases);
        }
        assert!(entry.aliases.iter().any(|a| a.eq_ignore_ascii_case("erotica")), "erotica id missing: {:?}", entry.aliases);
        assert!(entry.aliases.iter().all(|a| canonicalize_str(a) == Some("erotica")));
        // Ecchi stays a separate genre and must not be swallowed by erotica.
        assert_eq!(canonicalize_str("Этти"), Some("ecchi"));
        assert_eq!(canonicalize_str("Ecchi"), Some("ecchi"));
        assert_eq!(canonicalize_str("Эчи"), Some("ecchi"));
        assert_ne!(canonicalize_str("Этти"), Some("erotica"));
        // Existing genres keep working.
        assert_eq!(canonicalize_tag("Isekai", ""), Some("isekai"));
        assert_eq!(canonicalize_tag("Исэкай", ""), Some("isekai"));
        assert_eq!(canonicalize_tag("Фэнтези", ""), Some("fantasy"));
        assert_eq!(canonicalize_tag("Научная фантастика", ""), Some("sci-fi"));
    }

    #[test]
    fn ru_native_source_spellings_resolve_to_canonical_ids() {
        // Native tag titles observed on RU parsers (docs/CATALOG_DEEP_AUDIT.md, allTagTitles).
        let cases: &[(&str, Option<&str>)] = &[
            ("Постапокалиптика", Some("post-apocalyptic")),
            ("Героическое фэнтези", Some("fantasy")),
            ("Дзёсей", Some("josei")),
            ("Josei(W)", Some("josei")),
            ("Сейнен", Some("seinen")),
            ("Shoujo(G)", Some("shoujo")),
            ("Обратный Гарем", Some("harem")),
            ("Reverse Harem", Some("harem")),
            ("Сёдзё-ай", Some("yuri")),
            ("Shoujo Ai", Some("yuri")),
            ("Сёнэн-ай", Some("yaoi")),
            ("Shounen Ai", Some("yaoi")),
            ("Любовный роман", Some("romance")),
            ("Элементы юмора", Some("comedy")),
            ("18 плюс", Some("adult")),
            ("Игра", Some("game")),
            ("Игровые элементы", Some("game")),
            ("ЛитРПГ", Some("system")),
            ("ЛитRPG", Some("system")),
            ("Военные", Some("military")),
            ("Культивирование", Some("cultivation")),
            ("Xuanhuan", Some("cultivation")),
            ("Youkai", Some("supernatural")),
            ("Роботы", Some("mecha")),
            ("Школьники", Some("school")),
            ("Волшебники / маги", Some("magic")),
            ("Демонесса", Some("demons")),
            ("Монстродевушки", Some("monsters")),
            ("Monster Girls", Some("monsters")),
            ("Веб", Some("webtoon")),
            ("Web Comic", Some("webtoon")),
            ("Webcomic", Some("webtoon")),
            ("Веб-комикс", Some("webtoon")),
            ("Long Strip", Some("webtoon")),
            ("Royal Family", Some("royalty")),
            ("Пародия", Some("parody")),
            ("Parody", Some("parody")),
            ("Нуар", Some("noir")),
            ("Криминал", Some("crime")),
            ("Crime", Some("crime")),
            ("Додзинси", Some("doujinshi")),
            ("Doujinshi", Some("doujinshi")),
            ("Ёнкома", Some("yonkoma")),
            ("4-Koma", Some("yonkoma")),
            ("Мурим", Some("murim")),
            ("Махо-сёдзё", Some("magical-girls")),
            ("Magical Girls", Some("magical-girls")),
            ("Девочки-волшебницы", Some("magical-girls")),
            ("Супергерои", Some("superhero")),
            ("Superhero", Some("superhero")),
            ("Супер сила", Some("super-power")),
            ("Super Power", Some("super-power")),
            ("Безумие", Some("dementia")),
            ("Dementia", Some("dementia")),
            ("Стимпанк", Some("steampunk")),
            ("Антиутопия", Some("dystopia")),
            ("Кодомо", Some("kodomo")),
            ("Kids", Some("kodomo")),
            ("В цвете", Some("colored")),
            ("Full Color", Some("colored")),
            ("Полноцветный", Some("colored")),
            ("Мафия", Some("mafia")),
            ("Mafia", Some("mafia")),
            ("Месть", Some("revenge")),
            ("Revenge", Some("revenge")),
            ("Гяру", Some("gyaru")),
            ("Gyaru", Some("gyaru")),
            ("Smut", Some("erotica")),
            ("Эротика", Some("erotica")),
            // Unrelated native tags must not be mis-mapped.
            ("Кодомо доуши", None),
            ("Самурайский боевик", None),
        ];
        for (raw, expected) in cases {
            assert_eq!(canonicalize_str(raw), *expected, "raw tag {raw:?}");
        }
    }

    #[test]
    fn dictionary_fingerprint_is_stable_hex() {
        let a = dictionary_fingerprint();
        let b = dictionary_fingerprint();
        assert_eq!(a, b);
        assert_eq!(a.len(), 16);
        assert!(a.chars().all(|c| c.is_ascii_hexdigit()));
    }

    #[test]
    fn alias_entries_shape_and_isekai_example() {
        let entries = alias_entries();
        let isekai = entries.iter().find(|e| e.id == "isekai").expect("isekai entry");
        assert_eq!(isekai.label, "Исекай");
        for alias in ["Isekai", "Исекай", "異世界", "isekai"] {
            assert!(isekai.aliases.iter().any(|a| a == alias), "missing alias {alias}");
        }
        for entry in &entries {
            let id_norm = normalize_tag(entry.id);
            assert!(entry.aliases.iter().any(|a| normalize_tag(a) == id_norm), "id missing from aliases: {}", entry.id);
        }
        // Every listed alias resolves back to its own tag.
        for entry in &entries {
            for alias in &entry.aliases {
                assert_eq!(canonicalize_str(alias), Some(entry.id), "alias {alias:?} of {}", entry.id);
            }
        }
    }
}
