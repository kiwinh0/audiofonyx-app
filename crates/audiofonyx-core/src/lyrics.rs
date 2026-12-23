//! Normalize provider lyrics once for both native players.

#[derive(Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct Line {
    pub text: String,
    pub start_ms: Option<u64>,
}

/// Normalize portable plain lyrics and timestamped LRC text.
pub fn from_text(plain: Option<&str>, synced: Option<&str>) -> Vec<Line> {
    let lines = parse_lrc(synced.unwrap_or_default());
    if !lines.is_empty() {
        return lines;
    }
    plain
        .unwrap_or_default()
        .trim()
        .lines()
        .map(|text| Line {
            text: text.to_owned(),
            start_ms: None,
        })
        .collect()
}

fn timestamp(value: &str) -> Option<i64> {
    let (minutes, rest) = value.split_once(':')?;
    let (seconds, fraction) = rest.split_once(['.', ':']).unwrap_or((rest, ""));
    if !(1..=4).contains(&minutes.len())
        || seconds.len() != 2
        || fraction.len() > 3
        || ![minutes, seconds, fraction]
            .iter()
            .all(|s| s.bytes().all(|b| b.is_ascii_digit()))
    {
        return None;
    }
    let seconds = seconds.parse::<i64>().ok()?;
    if seconds >= 60 {
        return None;
    }
    let ms = fraction.parse::<i64>().unwrap_or(0) * 10_i64.pow(3 - fraction.len() as u32);
    Some(minutes.parse::<i64>().ok()? * 60_000 + seconds * 1000 + ms)
}

// The text is copied once per timestamp, so a hostile file could otherwise ask for gigabytes.
const MAX_TIMES_PER_ROW: usize = 32;
const MAX_LINES: usize = 5_000;
const MAX_TEXT_BYTES: usize = 4 * 1024 * 1024;

fn parse_lrc(raw: &str) -> Vec<Line> {
    let raw = raw.trim_start_matches('\u{feff}');
    let offset = raw
        .lines()
        .find_map(|line| {
            let (key, value) = line
                .trim()
                .strip_prefix('[')?
                .strip_suffix(']')?
                .split_once(':')?;
            if !key.trim().eq_ignore_ascii_case("offset") {
                return None;
            }
            value.trim().parse::<i64>().ok()
        })
        .unwrap_or(0)
        .clamp(-3_600_000, 3_600_000);
    let mut lines = Vec::new();
    let mut text_bytes = 0;
    'rows: for row in raw.lines() {
        let mut text = row.trim();
        let mut times = Vec::new();
        while let Some((tag, rest)) = text.strip_prefix('[').and_then(|s| s.split_once(']')) {
            let Some(time) = timestamp(tag) else { break };
            if times.len() < MAX_TIMES_PER_ROW {
                times.push((time + offset).max(0) as u64);
            }
            text = rest.trim_start();
        }
        for start_ms in times {
            text_bytes += text.len();
            if lines.len() == MAX_LINES || text_bytes > MAX_TEXT_BYTES {
                break 'rows;
            }
            lines.push(Line {
                text: text.to_owned(),
                start_ms: Some(start_ms),
            });
        }
    }
    lines.sort_by_key(|line| line.start_ms);
    lines
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn repeated_timestamps_cannot_multiply_the_text_without_limit() {
        let row = format!("{}{}", "[00:00]".repeat(1_000), "x".repeat(1_000));
        assert_eq!(parse_lrc(&row).len(), MAX_TIMES_PER_ROW);
        assert_eq!(
            parse_lrc(&"[00:00]a\n".repeat(MAX_LINES + 10)).len(),
            MAX_LINES
        );
        let large = format!("[00:00]{}\n", "x".repeat(1024 * 1024)).repeat(10);
        assert_eq!(parse_lrc(&large).len(), 4);
    }

    #[test]
    fn repeated_verses_keep_their_own_timestamps() {
        let lines =
            parse_lrc("[ar:Artist]\n[01:02.03][00:00.1] Intro\n[00:20:123]Verse\n[offset:-250]");
        assert_eq!(
            lines
                .iter()
                .map(|l| (l.text.as_str(), l.start_ms))
                .collect::<Vec<_>>(),
            [
                ("Intro", Some(0)),
                ("Verse", Some(19_873)),
                ("Intro", Some(61_780))
            ]
        );
    }

    #[test]
    fn ignores_metadata_and_invalid_times() {
        assert!(parse_lrc("[ti:Name]\n[00:99]invalid\n[00:01.1234]invalid").is_empty());
    }
}
