// SPDX-License-Identifier: GPL-3.0-or-later
use crate::auth::{TurnCredentials, parse_turn_credentials};
use anyhow::{Result, bail};
use base64::Engine;
use serde_json::{Value, json};
use std::collections::BTreeMap;
use std::sync::{LazyLock, Mutex};
use std::time::Duration;
use tokio::sync::watch;

const CONTRACT: &str = "MCRF_CSQTT_VK_ACCOUNT_BRIDGE_1";
const REPLY: &str = "TURN_CREDS|";
type Outcome = Option<Option<TurnCredentials>>;

struct Pending {
    nonce: String,
    result: watch::Sender<Outcome>,
}

static REQUESTS: LazyLock<Mutex<BTreeMap<String, Pending>>> =
    LazyLock::new(|| Mutex::new(BTreeMap::new()));

pub(crate) fn enabled() -> bool {
    cfg!(target_os = "android") && std::env::var_os(CONTRACT).is_some_and(|value| value == "1")
}

fn valid_key(link: &str) -> bool {
    let hash = ["https://vk.ru/call/join/", "https://vk.com/call/join/"]
        .iter()
        .find_map(|prefix| link.strip_prefix(prefix))
        .unwrap_or(link);
    (16..=512).contains(&hash.len())
        && hash.bytes().all(|c| c.is_ascii_alphanumeric() || b"_-=".contains(&c))
}

pub(crate) async fn request(link: &str) -> Result<TurnCredentials> {
    if !valid_key(link) {
        bail!("invalid VK call");
    }

    let (nonce, mut result, announce) = {
        let mut pending = REQUESTS.lock().unwrap();
        if let Some(request) = pending.get(link) {
            (request.nonce.clone(), request.result.subscribe(), false)
        } else {
            if pending.len() >= 6 {
                bail!("too many pending VK calls");
            }
            let mut random = [0; 16];
            getrandom::fill(&mut random).map_err(|_| anyhow::anyhow!("could not initialize VK request"))?;
            let nonce: String = random.iter().map(|byte| format!("{byte:02x}")).collect();
            let (sender, receiver) = watch::channel(None);
            pending.insert(link.to_owned(), Pending { nonce: nonce.clone(), result: sender });
            (nonce, receiver, true)
        }
    };

    if announce {
        use std::io::Write;
        // Android may merge stderr with stdout. Start a fresh line and emit
        // the complete short frame together so diagnostics cannot split it.
        let frame = format!("\nVK_AUTH_REQUIRED|{link}|{nonce}\n");
        let mut output = std::io::stdout().lock();
        if output.write_all(frame.as_bytes()).and_then(|_| output.flush()).is_err() {
            retire(link, &nonce);
            bail!("unable to request VK account authorization");
        }
        let link = link.to_owned();
        let nonce = nonce.clone();
        tokio::spawn(async move {
            tokio::time::sleep(Duration::from_secs(35)).await;
            retire(&link, &nonce);
        });
    }

    loop {
        let next = result.borrow_and_update().clone();
        if let Some(outcome) = next {
            return outcome.ok_or_else(|| anyhow::anyhow!("VK account authorization cancelled"));
        }
        if result.changed().await.is_err() {
            bail!("VK account authorization timed out");
        }
    }
}

fn retire(link: &str, nonce: &str) {
    let mut pending = REQUESTS.lock().unwrap();
    if pending.get(link).is_some_and(|request| request.nonce == nonce) {
        pending.remove(link);
    }
}

/// Consumes private frames before the normal stdin diagnostics, even if disabled.
pub(crate) fn receive(line: &str) -> bool {
    let Some(fields) = line.strip_prefix(REPLY) else { return false; };
    if enabled() && line.len() <= 16_384 {
        let mut parts = fields.splitn(3, '|');
        if let (Some(link), Some(nonce), Some(payload)) = (parts.next(), parts.next(), parts.next()) {
            complete(link, nonce, payload);
        }
    }
    true
}

fn complete(link: &str, nonce: &str, payload: &str) {
    let mut pending = REQUESTS.lock().unwrap();
    if !pending.get(link).is_some_and(|request| request.nonce == nonce) {
        return;
    }
    let result = if payload == "cancel" {
        None
    } else {
        let Some(value) = credentials(payload) else { return; };
        Some(value)
    };
    if let Some(request) = pending.remove(link) {
        request.result.send_replace(Some(result));
    }
}

fn credentials(payload: &str) -> Option<TurnCredentials> {
    let decoded = base64::engine::general_purpose::STANDARD.decode(payload).ok()?;
    let value: Value = serde_json::from_slice(&decoded).ok()?;
    let user = value.get("u")?.as_str()?;
    let pass = value.get("p")?.as_str()?;
    let urls = value.get("urls")?.as_array()?;
    if [user, pass].iter().any(|field| field.is_empty() || field.len() > 1024 || field.chars().any(char::is_control))
        || urls.is_empty() || urls.len() > 16 {
        return None;
    }
    parse_turn_credentials(&json!({"turn_server": {"username": user, "credential": pass, "urls": urls}})).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn account_reply_requires_the_matching_call_and_nonce() {
        let link = "fixture_call_1234567890";
        let nonce = "0123456789abcdef0123456789abcdef";
        let (sender, receiver) = watch::channel(None);
        REQUESTS.lock().unwrap().insert(link.into(), Pending { nonce: nonce.into(), result: sender });
        complete("other_call_1234567890", nonce, "cancel");
        complete(link, "different-nonce", "cancel");
        complete(link, nonce, "not-valid-base64");
        assert!(receiver.borrow().is_none());
        complete(link, nonce, "cancel");
        assert!(matches!(&*receiver.borrow(), Some(None)));
    }

    #[test]
    fn account_credentials_validate_turn_without_returning_other_provider_fields() {
        let payload = base64::engine::general_purpose::STANDARD.encode(
            br#"{"u":"fixture","p":"fixture-pass","urls":["turn:192.0.2.1:3478"]}"#,
        );
        let result = credentials(&payload).unwrap();
        assert_eq!(&*result.username, "fixture");
        assert_eq!(&*result.password, "fixture-pass");
        assert_eq!(result.server_addresses.len(), 1);
        assert!(receive("TURN_CREDS|malformed-private-frame"));
        assert!(!receive("STOP"));
    }
}
