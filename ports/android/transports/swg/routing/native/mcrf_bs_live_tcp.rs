//! Session-local inventory of protected TCP forwards backed by connected sockets.
use std::{collections::BTreeMap, net::SocketAddr, sync::{Arc, Mutex}};

#[path = "mcrf_bs_live_tcp_ipc.rs"]
pub(crate) mod ipc;

const MAX_ROWS: usize = 64;

#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Snapshot {
    pub rows: Vec<SocketAddr>,
    pub truncated: bool,
}

#[derive(Default)]
struct State {
    closed: bool,
    next_id: u64,
    rows: BTreeMap<u64, SocketAddr>,
    unlisted: usize,
}

#[derive(Clone, Default)]
pub(crate) struct Registry(Arc<Mutex<State>>);

#[derive(Clone, Copy)]
enum Entry {
    Listed(u64),
    Unlisted,
}

pub(crate) struct Ticket {
    registry: Arc<Mutex<State>>,
    entry: Entry,
}

impl Registry {
    #[cfg(test)]
    pub fn snapshot(&self) -> Option<Snapshot> {
        self.with_snapshot(|sample| sample)
    }

    // The callback must be nonblocking. In the owner, it only formats and
    // enqueues a bounded record. Holding the lock orders enqueue against close.
    pub fn with_snapshot<T>(&self, action: impl FnOnce(Snapshot) -> T) -> Option<T> {
        let state = self.0.lock().ok()?;
        if state.closed { return None; }
        Some(action(Snapshot {
            rows: state.rows.values().copied().collect(),
            truncated: state.unlisted != 0,
        }))
    }

    pub fn close(&self) {
        if let Ok(mut state) = self.0.lock() {
            state.closed = true;
            state.rows.clear();
            state.unlisted = 0;
        }
    }

    pub fn add_connected(&self, destination: SocketAddr) -> Option<Ticket> {
        let mut state = self.0.lock().ok()?;
        if state.closed || destination.port() == 0 || destination.ip().is_unspecified() {
            return None;
        }
        let entry = match state.next_id.checked_add(1) {
            Some(id) if state.rows.len() < MAX_ROWS => {
                state.next_id = id;
                let _ = state.rows.insert(id, destination);
                Entry::Listed(id)
            }
            _ => {
                state.unlisted = state.unlisted.checked_add(1)?;
                Entry::Unlisted
            }
        };
        Some(Ticket { registry: self.0.clone(), entry })
    }
}

impl Drop for Ticket {
    fn drop(&mut self) {
        let Ok(mut state) = self.registry.lock() else { return; };
        if state.closed { return; }
        match self.entry {
            Entry::Listed(id) => { let _ = state.rows.remove(&id); }
            Entry::Unlisted => { state.unlisted -= 1; }
        }
    }
}

/// Rust drops the real socket (and its existing network lease) before the diagnostic ticket.
pub(crate) struct Connected<T> {
    pub socket: T,
    _ticket: Option<Ticket>,
}

impl<T> Connected<T> {
    pub fn new(socket: T, destination: SocketAddr, registry: Option<&Registry>) -> Self {
        let ticket = registry.and_then(|registry| registry.add_connected(destination));
        Self { socket, _ticket: ticket }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_ipv4_ipv6_and_duplicate_endpoints_follow_individual_leases() {
        let registry = Registry::default();
        let v4 = "192.0.2.1:443".parse().unwrap();
        let v6 = "[2001:db8::a]:8444".parse().unwrap();
        let one = registry.add_connected(v4).unwrap();
        let two = registry.add_connected(v4).unwrap();
        let three = registry.add_connected(v6).unwrap();
        assert_eq!(registry.snapshot(), Some(Snapshot { rows: vec![v4, v4, v6], truncated: false }));
        drop(two);
        assert_eq!(registry.snapshot().unwrap().rows, vec![v4, v6]);
        drop((one, three));
        assert!(registry.snapshot().unwrap().rows.is_empty());
    }

    #[test]
    fn reports_incomplete_while_omitted_live_sockets_remain() {
        let registry = Registry::default();
        let destination = "192.0.2.8:80".parse().unwrap();
        let mut rows: Vec<_> = (0..MAX_ROWS).map(|_| registry.add_connected(destination).unwrap()).collect();
        let omitted = registry.add_connected(destination).unwrap();
        assert_eq!(registry.snapshot().unwrap(), Snapshot { rows: vec![destination; MAX_ROWS], truncated: true });
        drop(rows.pop());
        assert!(registry.snapshot().unwrap().truncated);
        drop(omitted);
        assert!(!registry.snapshot().unwrap().truncated);
    }

    #[test]
    fn disposal_with_retained_tickets_never_restores_a_stale_snapshot() {
        let registry = Registry::default();
        let other_session = Registry::default();
        let destination = "192.0.2.8:80".parse().unwrap();
        let ticket = registry.add_connected(destination).unwrap();
        registry.close();
        assert!(registry.snapshot().is_none());
        assert!(registry.add_connected(destination).is_none());
        drop(ticket);
        assert!(registry.snapshot().is_none());
        assert!(other_session.snapshot().unwrap().rows.is_empty());
    }

    #[test]
    fn retirement_is_ordered_against_the_bounded_enqueue() {
        use std::{sync::mpsc, thread, time::Duration};
        let registry = Registry::default();
        let ticket = registry.add_connected("192.0.2.8:443".parse().unwrap()).unwrap();
        let (began, started) = mpsc::sync_channel(0);
        let (allow_emit, emitting) = mpsc::sync_channel(0);
        let producer = registry.clone();
        let snapshot = thread::spawn(move || producer.with_snapshot(|sample| {
            began.send(()).unwrap();
            emitting.recv().unwrap();
            sample
        }));
        started.recv().unwrap();
        // If the callback had dropped the registry guard before enqueue, this
        // try_lock would succeed while the publish is deliberately paused.
        assert!(matches!(registry.0.try_lock(), Err(std::sync::TryLockError::WouldBlock)));
        let closer = registry.clone();
        let (closed, committed) = mpsc::sync_channel(1);
        let close = thread::spawn(move || {
            closer.close();
            closed.send(()).unwrap();
        });
        allow_emit.send(()).unwrap();
        assert_eq!(snapshot.join().unwrap().unwrap().rows.len(), 1);
        committed.recv_timeout(Duration::from_secs(2)).unwrap();
        close.join().unwrap();
        drop(ticket);
        assert!(registry.with_snapshot(|_| panic!("closed snapshot must not enqueue")).is_none());
    }

    #[test]
    fn connected_socket_is_dropped_before_its_ticket_on_scope_cancel() {
        struct Socket(Registry);
        impl Drop for Socket {
            fn drop(&mut self) { assert_eq!(self.0.snapshot().unwrap().rows.len(), 1); }
        }
        let registry = Registry::default();
        let socket = Socket(registry.clone());
        let scope = Connected::new(socket, "192.0.2.8:443".parse().unwrap(), Some(&registry));
        drop(scope);
        assert!(registry.snapshot().unwrap().rows.is_empty());
    }
}
