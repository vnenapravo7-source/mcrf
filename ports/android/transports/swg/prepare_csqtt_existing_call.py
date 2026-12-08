"""Install the Android-authenticated existing-call broker into an owned Rust source."""
from pathlib import Path

SOURCE = Path(__file__).with_name("mcrf_vk_existing_call.rs")


def apply(crate):
    main = crate / "main.rs"
    auth = crate / "auth.rs"
    main_source = main.read_text(encoding="utf-8")
    auth_source = auth.read_text(encoding="utf-8")
    mode = "    pub async fn get_credentials(&self, link: &str, stream_id: usize) -> Result<TurnCredentials> {"
    line = "            let line = line.trim();"
    if main_source.count("mod auth;") != 1 or auth_source.count(mode) != 1:
        raise ValueError("CSQTT VK credential entry point changed")
    if main_source.count(line) != 1 or (crate / SOURCE.name).exists():
        raise ValueError("CSQTT VK stdin boundary changed or already prepared")
    main_source = main_source.replace("mod auth;", "mod auth;\nmod mcrf_vk_existing_call;")
    main_source = main_source.replace(line, line + """
            if crate::mcrf_vk_existing_call::receive(line) {
                continue;
            }""")
    auth_source = auth_source.replace(mode, mode + """
        #[cfg(target_os = "android")]
        if crate::mcrf_vk_existing_call::enabled() {
            return crate::mcrf_vk_existing_call::request(link).await;
        }""")
    auth.write_text(auth_source, encoding="utf-8", newline="\n")
    main.write_text(main_source, encoding="utf-8", newline="\n")
    (crate / SOURCE.name).write_bytes(SOURCE.read_bytes())
