use std::collections::HashMap;

fn clean(value: &str) -> String {
    value.split_whitespace().collect::<Vec<_>>().join(" ")
}

// Punctuation separates credits even when neither performer has a solo release.
// Keep ambiguous words inside band names unless the artists are known.
fn split_credit(value: &str, known: &HashMap<String, String>) -> Vec<String> {
    let mut marked = String::new();
    for word in value.split_whitespace() {
        if matches!(
            word.trim_end_matches('.').to_ascii_lowercase().as_str(),
            "feat" | "ft" | "featuring"
        ) {
            marked.push(';');
        } else {
            marked.push(' ');
            marked.push_str(word);
        }
    }
    let mut result = Vec::new();
    let mut seen = std::collections::HashSet::new();
    let marked = marked.replace(" / ", ";").replace(" + ", ";");
    for part in marked
        .split([',', '&', ';', ':', '|', '，', '；', '：', '＆'])
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let group = [" y ", " Y ", " x ", " X ", " con ", " Con "]
            .into_iter()
            .find_map(|sep| {
                let names: Vec<_> = part.split(sep).map(str::trim).collect();
                (names.len() > 1 && names.iter().all(|n| known.contains_key(&n.to_lowercase())))
                    .then_some(names)
            });
        for name in group.unwrap_or_else(|| vec![part]) {
            let canonical = known
                .get(&name.to_lowercase())
                .cloned()
                .unwrap_or_else(|| name.to_owned());
            if seen.insert(canonical.to_lowercase()) {
                result.push(canonical);
            }
        }
    }
    result
}

#[derive(Default)]
pub struct Credits {
    known: HashMap<String, String>,
    cache: HashMap<String, Vec<String>>,
}

impl Credits {
    pub fn register(&mut self, raw: &str) {
        let name = clean(raw);
        if !name.is_empty() {
            self.known.entry(name.to_lowercase()).or_insert(name);
        }
    }

    pub fn names(&mut self, raw: &str) -> &[String] {
        if !self.cache.contains_key(raw) {
            let names = split_credit(&clean(raw), &self.known);
            self.cache.insert(raw.to_owned(), names);
        }
        &self.cache[raw]
    }
}

/// Fold only search text. Provider IDs and display names stay untouched.
pub fn fold(text: &str) -> String {
    use unicode_normalization::{UnicodeNormalization, char::is_combining_mark};
    if text.is_ascii() {
        return text.to_ascii_lowercase();
    }
    text.nfd()
        .filter(|c| !is_combining_mark(*c))
        .flat_map(char::to_lowercase)
        .collect()
}

pub fn matches_words(fields: &str, query: &str) -> bool {
    query.split_whitespace().all(|word| fields.contains(word))
}

pub fn voice_key(text: &str) -> String {
    fold(text)
        .split(|c: char| !c.is_alphanumeric())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}

/// Score whole words, preferring exact matches and then prefixes.
pub fn voice_score(text: &str, query: &str) -> u8 {
    if query.is_empty() {
        return 0;
    }
    if text == query {
        return 3;
    }
    if text
        .strip_prefix(query)
        .is_some_and(|tail| tail.starts_with(' '))
    {
        return 2;
    }
    u8::from(text.match_indices(query).any(|(i, _)| {
        text[..i].ends_with(' ')
            && (i + query.len() == text.len() || text[i + query.len()..].starts_with(' '))
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn distinguishes_groups_and_guests() {
        let known = HashMap::from([("ana".into(), "Ana".into()), ("luis".into(), "Luis".into())]);
        assert_eq!(split_credit("ANA & Luis", &known), ["Ana", "Luis"]);
        assert_eq!(
            split_credit("Ana feat. LUIS ft. Ana", &known),
            ["Ana", "Luis"]
        );
        assert_eq!(split_credit("Ana y Los Otros", &known), ["Ana y Los Otros"]);
        assert_eq!(split_credit("AC/DC", &known), ["AC/DC"]);
        assert_eq!(
            split_credit("Eva,Ana&Luis; Mar: Sol | EVA / Max", &known),
            ["Eva", "Ana", "Luis", "Mar", "Sol", "Max"]
        );
        assert_eq!(
            split_credit("Uno & Dos feat. Tres:Cuatro", &HashMap::new()),
            ["Uno", "Dos", "Tres", "Cuatro"]
        );
    }

    #[test]
    fn search_handles_diacritics_and_voice_word_boundaries() {
        assert!(matches_words(
            &fold("Canción Ana En directo"),
            &fold("ANA cancion directo")
        ));
        assert_eq!(voice_key("  ¡MÚSICA — en directo! "), "musica en directo");
        assert_eq!(voice_score("ana", "ana"), 3);
        assert_eq!(voice_score("ana en vivo", "ana"), 2);
        assert_eq!(voice_score("con ana", "ana"), 1);
        assert_eq!(voice_score("anaïs", "ana"), 0);
        assert_eq!(voice_score("mañana", "ana"), 0);
    }
}
