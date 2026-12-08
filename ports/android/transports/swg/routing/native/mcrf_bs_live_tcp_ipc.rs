//! Private one-shot observation of the current owner's protected TCP subset.
use super::{MAX_ROWS, Snapshot};
use std::{fmt::Write, net::SocketAddr, sync::Mutex, time::{Duration, Instant}};

const COMMAND: &str = "BS_NATIVE_LIVE_TCP";
const RESPONSE: &str = "MCRF_BS_LIVE_TCP_RESULT";
const MAX_REQUEST_BYTES: usize = 60;
const MAX_RESPONSE_BYTES: usize = 4096;
const MIN_INTERVAL: Duration = Duration::from_secs(1);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Request {
    generation: u64,
    id: u64,
}

#[derive(Default)]
struct Last {
    id: u64,
    sent: Option<Instant>,
}

#[derive(Default)]
pub(crate) struct Requests(Mutex<Last>);

pub(crate) fn handles(line: &str) -> bool {
    line == COMMAND || line.strip_prefix(COMMAND).is_some_and(|tail| tail.starts_with('|'))
}

fn number(text: &str) -> Option<u64> {
    if text.is_empty() || text.starts_with('0') || !text.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    text.parse().ok().filter(|number| *number <= i64::MAX as u64)
}

fn parse(line: &str, expected_generation: u64) -> Option<Request> {
    if line.len() > MAX_REQUEST_BYTES { return None; }
    let mut fields = line.split('|');
    if fields.next()? != COMMAND { return None; }
    let generation = number(fields.next()?)?;
    let id = number(fields.next()?)?;
    if fields.next().is_some() || generation != expected_generation { return None; }
    Some(Request { generation, id })
}

impl Requests {
    pub(crate) fn admit(&self, line: &str, generation: u64, now: Instant) -> Option<u64> {
        let request = parse(line, generation)?;
        let mut last = self.0.lock().ok()?;
        if request.id <= last.id { return None; }
        last.id = request.id;
        if last.sent.is_some_and(|previous| now.saturating_duration_since(previous) < MIN_INTERVAL) {
            return None;
        }
        last.sent = Some(now);
        Some(request.id)
    }
}

pub(crate) fn format(generation: u64, id: u64, snapshot: Option<Snapshot>) -> Option<String> {
    let snapshot = match snapshot {
        Some(snapshot) if snapshot.rows.len() <= MAX_ROWS => snapshot,
        Some(_) => return None,
        None => return Some(format!("{RESPONSE} {generation} {id} unavailable")),
    };
    let status = if snapshot.truncated { "truncated" } else { "complete" };
    let mut line = format!("{RESPONSE} {generation} {id} {status}");
    for row in snapshot.rows {
        if row.port() == 0 || row.ip().is_unspecified() { return None; }
        // Strip the IPv6 scope: the wire carries only numeric destination and port.
        write!(line, " {}", SocketAddr::new(row.ip(), row.port())).ok()?;
    }
    if line.len() > MAX_RESPONSE_BYTES { return None; }
    Some(line)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_generation_and_canonical_signed_positive_numbers_required() {
        assert!(handles(COMMAND));
        assert!(handles("BS_NATIVE_LIVE_TCP|42|1"));
        assert!(!handles("BS_NATIVE_LIVE_TCP_OTHER|42|1"));
        assert_eq!(parse("BS_NATIVE_LIVE_TCP|42|1", 42), Some(Request { generation: 42, id: 1 }));
        for input in ["BS_NATIVE_LIVE_TCP|43|1", "BS_NATIVE_LIVE_TCP|42|0", "BS_NATIVE_LIVE_TCP|42|01",
                      "BS_NATIVE_LIVE_TCP|42|+1", "BS_NATIVE_LIVE_TCP|42|1|2", "BS_NATIVE_LIVE_TCP|42|1 ",
                      "BS_NATIVE_LIVE_TCP|42|9223372036854775808", "BS_NATIVE_LIVE_TCP|42|2\n"] {
            assert_eq!(parse(input, 42), None, "{input}");
        }
    }

    #[test]
    fn replay_wrong_generation_and_throttled_ids_cannot_enqueue() {
        let requests = Requests::default();
        let now = Instant::now();
        assert_eq!(requests.admit("BS_NATIVE_LIVE_TCP|43|9", 42, now), None);
        assert_eq!(requests.admit("BS_NATIVE_LIVE_TCP|42|1", 42, now), Some(1));
        assert_eq!(requests.admit("BS_NATIVE_LIVE_TCP|42|2", 42, now), None);
        assert_eq!(requests.admit("BS_NATIVE_LIVE_TCP|42|2", 42, now + MIN_INTERVAL), None);
        assert_eq!(requests.admit("BS_NATIVE_LIVE_TCP|42|3", 42, now + MIN_INTERVAL), Some(3));
    }

    #[test]
    fn formats_explicit_empty_truncated_and_unavailable_without_raw_data() {
        let empty = Snapshot { rows: vec![], truncated: false };
        assert_eq!(format(42, 1, Some(empty)).unwrap(), "MCRF_BS_LIVE_TCP_RESULT 42 1 complete");
        let row: SocketAddr = "[2001:db8::1%3]:8444".parse().unwrap();
        let full = Snapshot { rows: vec![row; MAX_ROWS], truncated: true };
        let line = format(42, 2, Some(full)).unwrap();
        assert_eq!(line.split_whitespace().count(), MAX_ROWS+4);
        assert!(line.starts_with("MCRF_BS_LIVE_TCP_RESULT 42 2 truncated [2001:db8::1]:8444"));
        assert!(!line.contains('%'));
        assert!(line.len() < MAX_RESPONSE_BYTES);
        assert_eq!(format(42, 3, None).unwrap(), "MCRF_BS_LIVE_TCP_RESULT 42 3 unavailable");
        assert!(format(42, 4, Some(Snapshot { rows: vec![row; MAX_ROWS+1], truncated: false })).is_none());
    }
}
