//! LAN sync: this shell's half of `quire-core::services::sync`.
//!
//! The core owns the protocol — the threads, the HTTP endpoints, UDP discovery,
//! the wire rows and the pure three-way merge — and deliberately opts out of two
//! things, because they need a live workspace: **reading the snapshot out of the
//! session** and **walking a merged snapshot back in**. Both live here, ported
//! from the desktop shell's `app::state` but shaped by what *this* session holds.
//!
//! Three decisions, and the first is the one that keeps a library safe:
//!
//! * **A snapshot must be able to round-trip, or there is no sync at all.** This
//!   build can carry pages, blocks and SPEC §四十一's three collections, and it
//!   cannot carry databases or attachments (its UI does not model them; the core
//!   exposes no public bulk write for the database layer). That is not a gap to
//!   be quiet about, because a merge reads *absence* as a deletion: a snapshot
//!   built here without databases, merged by a desktop peer whose shadow says the
//!   databases were agreed present, would delete the user's databases on both
//!   sides. So the two collections are **answered with this device's own rows by
//!   the desktop** ([`peer_carries_the_whole_library`] there) and **dropped at
//!   this door on the way in** ([`Session::sync_apply_remote`]), which is the same
//!   rule seen from the end that can hold them: neither library asks the other to
//!   account for a row it never carried. What is left to veto is the one case the
//!   two halves cannot cover — this device's *own* attachment rows, which no peer
//!   is ever shown and which would therefore be renumbered out from under the
//!   blocks that name them. That veto is checked before the engine is even started
//!   ([`Session::sync_ensure`]), and a snapshot that somehow cannot be built is
//!   answered by *dropping the reply channel* — the peer sees a failed sync, never
//!   an empty workspace.
//! * **The document half is written by `replace_all`, the organizer half by
//!   `Change`s.** `replace_all` takes a whole `PersistedState` and is exactly the
//!   right shape for "here is the merged workspace"; the organizer is not part of
//!   a `PersistedState` (a bulk replace leaves it alone on purpose), so it goes
//!   back through the same row-level `Change`s every organizer write uses. The
//!   state's `meta` and `settings` are read out first and handed back unchanged,
//!   because `replace_all` deletes those tables — and the peers table, this
//!   device's id and the per-peer shadows all live in `settings`.
//! * **The merge's fresh ids come from the snapshots, not from the session.**
//!   Seeding each allocator from `max(local, remote) + 1` is enough for
//!   uniqueness, and the reload afterwards walks every in-memory watermark past
//!   the rows it just loaded — so nothing this session mints next can collide.
//!
//! Identity, the peer book, the log and the per-peer shadow are `settings` rows
//! under the same keys the desktop and Slint shells use, so a library carried
//! between shells behaves identically.

use std::cell::Cell;
use std::collections::{HashMap, HashSet};
use std::net::UdpSocket;
use std::sync::mpsc::{channel, Receiver, Sender, TryRecvError};

use serde::Serialize;

use quire_core::core::organizer::{ListId, OrganizerCatalog, TaskId};
use quire_core::core::persistence::Repository;
use quire_core::core::types::Attachment;
use quire_core::core::Change;
use quire_core::services::sync::engine::{
    one_address_one_row, Cmd, DeviceInfo, Engine, Job, LogLine, PeerRecord,
};
use quire_core::services::sync::merge::{merge, MergeCtx};
use quire_core::services::sync::model::{
    SAttachment, SBlock, SBoard, SBoardEdge, SBoardNode, SNote, SPage, STask, STaskList,
    SyncSnapshot,
};
use quire_core::services::sync::{DISCOVERY_PORT, SYNC_PORT};

use crate::session::Session;

// ─── the settings keys, shared with the other shells ────────────────────────

const KEY_DEVICE_ID: &str = "sync.device-id";
const KEY_DEVICE_NAME: &str = "sync.device-name";
const KEY_PEERS: &str = "sync.peers";
const KEY_LOG: &str = "sync.log";
const KEY_AUTO: &str = "sync.auto";
const KEY_INTERVAL: &str = "sync.interval";
/// The measured floor: a peer hammered every second is worse than one synced a
/// minute late. It was 15 while the page's own fastest preset said 10, so
/// choosing 10 秒 stored 15 — the floor has to be at or below the presets it
/// admits, or the preset is a lie.
const MIN_INTERVAL: u64 = 10;
/// What the interval is when nobody has chosen one: a phone on mobile data is
/// not the place to dial the LAN every ten seconds.
const DEFAULT_INTERVAL: u64 = 60;
/// The cadence this shell runs at while it is on Wi-Fi (ADR-0032). The desktop
/// has no equivalent because it has no metered link to be careful with — it sits
/// at this number unconditionally. A phone only reaches it by being on Wi-Fi,
/// which is the whole of the difference between the two shells.
pub const AGGRESSIVE_INTERVAL: u64 = 10;
/// How many log lines are kept. Newest last.
const LOG_CAP: usize = 50;
/// How soon after a content write the push goes. One second: a burst of
/// keystrokes settles before the round goes — every keystroke refreshes
/// `dirty_at`, which makes this the typing debounce too — and one second is
/// the whole of "实时": the change leaves this device before the reader has
/// picked up the other one.
const WRITE_KICK_SECS: u64 = 1;
/// The backstop cadence. Real-time pushes cover the change that just
/// happened; this slower clock covers everything else a push can miss — a
/// peer that was frozen when the change fired, a cooled-down failure, drift
/// nobody noticed. The user-chosen interval this used to be is gone: the
/// settings page names the modes now, and this number is not one of them.
const RECONCILE_SECS: u64 = 60;
/// A device is auto-synced while its announcement is recent. The announcer
/// speaks every 4 s, so this leaves room for a missed beat or two — and a peer
/// that stopped announcing is a peer whose server stopped too, which is the
/// round that would only burn the connect timeout and leave this side holding
/// 「正在同步…」 for it. The desktop's pump filters on the same window.
const RECENT_ENOUGH_SECS: u64 = 60;

fn shadow_key(peer_id: &str) -> String {
    format!("sync.shadow.{peer_id}")
}

/// `quire-core`'s shared Job uses an empty peer kind for an inbound HTTP push.
/// Mark every worker target in-memory so QR-added peers with no device-kind
/// metadata still take the outbound, pending-shadow path.
fn mark_outbound(peer: &mut PeerRecord) {
    peer.kind = "outbound-sync".to_string();
}

// ─── the wire shape the page draws ──────────────────────────────────────────

/// One row of the device list: a paired peer, a device heard on the wire, or
/// this device itself (which is why `self_device` and `address` are here).
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncRow {
    pub id: String,
    pub name: String,
    pub kind: String,
    /// `ip:port`, or `""` for a device not yet heard at an address.
    pub address: String,
    pub paired: bool,
    /// Heard within the last 15 seconds — the engine's own liveness window.
    pub online: bool,
    /// RFC 3339 of the last successful sync, or `""`.
    pub last_sync: String,
    /// This device: drawn first, with no verbs.
    pub self_device: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncLogRow {
    pub at: String,
    pub peer: String,
    pub ok: bool,
    pub message: String,
}

/// Everything the 同步 page draws, sent with every structural reply.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncView {
    /// Whether the engine is up — the page starts it by being opened.
    pub running: bool,
    /// Why this library cannot sync, when it cannot. `None` is the ordinary case.
    pub unsyncable: Option<String>,
    pub self_id: String,
    pub self_name: String,
    /// This device's LAN address, or `""` when there is no route.
    pub self_address: String,
    pub auto: bool,
    /// What the user chose — the chips draw this.
    pub interval: u64,
    /// What the timer is actually running at, which is not the same on Wi-Fi
    /// (ADR-0032). The page draws this one beside the chips, because a chip
    /// reading 「30 分」 while the timer fires every 10 秒 is the page telling
    /// the truth about one thing and lying about the other.
    pub effective_interval: u64,
    /// Whether the shell has said this device is on Wi-Fi.
    pub on_wifi: bool,
    pub port: u16,
    pub discovery_port: u16,
    /// A sync cycle is in flight.
    pub busy: bool,
    /// The last word from the engine, for the page's status line.
    pub status: String,
    /// This device first, then paired peers, then merely-discovered devices.
    pub rows: Vec<SyncRow>,
    /// Newest last.
    pub log: Vec<SyncLogRow>,
}

// ─── the running engine ─────────────────────────────────────────────────────

/// The engine plus the bookkeeping the page needs. Held by the session; started
/// the first time the 同步 page is opened.
pub struct Sync {
    cmds: Sender<Cmd>,
    jobs: Receiver<Job>,
    /// Why this library cannot sync, decided once at start. See the module note:
    /// the answer cannot change afterwards, because nothing this shell does adds an
    /// attachment row, and an inbound snapshot's rows for both collections are
    /// dropped at [`Session::sync_apply_remote`]'s door rather than merged.
    unsyncable: Option<String>,
    busy: bool,
    /// Peers whose pull-merge-push command is queued or running. Keep the
    /// whole batch busy until every peer finishes; otherwise the first timeout
    /// lets the timer enqueue a second copy of the rest of the batch.
    pending_syncs: HashSet<String>,
    /// A failed automatic attempt is retried after a short cooldown. A manual
    /// sync still goes through immediately.
    retry_after: HashMap<String, u64>,
    last_auto: u64,
    status: String,
    /// Presence state last sent to Compose, so beacons redraw only when a
    /// device actually appears or disappears.
    visible_online: HashSet<String>,
    /// Locally merged snapshots whose pull-merge-push round has not yet been
    /// accepted by the peer. A failed push must not become the next merge base.
    pending_shadows: HashMap<String, SyncSnapshot>,
    /// Whether the engine's first pump has run the startup reconciliation —
    /// one full pull-merge-push with every dialable peer right after start,
    /// so a device that was down when its peer wrote something finds out in
    /// seconds, not at the end of the first reconciliation minute.
    startup_synced: bool,
}

impl Sync {
    /// Start the engine, or decide that this library must not sync at all.
    ///
    /// The gate is deliberately *before* `Engine::start`: starting the threads
    /// would put a sync server on the LAN, and an inbound pull would then be
    /// answered with a snapshot this build cannot round-trip.
    pub fn start(session: &Session) -> Sync {
        let info = session.sync_self_info();
        let gate = session.sync_unsyncable();
        if gate.is_some() {
            // No engine, no listening socket, no announcements. `jobs` is a
            // channel nobody writes to, which is exactly what we want.
            let (_tx, rx) = channel();
            return Sync {
                cmds: {
                    let (tx, _rx) = channel();
                    tx
                },
                jobs: rx,
                unsyncable: gate,
                busy: false,
                pending_syncs: HashSet::new(),
                retry_after: HashMap::new(),
                last_auto: 0,
                status: String::new(),
                visible_online: HashSet::new(),
                pending_shadows: HashMap::new(),
                startup_synced: false,
            };
        }
        let (job_tx, jobs) = channel();
        let cmds = Engine::start(info, job_tx);
        Sync {
            cmds,
            jobs,
            unsyncable: None,
            busy: false,
            pending_syncs: HashSet::new(),
            retry_after: HashMap::new(),
            last_auto: 0,
            status: "已启动".to_string(),
            visible_online: HashSet::new(),
            pending_shadows: HashMap::new(),
            startup_synced: false,
        }
    }

    pub fn running(&self) -> bool {
        self.unsyncable.is_none()
    }

    /// Let the next pump send a round at once, rather than finishing out the
    /// window the previous cadence started (ADR-0032).
    ///
    /// The device just arrived on Wi-Fi. Under the relaxed cadence the next
    /// round could be most of a minute away, which is precisely the wait the
    /// aggressive one exists to remove — so arriving is itself a reason to go
    /// now. A no-op when the engine was never started: there is no pump to wake.
    pub(crate) fn round_now(&mut self) {
        self.last_auto = 0;
    }
}

/// The device's own LAN address, or `None` when there is no route out.
///
/// A UDP socket that is `connect`ed and never written to: the kernel resolves
/// the route and the local end of it is the address a peer on the same network
/// can reach. No packet is sent, and no DNS lookup happens for a literal.
fn local_ip() -> Option<String> {
    let sock = UdpSocket::bind("0.0.0.0:0").ok()?;
    sock.connect("8.8.8.8:80").ok()?;
    Some(sock.local_addr().ok()?.ip().to_string())
}

/// `ip` or `ip:port` into a dialable pair, with [`SYNC_PORT`] for a code that
/// carries no port — which is every code this shell or a desktop's ever made.
///
/// An `http://` prefix and any path are tolerated rather than refused: the field
/// is typed by a phone camera and written by three shells, and a code that says
/// `http://192.168.1.5:5878/sync` names the same device as one that says
/// `192.168.1.5:5878`. Refusing it would be a puzzle for the user with the answer
/// already in the string.
fn split_address(address: &str) -> Result<(String, u16), String> {
    let raw = address.trim();
    let rest = raw.strip_prefix("http://").unwrap_or(raw);
    let hostport = rest.split('/').next().unwrap_or("").trim();
    if hostport.is_empty() {
        return Err("二维码里没有地址 —— 请确认扫的是同步页出示的那一个".into());
    }
    let (host, port) = match hostport.rfind(':') {
        Some(i) => {
            let parsed = hostport[i + 1..]
                .parse::<u16>()
                .map_err(|_| format!("二维码里的端口看不懂：{address}"))?;
            if parsed == 0 {
                return Err(format!("二维码里的端口是 0：{address}"));
            }
            (&hostport[..i], parsed)
        }
        None => (hostport, SYNC_PORT),
    };
    if host.is_empty() {
        return Err(format!("二维码里没有主机名：{address}"));
    }
    Ok((host.to_string(), port))
}

/// The one thing this build cannot carry. `None` is the ordinary case.
///
/// Attachments only, and the reason the database half left this gate is worth
/// keeping in the file: a *block* that points at a database is not a database row.
/// It arrives with the page it belongs to (`replace_all` writes it like any other
/// block), and this shell draws it from the desktop's copy of the table — so it
/// used to be enough for one round with a desktop that had a table anywhere in its
/// library to put `Some` here, and `Some` is the answer that stops the engine from
/// starting at all: no server, no announcements, no pairing, and a line telling
/// the user to sync with the desktop they had just synced with. The rows
/// themselves were never at risk from that round, because this build answers
/// `databases = []` and drops inbound database rows at the door, and the desktop
/// keeps its own copy against both silences (`peer_carries_the_whole_library`).
///
/// An attachment row is a different object: the bytes sit in this device's own
/// folder, `Job::AttachmentBytes` answers empty for them, and `replace_all`
/// deliberately leaves the attachments table alone — so a library that arrived with
/// rows in it (a desktop's file copied onto the phone) would offer the peer a row
/// with no file behind it, and renumber the blocks that name it. That is the case
/// the veto is for.
fn unsyncable(attachments: &[Attachment]) -> Option<String> {
    if !attachments.is_empty() {
        return Some(
            "这个资料库里有附件 —— 本版本还不同步附件，请用桌面端同步（或先在桌面端移除附件）"
                .to_string(),
        );
    }
    None
}

/// The id allocators the merge draws on, seeded from both snapshots.
///
/// Only the collections this build can carry are seeded from real rows; the
/// database layer's four are constants, because a snapshot this device builds
/// answers `databases = []` and every inbound snapshot has its rows dropped at
/// [`Session::sync_apply_remote`]'s door — neither half of the merge can hold a
/// database row to renumber. The attachment allocator rides the same argument, and
/// [`unsyncable`] is the clause that keeps it true for this device's own rows.
struct Allocators {
    page: Cell<u64>,
    block: Cell<u64>,
    note: Cell<u64>,
    task: Cell<u64>,
    list: Cell<u64>,
}

/// `max(ids) + 1` over two slices, so a fresh id can never collide with a row
/// the merge is about to write.
fn seed<T>(a: &[T], b: &[T], id: fn(&T) -> u64) -> u64 {
    a.iter().chain(b.iter()).map(id).max().unwrap_or(0) + 1
}

// ─── the session's half ─────────────────────────────────────────────────────

impl Session {
    // ---- settings-backed state ----

    /// This device's identity, minted once and remembered.
    ///
    /// Minted from the wall clock and this session's own address, which is the
    /// desktop's recipe: no uuid crate, and two inputs a second device on the
    /// same LAN will not share. It is a `settings` row, so a rename or a new IP
    /// does not orphan a pairing.
    pub(crate) fn sync_self_info(&self) -> DeviceInfo {
        let id = match self.settings.get(KEY_DEVICE_ID) {
            Some(v) if !v.is_empty() => v.to_string(),
            _ => {
                let nanos = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_nanos() as u64)
                    .unwrap_or(0);
                format!(
                    "{}-{:x}",
                    DeviceInfo::kind(),
                    nanos ^ (self as *const Session as u64)
                )
            }
        };
        let name = match self.settings.get(KEY_DEVICE_NAME) {
            Some(v) if !v.is_empty() => v.to_string(),
            _ => DeviceInfo::default_name(&id),
        };
        DeviceInfo {
            id,
            name,
            kind: DeviceInfo::kind(),
            port: SYNC_PORT,
        }
    }

    /// Write the identity rows if they are not there yet. Separate from the
    /// getter so the getter can be `&self`: it is called while building a view.
    fn sync_ensure_identity(&mut self) -> Result<(), String> {
        let info = self.sync_self_info();
        if self.settings.get(KEY_DEVICE_ID) != Some(info.id.as_str()) {
            self.put_sync_setting(KEY_DEVICE_ID, &info.id)?;
        }
        if self.settings.get(KEY_DEVICE_NAME) != Some(info.name.as_str())
            && self
                .settings
                .get(KEY_DEVICE_NAME)
                .map(|v| v.is_empty())
                .unwrap_or(true)
        {
            self.put_sync_setting(KEY_DEVICE_NAME, &info.name)?;
        }
        Ok(())
    }

    /// One settings row, written now rather than queued: sync state is not a
    /// keystroke, and a peer table that a crash could eat is worse than a slow
    /// write.
    fn put_sync_setting(&mut self, key: &str, value: &str) -> Result<(), String> {
        self.settings.set(key, value);
        self.apply_now(vec![Change::SettingSet {
            key: key.to_string(),
            value: value.to_string(),
        }])
    }

    pub(crate) fn sync_peers(&self) -> Vec<PeerRecord> {
        let peers = self
            .settings
            .get(KEY_PEERS)
            .and_then(|v| serde_json::from_str(v).ok())
            .unwrap_or_default();
        // A book can carry this phone's own id (a QR read from itself, an
        // imported settings row, an older build that paired before the
        // listener compared ids). Dialling it merges the workspace with
        // itself, and its ApplyRemote refreshes last_seen, so the self-loop
        // feeds itself forever. Every read goes through this filter.
        let self_id = self.settings.get(KEY_DEVICE_ID).unwrap_or("");
        quire_core::services::sync::engine::drop_self(peers, self_id)
    }

    fn sync_set_peers(&mut self, peers: &[PeerRecord]) -> Result<(), String> {
        let json = serde_json::to_string(peers).unwrap_or_else(|_| "[]".into());
        self.put_sync_setting(KEY_PEERS, &json)
    }

    /// The book after this device's own row and the dead rows are gone — the
    /// startup repair. Reads the raw setting, because [`sync_peers`] already
    /// filters the self row and a write is only needed when the stored list
    /// itself actually shrinks.
    fn sync_repair_book(&mut self) -> Result<(), String> {
        let Some(raw) = self
            .settings
            .get(KEY_PEERS)
            .and_then(|v| serde_json::from_str::<Vec<PeerRecord>>(v).ok())
        else {
            return Ok(());
        };
        let raw_len = raw.len();
        let self_id = self.settings.get(KEY_DEVICE_ID).unwrap_or_default();
        let now = quire_core::services::sync::engine::now_unix();
        let kept = quire_core::services::sync::engine::prune_peers(
            quire_core::services::sync::engine::drop_self(raw, &self_id),
            now,
        );
        if kept.len() != raw_len {
            self.sync_set_peers(&kept)?;
        }
        Ok(())
    }

    /// A sighting, or a pairing, of a device on the LAN. What the peer book
    /// already knew — the pairing, the last sync — is kept, and moves with the
    /// address the announcement came from.
    pub(crate) fn sync_note_device(
        &mut self,
        id: &str,
        name: &str,
        kind: &str,
        ip: &str,
        port: u16,
        paired: Option<bool>,
    ) -> Result<(), String> {
        if id.is_empty() {
            return Ok(());
        }
        // This phone is not a peer. The discovery listener already drops its
        // own beat, but a hello, a pair request or a QR read can still arrive
        // carrying our id; recording it is exactly how the self-loop starts.
        if self.settings.get(KEY_DEVICE_ID) == Some(id) {
            return Ok(());
        }
        let now = quire_core::services::sync::engine::now_unix();
        let mut peers = self.sync_peers();
        match peers.iter_mut().find(|p| p.id == id) {
            Some(p) => {
                if !name.is_empty() {
                    p.name = name.to_string();
                }
                if !kind.is_empty() {
                    p.kind = kind.to_string();
                }
                if !ip.is_empty() {
                    p.ip = ip.to_string();
                }
                if port != 0 {
                    p.port = port;
                }
                p.last_seen = now;
                if let Some(v) = paired {
                    p.paired = v;
                }
            }
            None => peers.push(PeerRecord {
                id: id.to_string(),
                name: name.to_string(),
                kind: kind.to_string(),
                ip: ip.to_string(),
                port,
                paired: paired.unwrap_or(false),
                last_seen: now,
                last_sync: String::new(),
            }),
        }
        self.sync_set_peers(&peers)
    }

    /// The last word on one attempt: `last_sync` moves only on success.
    fn sync_note_synced(&mut self, peer_id: &str, ok: bool) -> Result<(), String> {
        let now = quire_core::services::sync::engine::now_unix();
        let mut peers = self.sync_peers();
        if let Some(p) = peers.iter_mut().find(|p| p.id == peer_id) {
            p.last_seen = now;
            if ok {
                p.last_sync = quire_core::services::sync::engine::now_rfc3339();
                // The promotion path for a hello-only stranger: one successful
                // round against the card it carried is the whole handshake
                // this protocol has, so that is when the row becomes a peer.
                p.paired = true;
            }
        }
        self.sync_set_peers(&peers)
    }

    pub(crate) fn sync_forget(&mut self, peer_id: &str) -> Result<(), String> {
        let peers: Vec<PeerRecord> = self
            .sync_peers()
            .into_iter()
            .filter(|p| p.id != peer_id)
            .collect();
        self.sync_set_peers(&peers)?;
        // The shadow goes with the pairing: forgetting a device and then pairing
        // it again must not merge against a stale common ancestor.
        self.put_sync_setting(&shadow_key(peer_id), "")
    }

    pub(crate) fn sync_log(&self) -> Vec<LogLine> {
        self.settings
            .get(KEY_LOG)
            .and_then(|v| serde_json::from_str(v).ok())
            .unwrap_or_default()
    }

    fn sync_log_push(&mut self, peer: &str, ok: bool, message: &str) -> Result<(), String> {
        let mut log = self.sync_log();
        log.push(LogLine {
            at: quire_core::services::sync::engine::now_rfc3339(),
            peer: peer.to_string(),
            ok,
            message: message.to_string(),
        });
        let cut = log.len().saturating_sub(LOG_CAP);
        log.drain(..cut);
        let json = serde_json::to_string(&log).unwrap_or_else(|_| "[]".into());
        self.put_sync_setting(KEY_LOG, &json)
    }

    pub(crate) fn sync_auto(&self) -> bool {
        self.settings
            .get(KEY_AUTO)
            .map(|v| v == "1")
            .unwrap_or(true)
    }

    pub(crate) fn sync_interval(&self) -> u64 {
        self.settings
            .get(KEY_INTERVAL)
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(DEFAULT_INTERVAL)
            .max(MIN_INTERVAL)
    }

    /// The interval the timer actually runs at, which is not always the stored
    /// one (ADR-0032).
    ///
    /// On Wi-Fi the desktop's own cadence — a round every
    /// [`AGGRESSIVE_INTERVAL`] seconds — is the default, without the user
    /// having to have chosen it and without a visit to any page. A stored
    /// *slower* value is overridden, because the point of this shell's rule is
    /// that Wi-Fi is the aggressive transport: 「60 秒 because that is what the
    /// setting says」 on a home LAN, where a round costs each device a few
    /// milliseconds, is the setting quietly overriding the transport. A stored
    /// value that is *faster* still wins — the user asked for less waiting than
    /// the floor and should get it.
    ///
    /// Off Wi-Fi there is nothing to override: mobile data is the reason this
    /// half of the policy exists, so the stored value stands, and its default
    /// is the relaxed one.
    pub(crate) fn sync_effective_interval(&self) -> u64 {
        if self.on_wifi {
            self.sync_interval().min(AGGRESSIVE_INTERVAL)
        } else {
            self.sync_interval()
        }
    }

    pub(crate) fn sync_set_auto(&mut self, on: bool) -> Result<(), String> {
        self.put_sync_setting(KEY_AUTO, if on { "1" } else { "0" })
    }

    pub(crate) fn sync_set_interval(&mut self, seconds: u64) -> Result<(), String> {
        let seconds = seconds.max(MIN_INTERVAL);
        self.put_sync_setting(KEY_INTERVAL, &seconds.to_string())
    }

    pub(crate) fn sync_set_name(&mut self, name: &str) -> Result<(), String> {
        let name = name.trim();
        let name = if name.is_empty() {
            DeviceInfo::default_name(&self.sync_self_info().id)
        } else {
            name.to_string()
        };
        self.put_sync_setting(KEY_DEVICE_NAME, &name)
    }

    fn sync_shadow(&self, peer_id: &str) -> Option<SyncSnapshot> {
        self.settings
            .get(&shadow_key(peer_id))
            .filter(|v| !v.is_empty())
            .and_then(|v| SyncSnapshot::from_json(v).ok())
    }

    fn sync_store_shadow(&mut self, peer_id: &str, snap: &SyncSnapshot) -> Result<(), String> {
        self.put_sync_setting(&shadow_key(peer_id), &snap.to_json())
    }

    /// Whether this library can be synced by this build; `Some(reason)` if not.
    fn sync_unsyncable(&self) -> Option<String> {
        let attachments = self.repo.load_attachments().ok()?;
        unsyncable(&attachments)
    }

    // ---- the engine's lifetime ----

    /// Start the engine the first time the page asks for it, and remember why if
    /// it must not be started. Idempotent.
    pub(crate) fn sync_ensure(&mut self) -> Result<(), String> {
        self.sync_ensure_identity()?;
        // Before the engine starts, drop the rows the TTLs have killed and
        // this phone's own id — a self row is a round that can only merge the
        // workspace with itself, and its own last_seen keeps it dialable.
        self.sync_repair_book()?;
        if self.sync.is_none() {
            self.sync = Some(Sync::start(self));
        }
        Ok(())
    }

    // ---- the view ----

    /// The 同步 page's state. Cheap: it reads the in-memory settings map and the
    /// peers it holds, and does no IO.
    pub(crate) fn sync_view(&self) -> SyncView {
        let me = self.sync_self_info();
        let now = quire_core::services::sync::engine::now_unix();
        let peers = self.sync_peers();

        let mut rows = vec![SyncRow {
            id: me.id.clone(),
            name: me.name.clone(),
            kind: me.kind.clone(),
            address: format!("{}:{}", local_ip().unwrap_or_default(), me.port),
            paired: true,
            online: true,
            last_sync: String::new(),
            self_device: true,
        }];
        // **Online first**, then the order the peer book holds them — which is the
        // order they were first heard. It used to be "paired first": a device that
        // had announced sat below one that had not, which with pairing gone meant
        // the device actually on the network was the second one on the list.
        let mut ordered: Vec<&PeerRecord> = peers.iter().filter(|p| p.id != me.id).collect();
        ordered.sort_by_key(|p| now.saturating_sub(p.last_seen) >= RECENT_ENOUGH_SECS);
        for p in ordered {
            rows.push(SyncRow {
                id: p.id.clone(),
                name: p.name.clone(),
                kind: p.kind.clone(),
                address: if p.ip.is_empty() {
                    String::new()
                } else {
                    format!("{}:{}", p.ip, p.port)
                },
                paired: p.paired,
                online: p.last_seen > 0 && now.saturating_sub(p.last_seen) < 15,
                last_sync: p.last_sync.clone(),
                self_device: false,
            });
        }

        let log = self
            .sync_log()
            .into_iter()
            .map(|l| SyncLogRow {
                at: l.at,
                peer: l.peer,
                ok: l.ok,
                message: l.message,
            })
            .collect();

        let (running, unsyncable, busy, status) = match &self.sync {
            Some(s) => (s.running(), s.unsyncable.clone(), s.busy, s.status.clone()),
            None => (false, None, false, String::new()),
        };

        SyncView {
            running,
            unsyncable,
            self_id: me.id,
            self_name: me.name,
            self_address: rows[0].address.clone(),
            auto: self.sync_auto(),
            interval: self.sync_interval(),
            effective_interval: self.sync_effective_interval(),
            on_wifi: self.on_wifi,
            port: SYNC_PORT,
            discovery_port: DISCOVERY_PORT,
            busy,
            status,
            rows,
            log,
        }
    }

    // ---- the commands the page sends ----

    fn sync_send(&mut self, cmd: Cmd) -> Result<(), String> {
        let peer_id = match &cmd {
            Cmd::SyncWith(peer) => Some(peer.id.clone()),
            Cmd::PushWith(peer) => Some(peer.id.clone()),
            Cmd::PairWith(_) => None,
        };
        let cmds = {
            let sync = self.sync.as_ref().ok_or("同步还没启动")?;
            if let Some(id) = &peer_id {
                if sync.pending_syncs.contains(id) {
                    return Ok(());
                }
            }
            sync.cmds.clone()
        };
        cmds.send(cmd)
            .map_err(|_| "同步引擎已经不在了".to_string())?;
        if let (Some(id), Some(sync)) = (peer_id, self.sync.as_mut()) {
            sync.pending_syncs.insert(id);
            sync.busy = true;
        }
        Ok(())
    }

    pub(crate) fn sync_now(&mut self, peer_id: &str) -> Result<(), String> {
        // Any heard device (ADR-0029): the row exists because it announced, so
        // there is nothing left to ask before dialling it.
        let mut peer = self
            .sync_peers()
            .into_iter()
            .find(|p| p.id == peer_id)
            .ok_or_else(|| format!("没有这个设备: {peer_id}"))?;
        mark_outbound(&mut peer);
        self.sync_send(Cmd::SyncWith(peer))
    }

    /// The peers a round dials: one row per address the book holds, freshest
    /// first.
    ///
    /// Both the timer and the 刷新 press use this list. The timer applies
    /// `auto_round_eligible` on top (a paired row for a week, a stranger only
    /// while its hello is fresh); the press is the user's will, stated, and
    /// dials every address. A device whose beats are filtered — the case the
    /// multicast lock and the unicast hello each mend, and neither perfectly —
    /// can sit with a perfectly good address and a `last_seen` gone stale, and
    /// a round that skipped it would be the one failure no amount of discovery
    /// work could reach. A backgrounded phone makes that the *normal* case:
    /// the OS delivers its own beats but not an inbound push, so the pull is
    /// the only direction left.
    /// So the manual round dials the address and lets the round itself say
    /// whether anything answered.
    ///
    /// But a book holds *generations* per address — every reinstall of a
    /// desktop minted a new id, all pointing at the same machine — so the list
    /// goes through [`one_address_one_row`] before it goes to the worker:
    /// one dial per address, the alive device first, the dead addresses
    /// grinding their two-second timeouts at the back of the line. That
    /// collapse is what keeps the round the user pressed for in the first
    /// seconds instead of behind a wall of ghosts.
    ///
    /// This is deliberately a *different* list from the timer's
    /// ([`Session::peers_due_for_a_round`]), not a wider window on the same one:
    /// the two answers disagree on purpose, and each keeps its reason in its own
    /// doc comment instead of inheriting the other's.
    pub(crate) fn peers_with_an_address(&self) -> Vec<PeerRecord> {
        let me = self.sync_self_info().id;
        let peers: Vec<PeerRecord> = self
            .sync_peers()
            .into_iter()
            .filter(|p| p.id != me && !p.ip.is_empty())
            .collect();
        one_address_one_row(peers)
    }

    pub(crate) fn sync_now_all(&mut self) -> Result<(), String> {
        self.sync_ensure()?;
        let targets = self.peers_with_an_address();
        if targets.is_empty() {
            if let Some(sync) = self.sync.as_mut() {
                sync.status = "暂时没有发现可同步的设备".to_string();
            }
            return Ok(());
        }
        let names: Vec<String> = targets
            .iter()
            .map(|p| {
                if p.name.is_empty() {
                    p.id.clone()
                } else {
                    p.name.clone()
                }
            })
            .collect();
        for mut p in targets {
            mark_outbound(&mut p);
            self.sync_send(Cmd::SyncWith(p))?;
        }
        if let Some(s) = self.sync.as_mut() {
            s.status = format!("正在与 {} 同步…", names.join("、"));
        }
        Ok(())
    }

    /// Pair with a device that was discovered but has not been paired yet.
    pub(crate) fn sync_pair(&mut self, peer_id: &str) -> Result<(), String> {
        let peer = self
            .sync_peers()
            .into_iter()
            .find(|p| p.id == peer_id)
            .ok_or_else(|| format!("没有这个设备: {peer_id}"))?;
        if peer.ip.is_empty() {
            return Err("这个设备还没有地址 —— 等它下一次广播再试".to_string());
        }
        self.sync_send(Cmd::PairWith(peer))
    }

    pub(crate) fn sync_forget_peer(&mut self, peer_id: &str) -> Result<(), String> {
        self.sync_forget(peer_id)
    }

    /// A round with the device a scanned 二维码 named.
    ///
    /// The by-hand door the page used to lack: a network that filters UDP
    /// broadcast leaves 本网络上的设备 empty forever, and there was nothing the
    /// user could do about it. Now they can point a camera at the other device's
    /// code and get the same round the announcement would have produced.
    ///
    /// Deliberately not a second kind of round. The QR's fields become a
    /// [PeerRecord] written into the peer book by [`sync_note_device`] — the same
    /// call `Job::Discovered` makes — and then `Cmd::SyncWith` does the ordinary
    /// pull-merge-push, including asking the far side who it is and refusing a
    /// snapshot whose device id is not the one the code claimed. Everything after
    /// this line is code a LAN round has been exercising on every device already.
    ///
    /// What the scan adds is the address and the admission. A device found this
    /// way is `paired` for the same reason a heard one is (ADR-0029): there is no
    /// code to exchange on a network the user already stands on, and a push back
    /// from it has to be recognised as the peer we just dialled.
    pub(crate) fn sync_qr_pull(
        &mut self,
        id: &str,
        name: &str,
        address: &str,
    ) -> Result<(), String> {
        let id = id.trim();
        if id.is_empty() {
            return Err("这个二维码里没有设备 ID —— 请扫同步页出示的那一个".into());
        }
        if id == self.sync_self_info().id {
            return Err("这是本机自己的二维码".into());
        }
        let (ip, port) = split_address(address)?;

        // The peer book first, so the inbound half of the round recognises the
        // peer it is about to be pushed back to (see `Job::ApplyRemote`).
        self.sync_note_device(id, name.trim(), "", &ip, port, Some(true))?;
        let mut peer = self
            .sync_peers()
            .into_iter()
            .find(|p| p.id == id)
            .ok_or("没能把这台设备记到设备表里")?;
        // A QR pairing may have no device-kind metadata yet.
        mark_outbound(&mut peer);
        if peer.ip.is_empty() {
            return Err(format!("二维码里没有可用地址：{address}"));
        }

        self.sync_ensure()?;
        let label = if peer.name.is_empty() {
            peer.id.clone()
        } else {
            peer.name.clone()
        };
        if let Some(s) = self.sync.as_mut() {
            s.status = format!("正在通过二维码与 {label} 同步…");
        }
        self.sync_send(Cmd::SyncWith(peer))
    }

    // ---- the pump ----

    /// Answer whatever the engine's threads have queued, and fire the auto-sync
    /// timer. Returns whether anything happened, so the caller can decide
    /// whether the reply needs to carry a fresh view.
    ///
    /// The jobs are drained into a `Vec` first and handled afterwards, because
    /// handling one needs `&mut self` and a job held across that borrow would
    /// not compile. The jobs are the *shell's* work: the engine blocks its own
    /// threads until these are answered.
    pub(crate) fn sync_pump(&mut self) -> bool {
        let Some(sync) = self.sync.as_ref() else {
            return false;
        };
        let mut jobs = Vec::new();
        loop {
            match sync.jobs.try_recv() {
                Ok(job) => jobs.push(job),
                Err(TryRecvError::Empty) => break,
                // The engine is gone. Nothing left to answer.
                Err(TryRecvError::Disconnected) => break,
            }
        }

        // Discovery sends a beacon every four seconds. It refreshes `last_seen`
        // for routing decisions, but an unchanged sighting is not a UI change;
        // treating every queued job as a full view used to redraw the whole
        // workspace on every beacon.
        let mut changed = false;
        for job in jobs {
            match job {
                Job::ExportSnapshot { reply } => {
                    match self.sync_export() {
                        Ok(snap) => {
                            let _ = reply.send(snap);
                        }
                        Err(e) => {
                            // Dropping the sender is the loud answer: the peer's
                            // pull fails instead of being handed a snapshot that
                            // would read as "this device deleted everything".
                            self.sync_log_push("", false, &e).ok();
                            changed = true;
                        }
                    }
                }
                Job::ListLocalAttachments { reply } => {
                    // This build carries no attachments (the gate), so the honest
                    // answer is none and the peer fetches nothing.
                    let _ = reply.send(Vec::new());
                }
                Job::AttachmentBytes { reply, .. } => {
                    let _ = reply.send(Vec::new());
                }
                Job::ApplyRemote {
                    peer,
                    snapshot,
                    reply,
                    ..
                } => {
                    // **No pairing gate** (ADR-0029): a device that announced
                    // itself on this LAN is a device we sync with. The
                    // announcement already carries its id in cleartext every four
                    // seconds, so pairing was never a credential — it was a
                    // question asked twice. What replaces it is the announcement
                    // itself: `Job::Discovered` records the sender, and this branch
                    // is reached by a device already heard from. A push from an
                    // address we have *never* heard is still refused, which is the
                    // one distinction left standing. The desktop's pump asks the
                    // same one.
                    let inbound_push = peer.kind.is_empty();
                    let heard = self.sync_peers().iter().any(|p| p.id == peer.id);
                    if inbound_push && !heard {
                        let message = format!(
                            "{} 推送了快照，但它从未在网络上广播过 — 已拒绝",
                            if peer.name.is_empty() {
                                "未知设备"
                            } else {
                                &peer.name
                            }
                        );
                        self.sync_log_push(&peer.id, false, &message).ok();
                        let _ = reply.send(Err(message));
                        continue;
                    }
                    let before = self.sync_export().ok();
                    let result = self.sync_apply_remote(&snapshot, &peer);
                    // A peer sends its whole snapshot every round. Only a row
                    // change (or a newly logged refusal) needs a full workspace
                    // view; a no-op merge must not make the note list jump.
                    changed |= match (&before, &result) {
                        (Some(before), Ok(after)) => !same_snapshot_rows(before, after),
                        (_, Err(_)) | (None, Ok(_)) => true,
                    };
                    if let Ok(merged) = &result {
                        if inbound_push {
                            // The other side only commits its own shadow after
                            // receiving this successful HTTP response. The inbound
                            // merge is already applied, so retain the same base.
                            self.sync_store_shadow(&peer.id, merged).ok();
                            self.sync_note_synced(&peer.id, true).ok();
                        } else if let Some(sync) = self.sync.as_mut() {
                            // The worker still has to push this result back. Keep
                            // the prior shadow until that POST receives HTTP 200.
                            sync.pending_shadows.insert(peer.id.clone(), merged.clone());
                        }
                    }
                    let _ = reply.send(result);
                }
                Job::ApplyMerged { peer, snapshot, reply } => {
                    // The push-only round's answer: the peer merged this side's
                    // snapshot, and this state is what both sides now agree on.
                    // Adopting it runs the same write half an inbound round
                    // runs; the merge itself is not repeated — the answer **is**
                    // the merge's output. The shadow keys straight off the
                    // agreement, so the next push starts from here.
                    let before = self.sync_export().ok();
                    let result = self.sync_apply_remote(&snapshot, &peer);
                    if let Ok(merged) = &result {
                        self.sync_store_shadow(&peer.id, merged).ok();
                        self.sync_note_synced(&peer.id, true).ok();
                    }
                    let _ = reply.send(result.clone());
                    changed |= match (&before, &result) {
                        (Some(before), Ok(after)) => !same_snapshot_rows(before, after),
                        (_, Err(_)) | (None, Ok(_)) => true,
                    };
                }
                Job::InboundPair { device, ip, reply } => {
                    // Trust on the first exchange, the engine's own rule: both
                    // sides end up in each other's peer book.
                    let _ = reply.send(true);
                    self.sync_note_device(
                        &device.id,
                        &device.name,
                        &device.kind,
                        &ip,
                        device.port,
                        Some(true),
                    )
                    .ok();
                    self.sync_log_push(&device.name, true, "已加入").ok();
                    changed = true;
                }
                Job::Discovered { device, ip, via_hello } => {
                    // Hearing a device is the whole of admitting it (ADR-0029) —
                    // the same call the desktop's pump makes, so a device syncs
                    // with one shell or the other, never with only one of them.
                    // A stranger that arrived *by hello* — the route a one-off
                    // probe speaks too — starts unpaired: it earns its row one
                    // successful round later (see `sync_note_synced`), and if
                    // no round ever succeeds it evaporates on the engine's
                    // unpaired TTL instead of squatting in the book forever.
                    let now = quire_core::services::sync::engine::now_unix();
                    let known = self.sync_peers().iter().any(|p| p.id == device.id);
                    let paired = if via_hello && !known {
                        Some(false)
                    } else if via_hello {
                        None // keep whatever trust the row already earned
                    } else {
                        Some(true) // a repeated LAN announcement, as ADR-0029
                    };
                    let was_recent = self
                        .sync_peers()
                        .into_iter()
                        .find(|p| p.id == device.id)
                        .map(|p| {
                            p.last_seen > 0
                                && now.saturating_sub(p.last_seen) < RECENT_ENOUGH_SECS
                                && (p.name == device.name || device.name.is_empty())
                                && (p.kind == device.kind || device.kind.is_empty())
                                && (p.ip == ip || ip.is_empty())
                                && (p.port == device.port || device.port == 0)
                        })
                        .unwrap_or(false);
                    self.sync_note_device(
                        &device.id,
                        &device.name,
                        &device.kind,
                        &ip,
                        device.port,
                        paired,
                    )
                    .ok();
                    if !was_recent {
                        changed = true;
                    }
                }
                Job::Paired { device, ip } => {
                    self.sync_note_device(
                        &device.id,
                        &device.name,
                        &device.kind,
                        &ip,
                        device.port,
                        Some(true),
                    )
                    .ok();
                    self.sync_log_push(&device.name, true, "已加入").ok();
                    changed = true;
                }
                Job::SyncDone {
                    peer_id,
                    ok,
                    message,
                } => {
                    let pending = self
                        .sync
                        .as_mut()
                        .and_then(|sync| sync.pending_shadows.remove(&peer_id));
                    if ok {
                        if let Some(merged) = pending {
                            self.sync_store_shadow(&peer_id, &merged).ok();
                        }
                    }
                    if let Some(s) = self.sync.as_mut() {
                        s.pending_syncs.remove(&peer_id);
                        s.busy = !s.pending_syncs.is_empty();
                        if ok {
                            s.retry_after.remove(&peer_id);
                        } else {
                            s.retry_after.insert(
                                peer_id.clone(),
                                quire_core::services::sync::engine::now_unix() + 60,
                            );
                        }
                        s.status = if ok {
                            message.clone()
                        } else {
                            format!("同步失败：{message}")
                        };
                    }
                    self.sync_note_synced(&peer_id, ok).ok();
                    self.sync_log_push(&peer_id, ok, &message).ok();
                    // Success bookkeeping is visible next time the sync page is
                    // opened. Redrawing the workspace on every no-op success is
                    // what made two idle phones look like they refreshed forever.
                    changed |= !ok;
                }
                // The engine's own clock. This shell's interval lives in a
                // setting the user chose, so the timer is run below instead.
                Job::AutoTick => {}
            }
        }

        // The book's dead rows leave on the next pump: two weeks of silence
        // takes anything, a day takes a hello-only stranger that never earned
        // a round. Saving only on change keeps a quiet book from rewriting
        // itself every second.
        let now = quire_core::services::sync::engine::now_unix();
        {
            let peers = self.sync_peers();
            let pruned = quire_core::services::sync::engine::prune_peers(peers, now);
            if pruned.len() != self.sync_peers().len() {
                self.sync_set_peers(&pruned).ok();
                changed = true;
            }
        }

        // The auto-sync clock: a fresh content write is pushed inside
        // [`WRITE_KICK_SECS`] of the last keystroke — that IS the real-time
        // promise — and otherwise one reconciliation round per
        // [`RECONCILE_SECS`] catches what a push missed (a peer that was
        // frozen when the change fired, a cooled-down failure, drift).
        let auto = self.sync_auto();
        let dirty = self.dirty_at.get();
        let write_due = dirty > 0 && now.saturating_sub(dirty) >= WRITE_KICK_SECS;
        // The backstop cadence is the transport's, not a fixed minute: on
        // Wi-Fi it is [`AGGRESSIVE_INTERVAL`], because a backgrounded phone
        // cannot rely on the desktop's push reaching it (ColorOS cuts an app's
        // inbound traffic a few seconds after Home — see `SyncKeepAlive`), so
        // the phone has to *pull* the change. Off Wi-Fi the relaxed interval
        // stands: a phone on mobile data is not the place to dial the LAN.
        let cadence = self.sync_effective_interval().min(RECONCILE_SECS);
        let due = match self.sync.as_ref() {
            Some(s) => {
                auto && !s.busy
                    && s.running()
                    && (write_due || now.saturating_sub(s.last_auto) >= cadence)
            }
            None => false,
        };
        if due {
            if let Some(s) = self.sync.as_mut() {
                s.last_auto = now;
            }
            let was_write = write_due;
            self.dirty_at.set(0);
            // Both kinds of round dial every *eligible address the book holds*,
            // not just the peers still announcing. The write kick always did:
            // the push this side owes does not depend on the peer having spoken
            // recently. The reconciliation now does too, and that is what makes
            // a backgrounded phone work — its own beats may be heard, but an
            // inbound push to it is not delivered, so the pull must not wait for
            // a `last_seen` it cannot refresh. `auto_round_eligible` is the
            // bound: a paired row for a week, a stranger only while fresh, and
            // the failure cooldown below keeps a dead address from being dialled
            // every round.
            let peers = self
                .peers_with_an_address()
                .into_iter()
                .filter(|p| quire_core::services::sync::engine::auto_round_eligible(p, now))
                .collect::<Vec<_>>();
            let retry_after = self
                .sync
                .as_ref()
                .map(|s| s.retry_after.clone())
                .unwrap_or_default();
            let peers: Vec<_> = peers
                .into_iter()
                .filter(|p| retry_after.get(&p.id).map_or(true, |until| now >= *until))
                .collect();
            if !peers.is_empty() {
                for mut p in peers {
                    mark_outbound(&mut p);
                    // A settled write pushes only: the peer merges this side's
                    // snapshot and answers the agreement, and this side adopts
                    // it — one request, one merge on each end. The pull half of
                    // the round is the reconciliation's business (`SyncWith`,
                    // once a minute), where exporting the peer's whole library
                    // buys the changes this side has not seen.
                    if was_write {
                        self.sync_send(Cmd::PushWith(p)).ok();
                    } else {
                        self.sync_send(Cmd::SyncWith(p)).ok();
                    }
                }
            }
        }

        // The startup reconciliation: the engine's first pump does one full
        // pull-merge-push with every dialable peer, right now. A restart used
        // to wait out the reconciliation minute before it pulled what the
        // world wrote while this device was down — measured at ~54 seconds on
        // the desktop-phone matrix — when finding that out is the whole point
        // of a restart. Gated on auto like every other round; a manual-only
        // user still has 刷新.
        let startup_due = matches!(
            self.sync.as_ref(),
            Some(s) if s.running() && auto && !s.startup_synced && s.pending_syncs.is_empty()
        );
        if startup_due {
            if let Some(s) = self.sync.as_mut() {
                s.startup_synced = true;
            }
            let targets: Vec<_> = self
                .peers_with_an_address()
                .into_iter()
                .filter(|p| quire_core::services::sync::engine::auto_round_eligible(p, now))
                .collect();
            for mut p in targets {
                mark_outbound(&mut p);
                self.sync_send(Cmd::SyncWith(p)).ok();
            }
        }

        let now = quire_core::services::sync::engine::now_unix();
        let me = self.sync_self_info().id;
        let online: HashSet<String> = self
            .sync_peers()
            .into_iter()
            .filter(|p| {
                p.id != me
                    && p.last_seen > 0
                    && now.saturating_sub(p.last_seen) < RECENT_ENOUGH_SECS
            })
            .map(|p| p.id)
            .collect();
        if let Some(sync) = self.sync.as_mut() {
            if sync.visible_online != online {
                // A peer that just came online — the tablet woken up, the
                // desktop reopened — missed every push this side made while
                // it was gone. Its own return-to-foreground kick usually
                // covers the pull; this covers the push this side owed it,
                // now, rather than after the next reconciliation minute.
                if online.iter().any(|id| !sync.visible_online.contains(id)) {
                    sync.last_auto = 0;
                }
                sync.visible_online = online;
                changed = true;
            }
        }
        changed
    }

    // ---- export ----

    /// The whole workspace as the wire sees it.
    ///
    /// The write queue is flushed first: the last few seconds of typing live in
    /// the persistence queue, not in the file, and a snapshot that missed them
    /// would be a snapshot the peer merges as "you changed nothing".
    pub(crate) fn sync_export(&mut self) -> Result<SyncSnapshot, String> {
        self.persistence.force_flush().map_err(|e| e.to_string())?;
        let state = self.repo.load().map_err(|e| e.to_string())?;
        let attachments = self.repo.load_attachments().map_err(|e| e.to_string())?;
        if let Some(why) = unsyncable(&attachments) {
            return Err(why);
        }

        let me = self.sync_self_info();
        let mut snap = SyncSnapshot::default();
        snap.device_id = me.id;
        snap.device = me.name;
        snap.pages = state.pages.iter().map(SPage::from).collect();
        snap.blocks = state.blocks.iter().map(SBlock::from).collect();
        for board in &state.boards {
            snap.boards.push(SBoard::from(board));
            snap.board_nodes
                .extend(board.nodes.iter().map(SBoardNode::from));
            snap.board_edges
                .extend(board.edges.iter().map(SBoardEdge::from));
        }
        snap.attachments = attachments.iter().map(SAttachment::from).collect();
        // Empty by the gate — and *correctly* empty, which is the whole point of
        // refusing a library that has any: the merge must never see this device
        // claim a database row it did not carry.
        snap.databases = Vec::new();

        // The organizer is read from memory: it is loaded whole at startup and
        // folded on every write, so the catalog is the most current copy there is.
        let catalog = self.org.catalog();
        snap.notes = catalog.notes.iter().map(SNote::from).collect();
        snap.tasks = catalog.tasks.iter().map(STask::from).collect();
        snap.lists = catalog.lists.iter().map(STaskList::from).collect();
        Ok(snap)
    }

    // ---- apply ----

    /// Merge a peer's snapshot in, three ways against the shadow this peer last
    /// agreed, and write the result. Answers the merged snapshot so the caller
    /// can push it back and store it as the peer's shadow.
    pub(crate) fn sync_apply_remote(
        &mut self,
        remote: &SyncSnapshot,
        peer: &PeerRecord,
    ) -> Result<SyncSnapshot, String> {
        // A desktop library with a database or a picture in it is the ordinary
        // case, not a broken peer: refusing the whole round over it was this
        // side's own doing, because `replace_all` below keeps only what it can
        // write — so `databases` and `attachments` are dropped from the inbound
        // snapshot and the rest of the library merges. Dropping them here is what
        // keeps them out of the shadow too, which is the point: a shadow that
        // claimed a database this store cannot hold would read, on the next
        // round, as "this device deleted it". Attachment rows would be worse —
        // `sync_unsyncable` refuses to export a library that carries any, so the
        // first accepted batch would switch this device's sync off for good.
        let mut remote = remote.clone();
        let carried = remote.databases.len() + remote.attachments.len();
        remote.databases.clear();
        remote.attachments.clear();

        let local = self.sync_export()?;
        let shadow = self.sync_shadow(&peer.id);
        let peer_name = if remote.device.is_empty() {
            peer.name.clone()
        } else {
            remote.device.clone()
        };

        // ── the empty-snapshot gate ──────────────────────────────────────────
        //
        // A snapshot with nothing in it is the ordinary shape of a device that
        // was installed five minutes ago, or one whose store was reset, or one
        // whose own round failed to build. It is **not** a statement that the
        // user deleted everything, and a merge reads absence as a deletion — so
        // without this the first round with a fresh phone empties the library
        // that answered it, and the empty result is stored as the shadow, which
        // makes "empty" the two sides' new agreement and the loss permanent.
        //
        // The test is deliberately about *emptiness as a whole*, not about any
        // one collection: a user with a real library may legitimately have zero
        // tasks, or zero notes in the inbox, but not all of them at once, and
        // not when this side holds rows. Local emptiness is not a reason to
        // refuse — that is the ordinary first sync, where the peer is the one
        // with the library and this device is the newcomer.
        let remote_rows = remote.pages.len()
            + remote.blocks.len()
            + remote.boards.len()
            + remote.board_nodes.len()
            + remote.board_edges.len()
            + remote.notes.len()
            + remote.tasks.len()
            + remote.lists.len();
        let local_rows = local.pages.len()
            + local.blocks.len()
            + local.boards.len()
            + local.board_nodes.len()
            + local.board_edges.len()
            + local.notes.len()
            + local.tasks.len()
            + local.lists.len();
        if remote_rows == 0 && local_rows > 0 {
            let message = format!(
                "{peer_name} 发来的是一份空快照（本机有 {local_rows} 项）—— 已拒绝，\
                 这一轮没有动本机的任何数据"
            );
            self.sync_log_push(&peer_name, false, &message).ok();
            return Err(message);
        }

        // Say so in the log the sync page already draws: the round did run and
        // did move the pages, and a table the other device shows that this one
        // never grew is otherwise a silent difference between two libraries the
        // user was just told had synced.
        if carried > 0 {
            self.sync_log_push(
                &peer_name,
                true,
                &format!("其中 {carried} 项是数据库或附件 —— 本机不保存这些，没有同步进来"),
            )
            .ok();
        }

        let alloc = Allocators {
            page: Cell::new(seed(&local.pages, &remote.pages, |r| r.id)),
            block: Cell::new(seed(&local.blocks, &remote.blocks, |r| r.id)),
            note: Cell::new(seed(&local.notes, &remote.notes, |r| r.id)),
            task: Cell::new(seed(&local.tasks, &remote.tasks, |r| r.id)),
            list: Cell::new(seed(&local.lists, &remote.lists, |r| r.id)),
        };
        // The database layer's four allocators are constants: neither snapshot can
        // carry a database row by the time the merge sees them (this device answers
        // `databases = []`, an inbound one has them cleared above), so there is no
        // row to renumber. If that ever changes, these are the lines to fix.
        let mut next_attachment = || 1u64;
        let mut next_db = || 1u64;
        let mut next_property = || 1u64;
        let mut next_record = || 1u64;
        let mut next_view = || 1u64;
        let mut next_page = || {
            let v = alloc.page.get();
            alloc.page.set(v + 1);
            v
        };
        let mut next_block = || {
            let v = alloc.block.get();
            alloc.block.set(v + 1);
            v
        };
        let mut next_note = || {
            let v = alloc.note.get();
            alloc.note.set(v + 1);
            v
        };
        let mut next_task = || {
            let v = alloc.task.get();
            alloc.task.set(v + 1);
            v
        };
        let mut next_list = || {
            let v = alloc.list.get();
            alloc.list.set(v + 1);
            v
        };

        let mut new_uuid = || quire_core::core::organizer::new_uuid();

        let mut ctx = MergeCtx {
            next_page: &mut next_page,
            next_block: &mut next_block,
            next_attachment: &mut next_attachment,
            next_db: &mut next_db,
            next_property: &mut next_property,
            next_record: &mut next_record,
            next_view: &mut next_view,
            next_note: &mut next_note,
            next_task: &mut next_task,
            next_list: &mut next_list,
            new_uuid: &mut new_uuid,
        };
        let outcome = merge(&local, shadow.as_ref(), &remote, &peer_name, &mut ctx);
        let merged = outcome.merged;
        drop(ctx);

        // The merge's **conflicts** — both sides edited the same row, so the local
        // copy won and the peer's was dropped — are the one thing that happened in a
        // sync the page cannot otherwise explain: the row is not what the other
        // device shows, and nothing said why. They go into the log the page already
        // draws, which is this shell's version of the reference app's 冲突 list.
        for conflict in &outcome.conflicts {
            self.sync_log_push(&peer_name, true, &format!("冲突：{conflict}"))
                .ok();
        }

        // The document half, as one `PersistedState`. `meta` and `settings` are
        // read out first and handed straight back: `replace_all` deletes those two
        // tables, and the peer book and this device's identity live in them.
        self.persistence.force_flush().map_err(|e| e.to_string())?;
        let mut base = self.repo.load().map_err(|e| e.to_string())?;
        base.pages = merged.pages.iter().map(SPage::to_core).collect();
        base.blocks = merged.blocks.iter().map(SBlock::to_core).collect();
        base.boards = merged.board_rows();
        self.repo.replace_all(&base).map_err(|e| e.to_string())?;

        // The organizer is not part of a `PersistedState` — a bulk replace leaves
        // it alone on purpose — so its rows go back one `Change` at a time.
        let changes = organizer_changes(self.org.catalog(), &merged);
        if !changes.is_empty() {
            self.repo.apply(&changes).map_err(|e| e.to_string())?;
        }

        // Rebuild what is in memory from what is now in the file, and drop the
        // undo stacks: their entries name rows the merge may have replaced.
        self.reload_in_memory()?;

        // The merged snapshot becomes **this** device's when it is pushed back: the
        // peer keys its shadow by the sender's identity, and the sender of that push
        // is us.
        //
        // Without this the body still names whoever sent *us* the snapshot — the
        // desktop's id, because `merge` carries the remote's identity forward — so
        // the desktop receives a push from *itself*, does not find that id in its own
        // peer book, and answers 409. The pull half of the round has already landed by
        // then, so the data converges and the only visible symptom is a failed round
        // on the 同步 page; the desktop's own apply restamps for exactly this reason.
        let me = self.sync_self_info();
        let mut merged = merged;
        merged.device_id = me.id;
        merged.device = me.name;
        Ok(merged)
    }
}

/// The organizer's rows as the `Change`s that make the file match `merged`.
///
/// A row-level diff rather than a replace, because the organizer has no bulk
/// path: adds, updates and deletes against the catalog the session holds. Lists
/// go last so a task that moved out of a deleted list is written first.
/// Compare the workspace rows independent of catalog iteration order. The
/// bridge only needs a full view when this predicate says the merge changed
/// something the user can see.
fn same_snapshot_rows(left: &SyncSnapshot, right: &SyncSnapshot) -> bool {
    let mut left = left.clone();
    let mut right = right.clone();
    left.pages.sort_by_key(|row| row.id);
    right.pages.sort_by_key(|row| row.id);
    left.blocks.sort_by_key(|row| row.id);
    right.blocks.sort_by_key(|row| row.id);
    left.boards.sort_by(|a, b| a.uuid.cmp(&b.uuid));
    right.boards.sort_by(|a, b| a.uuid.cmp(&b.uuid));
    left.board_nodes.sort_by(|a, b| a.uuid.cmp(&b.uuid));
    right.board_nodes.sort_by(|a, b| a.uuid.cmp(&b.uuid));
    left.board_edges.sort_by(|a, b| a.uuid.cmp(&b.uuid));
    right.board_edges.sort_by(|a, b| a.uuid.cmp(&b.uuid));
    left.attachments.sort_by_key(|row| row.id);
    right.attachments.sort_by_key(|row| row.id);
    left.databases.sort_by_key(|row| row.id);
    right.databases.sort_by_key(|row| row.id);
    left.notes.sort_by_key(|row| row.id);
    right.notes.sort_by_key(|row| row.id);
    left.tasks.sort_by_key(|row| row.id);
    right.tasks.sort_by_key(|row| row.id);
    left.lists.sort_by_key(|row| row.id);
    right.lists.sort_by_key(|row| row.id);
    left == right
}

fn organizer_changes(local: &OrganizerCatalog, merged: &SyncSnapshot) -> Vec<Change> {
    let mut out = Vec::new();

    for row in &merged.notes {
        let core = row.to_core();
        match local.note(core.id) {
            Some(before) if before == &core => {}
            Some(_) => out.push(Change::NoteUpdated(core)),
            None => out.push(Change::NoteAdded(core)),
        }
    }
    for row in &local.notes {
        if !merged.notes.iter().any(|r| r.id == row.id.0) {
            out.push(Change::NoteDeleted { id: row.id });
        }
    }

    for row in &merged.tasks {
        let core = row.to_core();
        match local.task(core.id) {
            Some(before) if before == &core => {}
            Some(_) => out.push(Change::TaskUpdated(core)),
            None => out.push(Change::TaskAdded(core)),
        }
    }
    for row in &local.tasks {
        if !merged.tasks.iter().any(|r| r.id == row.id.0) {
            out.push(Change::TaskDeleted {
                id: TaskId(row.id.0),
            });
        }
    }

    for row in &merged.lists {
        let core = row.to_core();
        match local.list(core.id) {
            Some(before) if before == &core => {}
            Some(_) => out.push(Change::TaskListUpdated(core)),
            None => out.push(Change::TaskListAdded(core)),
        }
    }
    for row in &local.lists {
        if !merged.lists.iter().any(|r| r.id == row.id.0) {
            out.push(Change::TaskListDeleted {
                id: ListId(row.id.0),
            });
        }
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use quire_core::core::{Attachment, AttachmentId};
    use quire_core::services::sync::model::SDatabase;

    /// A fresh library in its own directory. No `testing` helper here: the core's
    /// scratch type is behind its own feature, and a temp directory is enough for
    /// a test that opens and throws it away.
    fn scratch(tag: &str) -> std::path::PathBuf {
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!("quire-sync-{tag}-{nanos}"));
        std::fs::create_dir_all(&dir).expect("scratch dir");
        dir
    }

    #[test]
    fn no_op_sync_comparison_ignores_catalog_order_but_detects_row_edits() {
        let page = |id, title: &str| SPage {
            id,
            title: title.into(),
            parent: None,
            ord: id,
            favorite: false,
            expanded: true,
            font: String::new(),
            full_width: false,
            small_text: false,
            icon: String::new(),
            cover: None,
            locked: false,
            template: false,
        };
        let mut left = SyncSnapshot::default();
        left.pages = vec![page(1, "one"), page(2, "two")];
        let mut right = SyncSnapshot::default();
        right.pages = vec![page(2, "two"), page(1, "one")];
        assert!(same_snapshot_rows(&left, &right));

        right.pages[1].title = "changed".into();
        assert!(!same_snapshot_rows(&left, &right));
    }

    /// A scanned address, in the three shapes a code can carry. The URL forms are
    /// the ones a hand-typed field would produce, and refusing them would be a
    /// puzzle with the answer already in the string.
    #[test]
    fn a_scanned_address_splits_into_host_and_port() {
        assert_eq!(
            split_address("192.168.1.5:5878").unwrap(),
            ("192.168.1.5".to_string(), 5878)
        );
        assert_eq!(
            split_address("192.168.1.5").unwrap(),
            ("192.168.1.5".to_string(), SYNC_PORT)
        );
        assert_eq!(
            split_address("http://192.168.1.5:5878/sync").unwrap(),
            ("192.168.1.5".to_string(), 5878)
        );
        assert!(split_address("").is_err(), "an empty code names no device");
        assert!(
            split_address("192.168.1.5:0").is_err(),
            "port 0 is not an address to dial"
        );
        assert!(
            split_address("192.168.1.5:abc").is_err(),
            "a bad port is a typo, not a host"
        );
    }

    /// The gate, which is the one thing that keeps a merge from reading absence as
    /// a deletion. Pure, so it costs nothing to pin.
    #[test]
    fn a_library_this_build_cannot_carry_is_refused_rather_than_half_synced() {
        assert!(unsyncable(&[]).is_none(), "an ordinary library syncs");

        let attachment = Attachment {
            id: AttachmentId(1),
            name: "a.png".into(),
            file: "1.png".into(),
            thumb: "1.cache.png".into(),
            mime: "image/png".into(),
            bytes: 1,
            width: 1,
            height: 1,
        };
        assert!(
            unsyncable(&[attachment]).is_some(),
            "an attachment row stops the sync: this device cannot send its bytes"
        );
    }

    /// What left the gate, and why it is worth a test of its own: a database
    /// *block* is not a database row. It arrives with the page it sits on, the way
    /// every other block does, and the old gate read it as the table itself — so one
    /// round with a desktop that had a table anywhere in its library was enough to
    /// answer `Some`, which is the answer that keeps the engine from starting at all:
    /// no server, no announcements, no pairing, and a line telling the user to sync
    /// with the desktop they had just synced with. The rows were never in that
    /// round's danger, since this build exports none and drops inbound ones.
    #[test]
    fn a_peers_table_does_not_switch_this_devices_sync_off() {
        let dir = scratch("table-block");
        let mut session = Session::open(dir.to_str().unwrap()).expect("open");
        session.dispatch(r#"{"op":"createPage","title":"带表格的页面"}"#);
        session.dispatch(r#"{"op":"appendBlock","kind":"database","text":""}"#);

        assert!(
            session.sync_unsyncable().is_none(),
            "the 同步 page still offers a round"
        );
        let snap = session
            .sync_export()
            .expect("a library with a table block exports");
        assert!(
            snap.blocks.iter().any(|b| b.kind == "database"),
            "the block itself travels, as part of its page"
        );
        assert!(
            snap.databases.is_empty(),
            "while the table's rows stay where they live"
        );

        let _ = std::fs::remove_dir_all(&dir);
    }

    /// **A paired address is a round's target even when its beats have stopped
    /// arriving.** The timer dials every eligible address, not only the peers
    /// inside the sixty-second announcing window: a backgrounded phone is the
    /// case that made this necessary — the OS may deliver its own beats but not
    /// an inbound push, so waiting for a fresh `last_seen` it cannot refresh
    /// would leave the phone pulling nothing. The seven-day `PEER_STALE_SECS`
    /// is the bound; a row older than that is a guess about an address DHCP may
    /// have reassigned and is not dialled.
    #[test]
    fn a_stale_but_paired_address_is_still_dialled() {
        let dir = scratch("target-rule");
        let mut session = Session::open(dir.to_str().unwrap()).expect("open");
        let now = quire_core::services::sync::engine::now_unix();

        // The row the announcement produces.
        session
            .sync_note_device(
                "dev-heard",
                "Tablet",
                "android",
                "192.168.1.8",
                5878,
                Some(true),
            )
            .expect("record the heard device");
        // A row from a peer book an older build wrote: heard, but never paired.
        session
            .sync_note_device(
                "dev-stale",
                "Phone",
                "android",
                "192.168.1.9",
                5878,
                Some(false),
            )
            .expect("record the stale row");
        // …and one that has left the building.
        session
            .sync_note_device(
                "dev-gone",
                "Laptop",
                "windows",
                "192.168.1.7",
                5878,
                Some(true),
            )
            .expect("record the departed device");
        // A week of silence is the other side of the same rule: the row is
        // still in the book (the page is also the record of what one has
        // synced with), but the timer stops guessing its address.
        session
            .sync_note_device(
                "dev-week-gone",
                "Old PC",
                "windows",
                "192.168.1.6",
                5878,
                Some(true),
            )
            .expect("record the week-old row");
        let mut peers = session.sync_peers();
        for p in peers.iter_mut() {
            if p.id == "dev-gone" {
                p.last_seen = now.saturating_sub(RECENT_ENOUGH_SECS + 60);
            }
            if p.id == "dev-week-gone" {
                p.last_seen =
                    now.saturating_sub(quire_core::services::sync::engine::PEER_STALE_SECS + 60);
            }
        }
        session.sync_set_peers(&peers).expect("write the book back");

        let targets: Vec<PeerRecord> = session
            .peers_with_an_address()
            .into_iter()
            .filter(|p| quire_core::services::sync::engine::auto_round_eligible(p, now))
            .collect();
        let ids: Vec<&str> = targets.iter().map(|p| p.id.as_str()).collect();
        assert!(
            ids.contains(&"dev-heard"),
            "a device that just announced is dialled: {ids:?}"
        );
        assert!(
            ids.contains(&"dev-stale"),
            "a row an older build left unpaired is still a device, not a stranger: {ids:?}"
        );
        assert!(
            ids.contains(&"dev-gone"),
            "a paired address is dialled even when its beats stopped arriving: {ids:?}"
        );
        assert!(
            !ids.contains(&"dev-week-gone"),
            "a week of silence is the bound: {ids:?}"
        );

        // The manual half is a different question: the 刷新 press is the user's
        // will, and the address in the book is everything it needs. The departed
        // laptop is dialled and costs the worker one timeout; leaving it out
        // would be a press answered 「no devices」 while a filtered-beat device
        // with a perfectly good address sat in the same book.
        //
        // Generations collapse: a book that holds two rows of one machine (an
        // older id beside the current one, same address) dials that machine
        // once — the freshest row — because every extra ghost is a handshake
        // the worker grinds through while the alive device waits.
        session
            .sync_note_device(
                "dev-gone-old",
                "Laptop",
                "windows",
                "192.168.1.7",
                5878,
                Some(true),
            )
            .expect("record the older generation");
        let mut peers = session.sync_peers();
        for p in peers.iter_mut() {
            if p.id == "dev-gone-old" {
                p.last_seen = now.saturating_sub(RECENT_ENOUGH_SECS + 600);
            }
        }
        session.sync_set_peers(&peers).expect("write the book back");

        let manual_peers = session.peers_with_an_address();
        let manual: Vec<&str> = manual_peers.iter().map(|p| p.id.as_str()).collect();
        assert!(
            manual.contains(&"dev-gone"),
            "the manual round dials the address, stale or not: {manual:?}"
        );
        assert!(
            manual.contains(&"dev-week-gone"),
            "the press is the user's will, and the week-old address is still in the book: {manual:?}"
        );
        assert!(
            manual.contains(&"dev-heard"),
            "and the ordinary rows travel with it: {manual:?}"
        );
        assert!(
            !manual.contains(&"dev-gone-old"),
            "one address, one row — the freshest generation: {manual:?}"
        );
        assert_eq!(
            manual.first(),
            Some(&"dev-heard"),
            "the device that is alive leads the round: {manual:?}"
        );

        let _ = std::fs::remove_dir_all(&dir);
    }

    /// The shell's half of the protocol, end to end and without a socket: export
    /// the local workspace, merge in a peer's snapshot three ways against the
    /// shadow that peer last agreed to, write the result, and read it back out of
    /// the session.
    #[test]
    fn a_peers_change_lands_and_survives_the_write() {
        let dir = scratch("apply");
        let mut session = Session::open(dir.to_str().unwrap()).expect("open");

        // Something to carry: a page, a block, and a note.
        session.dispatch(r#"{"op":"createPage","title":"本地页面"}"#);
        session.dispatch(r#"{"op":"appendBlock","kind":"paragraph","text":"本地正文"}"#);
        session.dispatch(r#"{"op":"orgAddNote","body":"本地笔记"}"#);

        let local = session.sync_export().expect("export");
        assert!(!local.pages.is_empty(), "the page travels");
        assert_eq!(local.notes.len(), 1, "the note travels");
        assert!(local.databases.is_empty(), "and nothing else does");

        // The peer last agreed to exactly this, then renamed the page and added a
        // reply — so `shadow == local` and both changes are the peer's to land.
        session.sync_store_shadow("peer-1", &local).expect("shadow");
        let mut remote = local.clone();
        remote.device_id = "peer-1".into();
        remote.device = "Peer".into();
        for p in &mut remote.pages {
            p.title = "对端改过的标题".into();
        }
        remote.notes.push(SNote {
            id: 99,
            uuid: String::new(),
            title: String::new(),
            body: "对端加的评论".into(),
            pinned: false,
            tags: Vec::new(),
            created: 1,
            edited: 1,
            ref_note: Some(local.notes[0].id),
            deleted_at: None,
            // A row written by a real peer always carries one; the desktop's funnel
            // stamps it on the way into `exec`, and a fixture without one would be
            // describing a row no shell can produce.
            rev: quire_core::core::organizer::rev(1_700_000_000_000, "peer-1"),
        });

        let peer = PeerRecord {
            id: "peer-1".into(),
            name: "Peer".into(),
            kind: "windows".into(),
            ip: "127.0.0.1".into(),
            port: SYNC_PORT,
            paired: true,
            last_seen: 0,
            last_sync: String::new(),
        };
        let merged = session.sync_apply_remote(&remote, &peer).expect("apply");

        // What the merge answered, and what the session now holds, are the same
        // thing — which is what the peer is told and what the next export says.
        assert!(merged.pages.iter().any(|p| p.title == "对端改过的标题"));
        let reply = merged
            .notes
            .iter()
            .find(|n| n.body == "对端加的评论")
            .expect("the peer's reply landed");
        assert_eq!(reply.ref_note, Some(local.notes[0].id));
        assert_eq!(merged.notes.len(), 2);

        let back = session.sync_export().expect("re-export");
        assert!(back.pages.iter().any(|p| p.title == "对端改过的标题"));
        let reread = back
            .notes
            .iter()
            .find(|n| n.body == "对端加的评论")
            .expect("and it survived the write");
        // The reply came back a *comment*: a note carrying its ref, which is the
        // whole of SPEC §四十一's 引用 — so a sync moves comments as comments.
        assert_eq!(reread.ref_note, Some(local.notes[0].id));

        // The peer book and the shadows are `settings` rows, and `replace_all`
        // deletes that table — so this is the assertion that it was handed back
        // what it took. (The peer *book* is written by the pump as devices are
        // heard; `apply` only stores the shadow, so the identity row is the other
        // settings row worth checking here.)
        assert!(
            session.sync_shadow("peer-1").is_some(),
            "the shadow must survive the bulk replace"
        );
        assert!(
            !session.sync_self_info().id.is_empty(),
            "and so must this device's identity"
        );

        let _ = std::fs::remove_dir_all(&dir);
    }

    /// A desktop library with a database or a picture in it is the ordinary case,
    /// so the phone has to merge the pages it *can* carry instead of refusing the
    /// round — and must not let the dropped rows into the shadow it agrees to.
    ///
    /// The shadow is the whole point of the second half of this test: a shadow
    /// holding a database this store cannot write would read, on the next round,
    /// as "this device deleted it" — and an accepted attachment row is worse still,
    /// because `sync_unsyncable` refuses to export a library that carries any, so
    /// one friendly round would switch this device's sync off for good.
    #[test]
    fn an_inbound_database_or_attachment_is_dropped_rather_than_refusing_the_round() {
        let dir = scratch("strip");
        let mut session = Session::open(dir.to_str().unwrap()).expect("open");
        session.dispatch(r#"{"op":"createPage","title":"本机页面"}"#);

        let local = session.sync_export().expect("export");
        session.sync_store_shadow("peer-1", &local).expect("shadow");
        let mut remote = local.clone();
        remote.device_id = "peer-1".into();
        remote.device = "Desktop".into();
        for page in &mut remote.pages {
            page.title = "对端改过的标题".into();
        }
        remote.databases.push(SDatabase {
            id: 77,
            name: "任务表".into(),
            template: String::new(),
            properties: Vec::new(),
            views: Vec::new(),
            records: Vec::new(),
            values: Vec::new(),
        });
        remote.attachments.push(SAttachment {
            id: 88,
            name: "图片".into(),
            file: "88.png".into(),
            thumb: String::new(),
            mime: "image/png".into(),
            bytes: 4,
            width: 0,
            height: 0,
        });

        let peer = PeerRecord {
            id: "peer-1".into(),
            name: "Desktop".into(),
            kind: "windows".into(),
            ip: "127.0.0.1".into(),
            port: SYNC_PORT,
            paired: true,
            last_seen: 0,
            last_sync: String::new(),
        };
        let merged = session
            .sync_apply_remote(&remote, &peer)
            .expect("the round runs");

        assert!(
            merged.pages.iter().any(|p| p.title == "对端改过的标题"),
            "the pages still merged"
        );
        assert!(
            merged.databases.is_empty() && merged.attachments.is_empty(),
            "and the rows this store cannot hold were not claimed"
        );

        let shadow = session.sync_shadow("peer-1").expect("shadow stored");
        assert!(
            shadow.databases.is_empty() && shadow.attachments.is_empty(),
            "the shadow this device agrees to carries nothing it does not have"
        );

        assert!(
            session
                .sync_log()
                .iter()
                .any(|line| line.message.contains("数据库或附件")),
            "the strip is said out loud on the 同步 page"
        );

        // The round must not have cost this device its next one.
        let back = session.sync_export().expect("re-export");
        assert!(back.attachments.is_empty(), "no attachment landed");

        let _ = std::fs::remove_dir_all(&dir);
    }

    /// **A content write pushes inside the kick window — no interval decides
    /// when the reader sees it.**
    ///
    /// The real-time promise rests on this branch: `dirty_at` older than
    /// [`WRITE_KICK_SECS`] fires a round even when nothing else is due, and a
    /// pump with nothing new and the reconciliation minute not reached fires
    /// nothing. The engine here is the real one, so the round really is
    /// queued against a peer whose address goes nowhere — the assertion is
    /// the *queue*, not the wire.
    #[test]
    fn a_fresh_write_pushes_inside_the_kick_window() {
        let dir = scratch("write-kick");
        let mut session = Session::open(dir.to_str().unwrap()).expect("open");
        session.sync_ensure().expect("engine starts");
        session
            .sync_note_device("dev-heard", "Tablet", "android", "192.168.1.8", 5878, Some(true))
            .expect("record the peer");

        // The engine's first pump runs the startup reconciliation — one full
        // round with every dialable peer — so the queue carries dev-heard
        // before the write's own clock has any say. Consume it, and silence
        // the arrival window the way a real first minute would have.
        session.sync_pump();
        assert!(
            session.sync.as_ref().unwrap().pending_syncs.contains("dev-heard"),
            "the startup reconciliation dials the book on the engine's first pump"
        );
        if let Some(s) = session.sync.as_mut() {
            s.pending_syncs.clear();
            s.busy = false;
            s.startup_synced = true;
        }

        // Nothing else due: the write is fresh (inside the kick window) and the
        // reconciliation minute has not run — the pump queues no round.
        let now = quire_core::services::sync::engine::now_unix();
        session.sync.as_mut().unwrap().last_auto = now;
        session.dirty_at.set(now.saturating_sub(WRITE_KICK_SECS / 2));
        session.sync_pump();
        assert!(
            session.sync.as_ref().unwrap().pending_syncs.is_empty(),
            "a write inside the debounce window waits for the next keystroke to settle"
        );

        // The write has settled: the round goes now, the stamp is cleared, and
        // the peer whose beats are fresh is who it dials.
        session.dirty_at.set(now.saturating_sub(WRITE_KICK_SECS + 1));
        session.sync_pump();
        let sync = session.sync.as_ref().unwrap();
        assert!(
            sync.pending_syncs.contains("dev-heard"),
            "a settled write pushes immediately: {:?}",
            sync.pending_syncs
        );
        assert_eq!(
            session.dirty_at.get(),
            0,
            "the stamp is consumed by the round it started"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// A conflict — both sides edited one row — is **said out loud**, whichever
    /// copy the revision settles on.
    ///
    /// The line is the only thing that can explain a row the other device shows
    /// differently: the merge picks a winner deterministically (core ADR-0004), so
    /// the two ends agree afterwards, but nothing else on the 同步 page would say
    /// that a write happened here and is no longer the one displayed. It is this
    /// shell's version of the reference app's 冲突 list. Here the local edit is the
    /// *later* one, so it is the copy that stands — which is the revision's answer,
    /// not a preference for the local side.
    #[test]
    fn a_merge_conflict_is_written_to_the_sync_log() {
        let dir = scratch("conflict-log");
        let mut session = Session::open(dir.to_str().unwrap()).expect("open");
        session.dispatch(r#"{"op":"orgAddNote","body":"原始"}"#);

        let local = session.sync_export().expect("export");
        assert_eq!(local.notes.len(), 1);
        session.sync_store_shadow("peer-1", &local).expect("shadow");

        // The peer changed the note's text…
        let mut remote = local.clone();
        remote.device_id = "peer-1".into();
        remote.device = "Peer".into();
        for note in &mut remote.notes {
            note.body = "对端改的".into();
        }
        // …and so did this device, after the shadow was taken: two concurrent
        // writes to one row are the shape the merge has to settle by the revision,
        // and this device's is the later one.
        let id = local.notes[0].id;
        session.dispatch(&format!(
            r#"{{"op":"orgNoteContent","note":{id},"body":"本机改的","tags":""}}"#
        ));

        let peer = PeerRecord {
            id: "peer-1".into(),
            name: "Peer".into(),
            kind: "windows".into(),
            ip: "127.0.0.1".into(),
            port: SYNC_PORT,
            paired: true,
            last_seen: 0,
            last_sync: String::new(),
        };
        let merged = session.sync_apply_remote(&remote, &peer).expect("apply");
        let body = merged
            .notes
            .iter()
            .find(|n| n.id == id)
            .expect("the note")
            .body
            .clone();
        assert_eq!(body, "本机改的", "the local edit is the one that keeps");

        let logged: Vec<String> = session
            .sync_log()
            .into_iter()
            .filter(|l| l.message.starts_with("冲突："))
            .map(|l| l.message)
            .collect();
        assert_eq!(logged.len(), 1, "one conflict, one line: {logged:?}");
        assert!(
            logged[0].contains("note"),
            "and it names the row: {logged:?}"
        );

        let _ = std::fs::remove_dir_all(&dir);
    }
}
