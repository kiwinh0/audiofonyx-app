//! Shared account-aware playback coordination, independent of any UI/player.

pub mod lyrics;
pub mod music_search;

use audiofonyx_models::{PlaybackQueue, RemoteRef, RepeatMode, SourceScope, Track};
use std::{
    collections::HashMap,
    sync::{Mutex, MutexGuard},
};
use thiserror::Error;

#[derive(Clone, Debug, PartialEq)]
pub struct QueueItem {
    pub reference: RemoteRef,
    pub metadata: Track,
}

#[derive(Clone, Debug, PartialEq)]
pub struct QueueSnapshot {
    pub items: Vec<QueueItem>,
    pub current_index: Option<usize>,
    pub repeat_mode: RepeatMode,
}

#[derive(Clone, Copy, Debug, Eq, Error, PartialEq)]
pub enum CoreError {
    #[error("no active account is selected")]
    NoActiveAccount,
    #[error("track does not belong to the active account")]
    WrongAccountScope,
    #[error("track ID and title must not be empty")]
    InvalidTrack,
    #[error("queue position is outside the queue")]
    InvalidQueuePosition,
}

#[derive(Default)]
struct State {
    active_scope: Option<SourceScope>,
    queue: PlaybackQueue,
    metadata: HashMap<RemoteRef, Track>,
}

/// Thread-safe account and queue state shared by Android, Linux and FFI.
#[derive(Default)]
pub struct PlaybackCoordinator {
    state: Mutex<State>,
}

impl PlaybackCoordinator {
    /// Account changes clear queued references and cached metadata before the
    /// new scope becomes visible to callers.
    pub fn activate_account(&self, scope: SourceScope) -> QueueSnapshot {
        let mut state = self.lock_state();
        if state.active_scope.as_ref() != Some(&scope) {
            state.queue = PlaybackQueue::default();
            state.metadata.clear();
        }
        state.active_scope = Some(scope);
        snapshot(&state)
    }

    pub fn clear_active_account(&self) {
        let mut state = self.lock_state();
        state.active_scope = None;
        state.queue = PlaybackQueue::default();
        state.metadata.clear();
    }

    /// Return whether `scope` is the currently selected account.
    pub fn is_active_scope(&self, scope: &SourceScope) -> bool {
        self.lock_state().active_scope.as_ref() == Some(scope)
    }

    pub fn enqueue(&self, item: QueueItem) -> Result<QueueSnapshot, CoreError> {
        let item = clean_item(item)?;
        let mut state = self.lock_state();
        ensure_scope(&state, &item.reference)?;
        state.metadata.insert(item.reference.clone(), item.metadata);
        state.queue.enqueue(item.reference);
        Ok(snapshot(&state))
    }

    pub fn play_next(&self, item: QueueItem) -> Result<QueueSnapshot, CoreError> {
        let item = clean_item(item)?;
        let mut state = self.lock_state();
        ensure_scope(&state, &item.reference)?;
        state.metadata.insert(item.reference.clone(), item.metadata);
        state.queue.play_next(item.reference);
        Ok(snapshot(&state))
    }

    /// Replace the current account's queue atomically and select the requested
    /// item. The complete input is validated before state is changed.
    pub fn replace_queue(
        &self,
        items: Vec<QueueItem>,
        current_index: usize,
    ) -> Result<QueueSnapshot, CoreError> {
        let mut state = self.lock_state();
        let scope = state
            .active_scope
            .as_ref()
            .ok_or(CoreError::NoActiveAccount)?;
        if items.iter().any(|item| &item.reference.scope != scope) {
            return Err(CoreError::WrongAccountScope);
        }
        let items = items
            .into_iter()
            .map(clean_item)
            .collect::<Result<Vec<_>, _>>()?;
        if (items.is_empty() && current_index != 0)
            || (!items.is_empty() && current_index >= items.len())
        {
            return Err(CoreError::InvalidQueuePosition);
        }

        let repeat_mode = state.queue.repeat_mode();
        state.queue = PlaybackQueue::default();
        state.metadata.clear();
        for item in items {
            state.metadata.insert(item.reference.clone(), item.metadata);
            state.queue.enqueue(item.reference);
        }
        state.queue.set_repeat_mode(repeat_mode);
        if !state.queue.items().is_empty() {
            state.queue.select(current_index);
        }
        Ok(snapshot(&state))
    }

    pub fn select(&self, position: usize) -> Result<QueueSnapshot, CoreError> {
        let mut state = self.lock_state();
        require_account(&state)?;
        if !state.queue.select(position) {
            return Err(CoreError::InvalidQueuePosition);
        }
        Ok(snapshot(&state))
    }

    pub fn next(&self) -> Result<QueueSnapshot, CoreError> {
        let mut state = self.lock_state();
        require_account(&state)?;
        state.queue.advance();
        Ok(snapshot(&state))
    }

    pub fn previous(&self) -> Result<QueueSnapshot, CoreError> {
        let mut state = self.lock_state();
        require_account(&state)?;
        state.queue.previous();
        Ok(snapshot(&state))
    }

    pub fn move_entry(&self, from: usize, to: usize) -> Result<QueueSnapshot, CoreError> {
        let mut state = self.lock_state();
        require_account(&state)?;
        if !state.queue.move_entry(from, to) {
            return Err(CoreError::InvalidQueuePosition);
        }
        Ok(snapshot(&state))
    }

    pub fn remove(&self, position: usize) -> Result<QueueSnapshot, CoreError> {
        let mut state = self.lock_state();
        if state.queue.remove(position).is_none() {
            return Err(CoreError::InvalidQueuePosition);
        }
        Ok(snapshot(&state))
    }

    pub fn set_repeat_mode(&self, mode: RepeatMode) -> QueueSnapshot {
        let mut state = self.lock_state();
        state.queue.set_repeat_mode(mode);
        snapshot(&state)
    }

    pub fn snapshot(&self) -> QueueSnapshot {
        snapshot(&self.lock_state())
    }

    fn lock_state(&self) -> MutexGuard<'_, State> {
        self.state
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }
}

/// Tags can carry line breaks or other control characters: one odd title must
/// not keep the rest of the queue from playing.
fn clean_item(mut item: QueueItem) -> Result<QueueItem, CoreError> {
    if item.metadata.title.contains(char::is_control) {
        item.metadata.title = item.metadata.title.replace(char::is_control, " ");
    }
    validate_item(&item)?;
    Ok(item)
}

fn validate_item(item: &QueueItem) -> Result<(), CoreError> {
    if item.reference.id.trim().is_empty()
        || item.metadata.title.trim().is_empty()
        || item.metadata.id != item.reference.id
        || item.reference.id.chars().any(char::is_control)
        || item
            .metadata
            .duration_seconds
            .is_some_and(|duration| !duration.is_finite() || duration < 0.0)
    {
        return Err(CoreError::InvalidTrack);
    }
    Ok(())
}

fn ensure_scope(state: &State, item: &RemoteRef) -> Result<(), CoreError> {
    let active = state
        .active_scope
        .as_ref()
        .ok_or(CoreError::NoActiveAccount)?;
    if &item.scope != active {
        return Err(CoreError::WrongAccountScope);
    }
    Ok(())
}

fn require_account(state: &State) -> Result<(), CoreError> {
    if state.active_scope.is_some() {
        Ok(())
    } else {
        Err(CoreError::NoActiveAccount)
    }
}

fn snapshot(state: &State) -> QueueSnapshot {
    let items = state
        .queue
        .items()
        .iter()
        .filter_map(|reference| {
            state.metadata.get(reference).map(|metadata| QueueItem {
                reference: reference.clone(),
                metadata: metadata.clone(),
            })
        })
        .collect();
    QueueSnapshot {
        items,
        current_index: state.queue.current_index(),
        repeat_mode: state.queue.repeat_mode(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use audiofonyx_models::{ProviderKind, SourceScope};

    fn scope(server: &str, account: &str) -> SourceScope {
        SourceScope {
            server_id: server.into(),
            account_id: account.into(),
        }
    }

    fn item(server: &str, account: &str, id: &str) -> QueueItem {
        QueueItem {
            reference: RemoteRef {
                scope: scope(server, account),
                provider: ProviderKind::Audiofonyx,
                id: id.into(),
            },
            metadata: Track {
                id: id.into(),
                title: format!("Track {id}"),
                artist: None,
                album: None,
                duration_seconds: Some(180.0),
                track_number: None,
                disc_number: None,
                year: None,
                album_id: None,
                has_cover: false,
                release_kind: None,
                podcast_id: None,
                episode_id: None,
                podcast_title: None,
            },
        }
    }

    #[test]
    fn account_switch_discards_queue_and_rejects_old_scope() {
        let core = PlaybackCoordinator::default();
        core.activate_account(scope("server-a", "account-a"));
        core.enqueue(item("server-a", "account-a", "track-a"))
            .unwrap();

        let changed = core.activate_account(scope("server-b", "account-b"));
        assert!(changed.items.is_empty());
        assert_eq!(
            core.enqueue(item("server-a", "account-a", "old-track")),
            Err(CoreError::WrongAccountScope)
        );
    }

    #[test]
    fn a_control_character_in_one_title_does_not_reject_the_queue() {
        let core = PlaybackCoordinator::default();
        core.activate_account(scope("server", "account"));
        let mut odd = item("server", "account", "odd");
        odd.metadata.title = "Two\nlines".into();
        let queue = core
            .replace_queue(vec![item("server", "account", "one"), odd.clone()], 0)
            .unwrap();
        assert_eq!(queue.items[1].metadata.title, "Two lines");
        assert_eq!(
            core.enqueue(odd.clone()).unwrap().items[2].metadata.title,
            "Two lines"
        );
        assert_eq!(
            core.play_next(odd.clone()).unwrap().items[1].metadata.title,
            "Two lines"
        );
        odd.metadata.id = "o\ndd".into();
        odd.reference.id = "o\ndd".into();
        assert_eq!(core.enqueue(odd), Err(CoreError::InvalidTrack));
    }

    #[test]
    fn queue_next_remove_and_snapshot_keep_metadata_and_selection() {
        let core = PlaybackCoordinator::default();
        core.activate_account(scope("server-a", "account-a"));
        core.enqueue(item("server-a", "account-a", "one")).unwrap();
        core.enqueue(item("server-a", "account-a", "two")).unwrap();
        let current = core.next().unwrap();
        assert_eq!(current.current_index, Some(1));
        assert_eq!(current.items[1].metadata.title, "Track two");
        assert_eq!(core.remove(1).unwrap().items.len(), 1);
    }

    #[test]
    fn moving_occurrences_keeps_the_same_song_selected() {
        let core = PlaybackCoordinator::default();
        core.activate_account(scope("server", "account"));
        for id in ["same", "other", "same"] {
            core.enqueue(item("server", "account", id)).unwrap();
        }
        core.select(2).unwrap();
        assert_eq!(core.move_entry(2, 0).unwrap().current_index, Some(0));
        assert_eq!(core.move_entry(2, 0).unwrap().current_index, Some(1));
        assert_eq!(core.move_entry(0, 2).unwrap().current_index, Some(0));
        assert!(core.move_entry(0, 3).is_err());
        assert_eq!(core.snapshot().current_index, Some(0));
    }

    #[test]
    fn replacing_queue_is_atomic_and_selects_the_requested_item() {
        let core = PlaybackCoordinator::default();
        core.activate_account(scope("server-a", "account-a"));
        core.enqueue(item("server-a", "account-a", "old")).unwrap();

        let selected = core
            .replace_queue(
                vec![
                    item("server-a", "account-a", "one"),
                    item("server-a", "account-a", "two"),
                ],
                1,
            )
            .unwrap();
        assert_eq!(selected.current_index, Some(1));
        assert_eq!(selected.items[0].reference.id, "one");

        assert_eq!(
            core.replace_queue(vec![item("server-b", "account-b", "foreign")], 0),
            Err(CoreError::WrongAccountScope)
        );
        assert_eq!(core.snapshot(), selected);
        assert_eq!(core.select(4), Err(CoreError::InvalidQueuePosition));
    }
}
