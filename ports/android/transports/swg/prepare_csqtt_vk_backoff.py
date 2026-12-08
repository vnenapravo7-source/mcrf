"""Fail-closed auth overlay for fresh 2.5.1 and 2.5.2/3 adapters only.

Never edits pinned inputs. Host cooldown IPC and per-native auth admission
complement each other; neither rotates IP/account or discards saved hashes.
"""
import hashlib
import re
from pathlib import Path

HERE = Path(__file__).resolve().parent


def once(source, old, new):
    if source.count(old) != 1:
        raise ValueError("VK backoff source anchor changed")
    return source.replace(old, new, 1)


def terminal_guest_refusal(auth):
    # Apply to every pinned CSQTT adapter, including the legacy worker layouts.
    # The existing typed rejection ends this call without discarding other calls.
    legacy_ok = "\n        if is_fatal_call_error(code, message) {"
    modern_ok = "\n        if is_fatal_call_error(code, &message) {"
    if (legacy_ok in auth) == (modern_ok in auth):
        raise ValueError("VK guest refusal source anchor changed")
    for boundary in ("\n    if is_fatal_call_error(code, message) {", legacy_ok if legacy_ok in auth else modern_ok):
        indent = boundary[1:boundary.index("if")]
        upgraded = boundary.replace("if is_fatal", "if code == 980 || is_fatal", 1)
        auth = once(auth, boundary, upgraded + "\n" + indent + "    if code == 980 {\n" + indent +
                    '        crate::log_error!("[VK Auth] VK API error code=980: Call requires auth");\n' +
                    indent + "    }")
    return auth


def terminal_guest_refusal_worker_20(worker):
    # 2.0 has neither CallUnavailable handling in workers nor per-hash cancellation.
    worker = once(worker, "auth::{TurnCredentials, VkAuth}", "auth::{CallUnavailable, TurnCredentials, VkAuth}")
    worker = once(worker, "                state: tokio::sync::Mutex::new(None),",
                  "                state: tokio::sync::Mutex::new(None),\n                guest_denied: AtomicBool::new(false),")
    worker = once(worker, "    pub state: tokio::sync::Mutex<Option<TurnCredentials>>,",
                  "    pub state: tokio::sync::Mutex<Option<TurnCredentials>>,\n    guest_denied: AtomicBool,")
    worker = once(worker, "        let mut state = self.state.lock().await;\n        if let Some(creds)",
                  "        let mut state = self.state.lock().await;\n        if self.guest_denied.load(Ordering::Acquire) { return None; }\n        if let Some(creds)")
    worker = once(worker, "            Err(error) => {\n                crate::log_error!(\n                    \"[КРЕД #{}] Ошибка:",
                  "            Err(error) => {\n                if error.downcast_ref::<CallUnavailable>().is_some_and(|call| call.code == 980) {\n"
                  "                    self.guest_denied.store(true, Ordering::Release);\n                    return None;\n                }\n"
                  "                crate::log_error!(\n                    \"[КРЕД #{}] Ошибка:")
    return once(worker, "            if context.cancel.is_cancelled() {\n                return;\n            }\n        };\n        if !context.start_pacer",
                "            if context.cancel.is_cancelled() || group_creds.guest_denied.load(Ordering::Acquire) {\n"
                "                return;\n            }\n        };\n        if !context.start_pacer")


def apply_legacy_guest_refusal(crate, generation):
    auth = crate / "auth.rs"
    sources = {auth: terminal_guest_refusal(auth.read_text(encoding="utf-8"))}
    if generation == "g20":
        worker = crate / "worker.rs"
        sources[worker] = terminal_guest_refusal_worker_20(worker.read_text(encoding="utf-8"))
    for path, source in sources.items():
        path.write_text(source, encoding="utf-8", newline="\n")


def transform(auth, worker, js):
    auth = terminal_guest_refusal(auth)
    entry = "    pub async fn get_credentials(&self, link: &str, stream_id: usize) -> Result<TurnCredentials> {"
    auth = once(auth, entry, entry + "\n        mcrf_vk_backoff::fetch(self, link, stream_id).await\n    }\n\n"
                "    async fn mcrf_fetch_credentials(&self, link: &str, stream_id: usize) -> Result<TurnCredentials> {")
    auth = once(auth, "impl VkAuth {", '#[path = "mcrf_vk_backoff.rs"]\npub(crate) mod mcrf_vk_backoff;\n\nimpl VkAuth {')
    # A typed provider limit is terminal for this attempt, NOT a reason to try
    # another auth path/account. Original successful manual paths stay intact.
    auth = once(auth, "                Err(auto_js_error) => {", "                Err(auto_js_error) if auto_js_error.downcast_ref::<VkRateLimitError>().is_some() => Err(auto_js_error),\n                Err(auto_js_error) => {")
    auth = once(auth, "                        Err(auto_error) => {", "                        Err(auto_error) if auto_error.downcast_ref::<VkRateLimitError>().is_some() => return Err(auto_error),\n                        Err(auto_error) => {")
    worker = once(worker, """        let _guard = tokio::select! {
            _ = self.context.cancel.cancelled() => return None,
            _ = self.availability.cancel.cancelled() => return None,
            guard = self.context.credential_pacer.lock() => guard,
        };""", """        // Admission is inside auth.get_credentials: two concurrent NEW
        // requests, a short shared cooldown lock and a bounded queue wait.
        // Do not hold the historical one-slot pacer across auth/retry sleeps.""")
    old = """let delay = if error.downcast_ref::<VkRateLimitError>().is_some() || failures >= 5 {
                    self.failures.store(0, Ordering::Relaxed);
                    Duration::from_secs(30)
                } else {"""
    new = """let delay = if let Some(limit) = error.downcast_ref::<VkRateLimitError>() {
                    self.failures.store(0, Ordering::Relaxed);
                    limit.cooldown.max(Duration::from_secs(30))
                } else if failures >= 5 {
                    self.failures.store(0, Ordering::Relaxed);
                    Duration::from_secs(30)
                } else {"""
    worker = once(worker, old, new)
    auth=once(auth,"async fn post_empty(client: &Client, endpoint: &str, profile: &Profile) -> Result<Value> {",
              "async fn post_empty(client: &Client, endpoint: &str, profile: &Profile) -> Result<Value> {\n    mcrf_vk_backoff::provider_allowed()?;")
    auth=once(auth,"    let mut headers = browser_headers(profile)?;",
              "    mcrf_vk_backoff::provider_allowed()?;\n    let mut headers = browser_headers(profile)?;")
    # These exact response classifications must publish BEFORE an already-
    # admitted peer can resume at its NEXT internal request boundary.
    pattern=r"return Err\(VkRateLimitError \{(.*?)\n(\s*)\}\n\s*\.into\(\)\);"
    auth,count=re.subn(pattern,lambda m:"return Err(mcrf_vk_backoff::limited(VkRateLimitError {"+m.group(1)+"\n"+m.group(2)+"}));",auth,flags=re.S)
    if count<6:
        raise ValueError("VK typed response classification boundaries changed")
    # The account broker formerly flattened provider limits into anyhow text,
    # so the auth layer could not distinguish them from a retryable failure.
    js = once(js, "use crate::auth::{TurnCredentials, parse_turn_credentials};",
              "use crate::auth::{TurnCredentials, parse_turn_credentials, VkRateLimitError, VkRateLimitType};")
    js = once(js, "            Err(error) => last_error = Some(error),",
              "            Err(error) if error.downcast_ref::<VkRateLimitError>().is_some() => return Err(error),\n            Err(error) => last_error = Some(error),")
    js = once(js, "    let body = form(fields);", "    crate::auth::mcrf_vk_backoff::provider_allowed()?;\n    let body = form(fields);")
    js = once(js, "    if !status.is_success() {", "    if status.as_u16() == 429 {\n        return Err(mcrf_api_error(\"429\", \"HTTP request limit\"));\n    }\n    if !status.is_success() {")
    if js.count('bail!("API {code}: {message}");') != 2:
        raise ValueError("VK JS error boundary changed")
    js = js.replace('bail!("API {code}: {message}");', 'return Err(mcrf_api_error(&code, message));')
    js = once(js, "fn check_api_error(value: &Value) -> Result<()> {", '''fn mcrf_api_error(code: &str, message: &str) -> anyhow::Error {
    let kind = match code {
        "9" => Some((VkRateLimitType::FloodControl, 60)),
        "6" | "29" | "429" => Some((VkRateLimitType::RateLimit, 30)),
        _ => None,
    };
    if let Some((limit_type, seconds)) = kind {
        // Bootstrap may fail before worker auth starts. Publish the same fixed
        // typed status there too; never expose provider/token payloads.
        return crate::auth::mcrf_vk_backoff::limited(VkRateLimitError { limit_type, code: code.parse().unwrap_or(0),
            message: "VK отклонил запрос; повтор отложен".to_owned(),
            cooldown: Duration::from_secs(seconds) });
    }
    anyhow::anyhow!("API {code}: {message}")
}

fn check_api_error(value: &Value) -> Result<()> {''')
    return auth, worker, js


def apply(crate):
    paths = [crate / name for name in ("auth.rs", "worker.rs", "vk_js_calls.rs")]
    original = [p.read_text(encoding="utf-8") for p in paths]
    updated = transform(*original)  # Validate ALL anchors before any writes.
    for path, source in zip(paths, updated):
        path.write_text(source, encoding="utf-8", newline="\n")
    module = HERE / "mcrf_vk_backoff.rs"
    (crate / module.name).write_bytes(module.read_bytes())
    return {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in (Path(__file__), module)}


def apply_turn_retirement(crate):
    """Keep the original TURN driver alive long enough to finish Refresh(0)."""
    path = crate / "session.rs"
    source = path.read_text(encoding="utf-8")
    source = once(source, "const DEALLOCATE_TIMEOUT: Duration = Duration::from_millis(700);",
                  "const DEALLOCATE_TIMEOUT: Duration = Duration::from_millis(1800);")
    old = "let _ = tokio::time::timeout(DEALLOCATE_TIMEOUT, allocation.deallocate()).await;"
    if source.count(old) != 4:
        raise ValueError("TURN retirement source boundaries changed")
    source = source.replace(old, "finish_turn_deallocation(&allocation).await;")
    boundary = "async fn await_session_task("
    source = once(source, boundary, """async fn finish_turn_deallocation(allocation: &TurnAllocation) {
    if tokio::time::timeout(DEALLOCATE_TIMEOUT, allocation.deallocate()).await.is_err() {
        crate::log_error!("[TURN][STOP] не дождались завершения освобождения канала");
    }
}

""" + boundary)
    path.write_text(source, encoding="utf-8", newline="\n")
