//! Positions refer to the current native catalog order. No second track store.
use super::{FfiMusicEntry, FfiTrack};
use audiofonyx_core::music_search::{Credits, fold, matches_words, voice_key, voice_score};
use std::collections::HashMap;

#[derive(Default)]
struct Album {
    positions: Vec<usize>,
    cover: Option<usize>,
}

#[derive(Default)]
pub(super) struct BrowseIndex {
    pub order: Vec<String>,
    pub albums: Vec<FfiMusicEntry>,
    groups: HashMap<String, Album>,
    pub artists: Vec<FfiMusicEntry>,
    artists_by_name: HashMap<String, Vec<usize>>,
    fields: Vec<String>,
    titles: Vec<String>,
}

impl BrowseIndex {
    pub fn push(&mut self, track: &FfiTrack) {
        let position = self.order.len();
        self.order.push(track.id.clone());
        let Some(title) = track
            .album
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        else {
            return;
        };
        // Match the saved phone and Android Auto keys, including the NUL separator.
        let key = match track.album_id.as_deref().filter(|s| !s.trim().is_empty()) {
            Some(id) => format!("id:{id}"),
            None => format!(
                "metadata:{}\0{}",
                title.to_lowercase(),
                track
                    .artist
                    .as_deref()
                    .unwrap_or_default()
                    .trim()
                    .to_lowercase()
            ),
        };
        let group = self.groups.entry(key).or_insert_with_key(|id| {
            self.albums.push(FfiMusicEntry {
                id: id.clone(),
                name: title.into(),
            });
            Album::default()
        });
        group.positions.push(position);
        if track.has_cover {
            group.cover.get_or_insert(position);
        }
    }

    pub fn finish(&mut self, tracks: &HashMap<String, FfiTrack>) {
        let mut credits = Credits::default();
        for id in &self.order {
            if let Some(raw) = &tracks[id].artist {
                credits.register(raw);
            }
        }
        for (i, id) in self.order.iter().enumerate() {
            let t = &tracks[id];
            let artist = t.artist.as_deref().unwrap_or_default();
            self.fields.push(fold(&format!(
                "{} {} {}",
                t.title,
                artist,
                t.album.as_deref().unwrap_or_default()
            )));
            self.titles.push(voice_key(&t.title));
            for name in credits.names(artist) {
                let positions = self
                    .artists_by_name
                    .entry(name.to_lowercase())
                    .or_insert_with(|| {
                        self.artists.push(FfiMusicEntry {
                            id: name.clone(),
                            name: name.clone(),
                        });
                        Vec::new()
                    });
                if positions.last() != Some(&i) {
                    positions.push(i);
                }
            }
        }
        self.artists.sort_by_cached_key(|a| fold(&a.name));
        self.albums.sort_by_cached_key(|a| fold(&a.name));
    }

    pub fn collaborators(&self, name: &str) -> Vec<FfiMusicEntry> {
        let key = name.to_lowercase();
        let Some(songs) = self.artists_by_name.get(&key) else {
            return Vec::new();
        };
        self.credits(songs, &key)
    }

    pub fn album_artists(&self, id: &str) -> Vec<FfiMusicEntry> {
        self.groups
            .get(id)
            .map(|album| self.credits(&album.positions, ""))
            .unwrap_or_default()
    }

    fn credits(&self, songs: &[usize], excluded: &str) -> Vec<FfiMusicEntry> {
        let shared: std::collections::HashSet<_> = songs.iter().copied().collect();
        self.artists
            .iter()
            .filter(|entry| {
                let other = entry.id.to_lowercase();
                other != excluded
                    && self
                        .artists_by_name
                        .get(&other)
                        .is_some_and(|positions| positions.iter().any(|i| shared.contains(i)))
            })
            .cloned()
            .collect()
    }

    pub fn artist_songs(&self, name: &str) -> impl Iterator<Item = &String> {
        self.artists_by_name
            .get(&name.to_lowercase())
            .into_iter()
            .flatten()
            .map(|&i| &self.order[i])
    }

    pub fn search(&self, term: &str) -> impl Iterator<Item = &String> {
        let query = fold(term.trim());
        self.fields
            .iter()
            .zip(&self.order)
            .filter(move |(fields, _)| !query.is_empty() && matches_words(fields, &query))
            .map(|(_, id)| id)
    }

    pub fn voice_songs(&self, term: &str, limit: usize) -> Vec<&String> {
        ranked(&self.order, limit, |i, _| {
            voice_score(&self.titles[i], term)
        })
    }

    pub fn cover(&self, id: &str) -> Option<&String> {
        self.order.get(self.groups.get(id)?.cover?)
    }

    pub fn songs(&self, id: &str) -> impl Iterator<Item = &String> {
        self.groups
            .get(id)
            .into_iter()
            .flat_map(|group| group.positions.iter())
            .map(|&i| &self.order[i])
    }
}

pub(super) fn ranked<T>(items: &[T], limit: usize, score: impl Fn(usize, &T) -> u8) -> Vec<&T> {
    let mut groups = [Vec::new(), Vec::new(), Vec::new()];
    for (i, item) in items.iter().enumerate() {
        let rank = score(i, item);
        if rank == 0 {
            continue;
        }
        let group = &mut groups[usize::from(rank - 1)];
        if group.len() < limit {
            group.push(item);
        }
        if groups[2].len() == limit {
            break;
        }
    }
    groups.into_iter().rev().flatten().take(limit).collect()
}
