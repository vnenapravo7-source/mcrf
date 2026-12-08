"""Use exact browser fingerprints exported by the pinned uTLS source."""

import re


_PRESET = re.compile(
    r"^\s*(Hello[A-Za-z0-9]+_[A-Za-z0-9_]+)"
    r"[ \t]*=[ \t]*(?:ClientHelloID\{|Hello[A-Za-z0-9_]+\b)",
    re.MULTILINE,
)
_REJECTION = '\tdefault:\n\t\treturn utls.ClientHelloID{}, E.New("unknown uTLS fingerprint: ", name)'
_LOOKUP = "func uTLSClientHelloID(name string) (utls.ClientHelloID, error) {\n\tswitch name {"
_RESOLVE = "\tid, err := uTLSClientHelloID(options.UTLS.Fingerprint)"
_COMPATIBLE = '''func mcrfResolveUTLSFingerprint(name string, logger logger.ContextLogger) (utls.ClientHelloID, error) {
	id, err := uTLSClientHelloID(name)
	if err == nil {
		return id, nil
	}
	name = mcrfNormalizeUTLSFingerprint(name)
	if len(name) == 0 || len(name) > 128 || strings.Trim(name, "_") == "" {
		return id, E.New("invalid uTLS fingerprint name")
	}
	for i := 0; i < len(name); i++ {
		c := name[i]
		if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_') {
			return id, E.New("invalid uTLS fingerprint name")
		}
	}
	// Try a current browser preset for a name the installed library cannot resolve.
	// Never emit the input name, which comes from a subscription or a custom profile.
	fallback := "chrome"
	family, _, _ := strings.Cut(strings.TrimPrefix(name, "hello"), "_")
	switch family {
	case "chrome", "firefox", "edge", "safari", "ios", "android":
		fallback = family
	}
	logger.Warn("TLS fingerprint unavailable; using ", fallback)
	return uTLSClientHelloID(fallback)
}

func mcrfNormalizeUTLSFingerprint(name string) string {
	return mcrfUTLSNameSeparators.Replace(strings.ToLower(strings.TrimSpace(name)))
}

var mcrfUTLSNameSeparators = strings.NewReplacer("-", "_", ".", "_")

'''


def expose_exact_browser_presets(client_source: str, library_source: str) -> str:
    presets = sorted(set(_PRESET.findall(library_source)))
    if not presets or len(presets) != len({name.lower() for name in presets}):
        raise ValueError("Pinned uTLS browser presets are missing or ambiguous")
    if any(client_source.count(anchor) != 1 for anchor in (_REJECTION, _LOOKUP, _RESOLVE)):
        raise ValueError("Pinned uTLS resolution anchors changed")
    cases = "".join(
        f'\tcase "{name.lower()}", "{name.lower()[5:]}":\n\t\treturn utls.{name}, nil\n'
        for name in presets
    )
    return (client_source.replace(_RESOLVE, "\tid, err := mcrfResolveUTLSFingerprint(options.UTLS.Fingerprint, logger)")
            .replace(_LOOKUP, _COMPATIBLE + _LOOKUP.replace("switch name", "switch mcrfNormalizeUTLSFingerprint(name)"))
            .replace(_REJECTION, cases + _REJECTION))
