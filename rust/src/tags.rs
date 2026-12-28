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

/// Curated canonical dictionary (71 tags). Ids are lowercase latin slugs.
/// Every required id from CONTRACTS.md is present.
pub const TAGS: &[TagDef] = &[
    TagDef { id: "isekai", label: "Исекай", aliases: &["Isekai", "Исекай", "異世界", "isekai", "Isekai Tensei", "Попаданец", "В другом мире", "Other World", "Another World"] },
    TagDef { id: "fantasy", label: "Фэнтези", aliases: &["Fantasy", "Фэнтези", "Фентези", "ファンタジー"] },
    TagDef { id: "romance", label: "Романтика", aliases: &["Romance", "Романтика", "Романтические отношения", "Love Story", "ラブストーリー"] },
    TagDef { id: "adventure", label: "Приключения", aliases: &["Adventure", "Adventures", "Приключения", "冒险", "冒険"] },
    TagDef { id: "action", label: "Экшен", aliases: &["Action", "Экшен", "Экшн", "Боевик", "アクション"] },
    TagDef { id: "comedy", label: "Комедия", aliases: &["Comedy", "Комедия", "Юмор", "ギャグ", "コメディ"] },
    TagDef { id: "drama", label: "Драма", aliases: &["Drama", "Драма", "Драмы", "ドラマ"] },
    TagDef { id: "slice-of-life", label: "Повседневность", aliases: &["Slice of Life", "Slice-of-Life", "SliceOfLife", "Повседневность", "Быт", "日常"] },
    TagDef { id: "harem", label: "Гарем", aliases: &["Harem", "Гарем", "ハーレム"] },
    TagDef { id: "ecchi", label: "Этти", aliases: &["Ecchi", "Этти", "Эчи", "エッチ"] },
    TagDef { id: "adult", label: "18+", aliases: &["Adult", "18+", "Взрослое", "NSFW", "Adult Content"] },
    TagDef { id: "hentai", label: "Хентай", aliases: &["Hentai", "Хентай", "ヘンタイ", "Hentai Manga"] },
    TagDef { id: "yaoi", label: "Яой", aliases: &["Yaoi", "Яой", "BL", "Boys Love", "Boys' Love", "やおい"] },
    TagDef { id: "yuri", label: "Юри", aliases: &["Yuri", "Юри", "GL", "Girls Love", "Girls' Love", "百合"] },
    TagDef { id: "shounen", label: "Сёнэн", aliases: &["Shounen", "Shonen", "Сёнэн", "Сенэн", "Сёнен", "少年"] },
    TagDef { id: "shoujo", label: "Сёдзё", aliases: &["Shoujo", "Shojo", "Сёдзё", "Седзё", "Сёдзе", "少女"] },
    TagDef { id: "seinen", label: "Сэйнэн", aliases: &["Seinen", "Сэйнэн", "Сейнэн", "青年"] },
    TagDef { id: "josei", label: "Дзёсэй", aliases: &["Josei", "Дзёсэй", "Дзейсэй", "女性"] },
    TagDef { id: "supernatural", label: "Сверхъестественное", aliases: &["Supernatural", "Сверхъестественное", "Мистика", "超自然"] },
    TagDef { id: "mystery", label: "Тайна", aliases: &["Mystery", "Тайна", "Загадка", "ミステリー"] },
    TagDef { id: "horror", label: "Ужасы", aliases: &["Horror", "Ужасы", "ホラー"] },
    TagDef { id: "sci-fi", label: "Научная фантастика", aliases: &["Sci-Fi", "SciFi", "Science Fiction", "Научная фантастика", "Фантастика", "SF"] },
    TagDef { id: "mecha", label: "Меха", aliases: &["Mecha", "Меха", "Мехи", "Mech", "ロボット"] },
    TagDef { id: "school", label: "Школа", aliases: &["School", "Школа", "Школьная жизнь", "School Life", "学園"] },
    TagDef { id: "magic", label: "Магия", aliases: &["Magic", "Магия", "Волшебство", "Mahou", "魔法"] },
    TagDef { id: "demons", label: "Демоны", aliases: &["Demons", "Демоны", "Демон", "Дьяволы", "悪魔"] },
    TagDef { id: "monsters", label: "Монстры", aliases: &["Monsters", "Монстры", "Монстр", "怪物"] },
    TagDef { id: "reincarnation", label: "Перерождение", aliases: &["Reincarnation", "Перерождение", "Реинкарнация", "Возрождение", "転生"] },
    TagDef { id: "system", label: "Система", aliases: &["System", "Система", "Игровая система", "Game System", "システム"] },
    TagDef { id: "martial-arts", label: "Боевые искусства", aliases: &["Martial Arts", "Боевые искусства", "Единоборства", "Ушу", "武術", "功夫"] },
    TagDef { id: "historical", label: "Историческое", aliases: &["Historical", "Историческое", "История", "History", "時代物"] },
    TagDef { id: "psychological", label: "Психологическое", aliases: &["Psychological", "Психологическое", "Психология", "サイコ"] },
    TagDef { id: "thriller", label: "Триллер", aliases: &["Thriller", "Триллер", "サスペンス"] },
    TagDef { id: "sports", label: "Спорт", aliases: &["Sports", "Sport", "Спорт", "スポーツ"] },
    TagDef { id: "music", label: "Музыка", aliases: &["Music", "Музыка", "Musical", "Idol", "Idols", "Айдолы", "音楽"] },
    TagDef { id: "cooking", label: "Кулинария", aliases: &["Cooking", "Кулинария", "Еда", "Food", "Foodie", "Гастрономия", "料理"] },
    TagDef { id: "villainess", label: "Злодейка", aliases: &["Villainess", "Злодейка", "Злодейки", "悪役令嬢", "Villainess Noble Girls"] },
    TagDef { id: "time-travel", label: "Путешествие во времени", aliases: &["Time Travel", "Time-Travel", "Путешествие во времени", "タイムリープ", "Time Loop", "Петля времени"] },
    TagDef { id: "military", label: "Военное", aliases: &["Military", "Военное", "Армия", "Война", "War", "戦争"] },
    TagDef { id: "post-apocalyptic", label: "Постапокалипсис", aliases: &["Post-Apocalyptic", "Post Apocalyptic", "Постапокалипсис", "Апокалипсис", "Post-Apocalypse"] },
    TagDef { id: "vampire", label: "Вампиры", aliases: &["Vampire", "Vampires", "Вампиры", "Вампир", "ヴァンパイア"] },
    TagDef { id: "detective", label: "Детектив", aliases: &["Detective", "Детектив", "Расследование", "探偵"] },
    TagDef { id: "tragedy", label: "Трагедия", aliases: &["Tragedy", "Трагедия", "Трагическое", "悲劇"] },
    TagDef { id: "gender-bender", label: "Смена пола", aliases: &["Gender Bender", "Gender-Bender", "GenderBender", "Смена пола", "Гендерная интрига", "Gender Swap"] },
    TagDef { id: "webtoon", label: "Вебтун", aliases: &["Webtoon", "Webtoons", "Вебтун", "Веб-тун", "웹툰"] },
    TagDef { id: "manhwa", label: "Манхва", aliases: &["Manhwa", "Манхва", "Korean Manhwa"] },
    TagDef { id: "manhua", label: "Маньхуа", aliases: &["Manhua", "Маньхуа", "Манхуа", "Chinese Manhua"] },
    TagDef { id: "oneshot", label: "Ваншот", aliases: &["Oneshot", "One-shot", "One Shot", "Ваншот", "Однотомник", "読み切り"] },
    TagDef { id: "mature", label: "Для взрослых", aliases: &["Mature", "Для взрослых", "Mature Content"] },
    TagDef { id: "game", label: "Игры", aliases: &["Game", "Games", "Video Game", "Video Games", "Игры", "Видеоигры", "ゲーム"] },
    TagDef { id: "medical", label: "Медицина", aliases: &["Medical", "Медицина", "Медицинское", "Врачи", "Doctor", "Doctors"] },
    TagDef { id: "police", label: "Полиция", aliases: &["Police", "Полиция", "Копы", "Police Officer"] },
    TagDef { id: "ninja", label: "Ниндзя", aliases: &["Ninja", "Ninjas", "Ниндзя", "Нинджи", "忍者"] },
    TagDef { id: "samurai", label: "Самураи", aliases: &["Samurai", "Самураи", "Самурай", "侍"] },
    TagDef { id: "pirate", label: "Пираты", aliases: &["Pirate", "Pirates", "Пираты", "Пират", "海賊"] },
    TagDef { id: "virtual-reality", label: "Виртуальная реальность", aliases: &["Virtual Reality", "VR", "Виртуальная реальность", "VRMMO", "VRMMORPG", "Виртуальный мир"] },
    TagDef { id: "survival", label: "Выживание", aliases: &["Survival", "Выживание", "サバイバル"] },
    TagDef { id: "cultivation", label: "Культивация", aliases: &["Cultivation", "Культивация", "Сянься", "Xianxia", "Wuxia", "Уся", "修仙"] },
    TagDef { id: "regression", label: "Регрессия", aliases: &["Regression", "Регрессия", "Возврат в прошлое", "Returner", "Регрессор"] },
    TagDef { id: "academy", label: "Академия", aliases: &["Academy", "Академия", "Магическая академия", "Magic Academy", "Академия магии"] },
    TagDef { id: "nobility", label: "Аристократия", aliases: &["Nobility", "Аристократия", "Знать", "Аристократ", "Aristocracy", "Noble"] },
    TagDef { id: "royalty", label: "Королевская семья", aliases: &["Royalty", "Королевская семья", "Принц", "Принцесса", "Prince", "Princess", "Король", "King", "Royal"] },
    TagDef { id: "cyberpunk", label: "Киберпанк", aliases: &["Cyberpunk", "Киберпанк", "サイバーパンク"] },
    TagDef { id: "space", label: "Космос", aliases: &["Space", "Космос", "Космическое", "Space Opera", "Космическая опера"] },
    TagDef { id: "aliens", label: "Пришельцы", aliases: &["Aliens", "Alien", "Пришельцы", "Инопланетяне", "Чужие"] },
    TagDef { id: "zombies", label: "Зомби", aliases: &["Zombies", "Zombie", "Зомби", "ゾンビ"] },
    TagDef { id: "ghosts", label: "Призраки", aliases: &["Ghosts", "Ghost", "Призраки", "Призрак", "Духи", "Spirits"] },
    TagDef { id: "otome", label: "Отомэ", aliases: &["Otome", "Отомэ", "Otome Game", "Отомэ-игра", "乙女"] },
    TagDef { id: "philosophical", label: "Философское", aliases: &["Philosophical", "Философское", "Философия", "Philosophy"] },
    TagDef { id: "yandere", label: "Яндэрэ", aliases: &["Yandere", "Яндэрэ", "Яндере", "ヤンデレ"] },
    TagDef { id: "tsundere", label: "Цундэрэ", aliases: &["Tsundere", "Цундэрэ", "Цундере", "ツンデレ"] },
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;

    const REQUIRED: &[&str] = &[
        "isekai", "fantasy", "romance", "adventure", "action", "comedy", "drama", "slice-of-life",
        "harem", "ecchi", "adult", "hentai", "yaoi", "yuri", "shounen", "shoujo", "seinen", "josei",
        "supernatural", "mystery", "horror", "sci-fi", "mecha", "school", "magic", "demons",
        "monsters", "reincarnation", "system", "martial-arts", "historical", "psychological",
        "thriller", "sports", "music", "cooking", "villainess", "time-travel", "military",
        "post-apocalyptic", "vampire", "detective", "tragedy", "gender-bender", "webtoon",
        "manhwa", "manhua", "oneshot", "mature",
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
