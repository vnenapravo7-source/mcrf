//go:build android

// SPDX-License-Identifier: GPL-3.0-or-later
package xrayprimary

import (
	"bytes"
	"encoding/json"
	_ "github.com/xtls/xray-core/app/observatory"
	_ "github.com/xtls/xray-core/app/observatory/burst"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/proxy/dns"
	_ "github.com/xtls/xray-core/proxy/hysteria"
	_ "github.com/xtls/xray-core/proxy/loopback"
	_ "github.com/xtls/xray-core/proxy/shadowsocks"
	_ "github.com/xtls/xray-core/transport/internet/tagged/taggedimpl"
	"net/netip"
	"strings"
)

// FullProfileContract identifies native graph/DNS/routing preservation in the primary module.
func FullProfileContract() string { return "MCRF_XRAY_PRIMARY_FULL_PROFILE_V2" }

func fullProfileGraph(raw json.RawMessage, mode string) (map[string]any, any, error) {
	reject := func() (map[string]any, any, error) { return nil, nil, errProfile }
	if mode != "server" && mode != "mcrf" {
		return reject()
	}
	var profile map[string]any
	if len(raw) > 128*1024 || json.Unmarshal(raw, &profile) != nil || profile == nil {
		return reject()
	}
	allowed := map[string]bool{"outbounds": true, "inbounds": true, "routing": true, "dns": true, "policy": true, "stats": true, "observatory": true, "burstObservatory": true}
	for key := range profile {
		if !allowed[key] {
			return reject()
		}
	}
	// File references, process/browser controls and raw socket overrides are never
	// authorized by downloading a subscription. Inline certificates remain data.
	var safe func(any) bool
	safe = func(value any) bool {
		switch node := value.(type) {
		case map[string]any:
			for key, item := range node {
				switch strings.ToLower(key) {
				case "certificatefile", "keyfile", "masterkeylog", "sockopt", "sendthrough", "usebrowserforwarding", "usebrowserdialer":
					return false
				}
				if !safe(item) {
					return false
				}
			}
		case []any:
			if len(node) > 16384 {
				return false
			}
			for _, item := range node {
				if !safe(item) {
					return false
				}
			}
		case string:
			if strings.HasPrefix(node, "ext:") || strings.HasPrefix(node, "ext-ip:") || strings.HasPrefix(node, "ext-site:") {
				return false
			}
		}
		return true
	}
	if !safe(profile) {
		return reject()
	}
	outputs, ok := profile["outbounds"].([]any)
	if !ok || len(outputs) < 1 || len(outputs) > 256 {
		return reject()
	}
	tags := map[string]bool{}
	protocols := map[string]bool{"vless": true, "vmess": true, "trojan": true, "hysteria": true, "shadowsocks": true, "freedom": true, "blackhole": true, "dns": true}
	for _, item := range outputs {
		out, ok := item.(map[string]any)
		if !ok {
			return reject()
		}
		tag, _ := out["tag"].(string)
		protocol, _ := out["protocol"].(string)
		if tag == "" || len(tag) > 256 || tags[tag] || !protocols[protocol] {
			return reject()
		}
		tags[tag] = true
	}
	inputs, ok := profile["inbounds"].([]any)
	if !ok || len(inputs) < 1 || len(inputs) > 8 {
		return reject()
	}
	inboundTags := map[string]bool{}
	var sniffing any
	var sniffingJSON string
	socksSeen := false
	normalizedSniffing := func(value any) string {
		encoded, _ := json.Marshal(value)
		var copy map[string]any
		if json.Unmarshal(encoded, &copy) != nil {
			return string(encoded)
		}
		if overrides, ok := copy["destOverride"].([]any); ok {
			filtered := []any{}
			for _, v := range overrides {
				if v != "quic" {
					filtered = append(filtered, v)
				}
			}
			copy["destOverride"] = filtered
		}
		result, _ := json.Marshal(copy)
		return string(result)
	}
	for index, item := range inputs {
		inbound, ok := item.(map[string]any)
		if !ok {
			return reject()
		}
		protocol, _ := inbound["protocol"].(string)
		tag, _ := inbound["tag"].(string)
		if (protocol != "socks" && protocol != "http") || tag == "" || inboundTags[tag] {
			return reject()
		}
		inboundTags[tag] = true
		encoded := normalizedSniffing(inbound["sniffing"])
		if index == 0 {
			sniffing = inbound["sniffing"]
			sniffingJSON = encoded
		} else if encoded != sniffingJSON {
			return reject()
		}
		// HTTP cannot carry QUIC. Preserve the SOCKS input's UDP sniffing exactly;
		// differing QUIC settings between two SOCKS listeners are not equivalent.
		if protocol == "socks" {
			if socksSeen {
				a, _ := json.Marshal(sniffing)
				b, _ := json.Marshal(inbound["sniffing"])
				if string(a) != string(b) {
					return reject()
				}
			}
			sniffing = inbound["sniffing"]
			socksSeen = true
		}
	}
	const inputTag = "vpn"
	if mode == "mcrf" {
		delete(profile, "routing")
		delete(profile, "dns")
		delete(profile, "observatory")
		delete(profile, "burstObservatory")
	} else if raw, exists := profile["routing"]; exists {
		routing, ok := raw.(map[string]any)
		if !ok {
			return reject()
		}
		balancers := map[string]bool{}
		if values, exists := routing["balancers"]; exists {
			rows, ok := values.([]any)
			if !ok || len(rows) > 256 {
				return reject()
			}
			for _, item := range rows {
				b, ok := item.(map[string]any)
				if !ok {
					return reject()
				}
				tag, _ := b["tag"].(string)
				if tag == "" || balancers[tag] {
					return reject()
				}
				balancers[tag] = true
				if fallback, ok := b["fallbackTag"].(string); ok && !tags[fallback] {
					return reject()
				}
			}
		}
		if values, exists := routing["rules"]; exists {
			rules, ok := values.([]any)
			if !ok || len(rules) > 4096 {
				return reject()
			}
			for _, item := range rules {
				rule, ok := item.(map[string]any)
				if !ok {
					return reject()
				}
				if tag, ok := rule["outboundTag"].(string); ok && !tags[tag] {
					return reject()
				}
				if tag, ok := rule["balancerTag"].(string); ok && !balancers[tag] {
					return reject()
				}
				if matches, exists := rule["inboundTag"]; exists {
					names, ok := matches.([]any)
					if !ok || len(names) != len(inboundTags) {
						return reject()
					}
					seen := map[string]bool{}
					for _, name := range names {
						tag, ok := name.(string)
						if !ok || !inboundTags[tag] || seen[tag] {
							return reject()
						}
						seen[tag] = true
					}
					// Distinct per-listener policies cannot be collapsed into one app ingress.
					// Only an OR covering every original input is semantically equivalent.
					rule["inboundTag"] = []any{inputTag, "local-proxy"}
				}
			}
		}
	}

	delete(profile, "inbounds")
	profile["log"] = map[string]any{"loglevel": "warning", "access": "none"}
	return profile, sniffing, nil
}

// Keep the provider's unconditional proxy group when replacing its routing
// rules with local rules. A list's first outbound may be an unavailable member.
type fullProfileProxyDefault struct {
	balancer    map[string]any
	profile     map[string]any
	outboundTag string
}

func fullProfileDefaultProxy(raw json.RawMessage) (*fullProfileProxyDefault, error) {
	profile, _, err := fullProfileGraph(raw, "server")
	if err != nil {
		return nil, err
	}
	routing, _ := profile["routing"].(map[string]any)
	rules, _ := routing["rules"].([]any)
	for _, value := range rules {
		rule := value.(map[string]any)
		if kind, exists := rule["type"]; exists && kind != "field" {
			continue
		}
		unconditional := true
		for key := range rule {
			switch key {
			case "type", "network", "inboundTag", "ruleTag", "outboundTag", "balancerTag":
			default:
				unconditional = false
			}
		}
		if !unconditional {
			continue
		}
		networks := map[string]bool{}
		switch value := rule["network"].(type) {
		case nil:
			networks["tcp"], networks["udp"] = true, true
		case string:
			for _, name := range strings.Split(value, ",") {
				networks[strings.TrimSpace(name)] = true
			}
		case []any:
			for _, name := range value {
				if text, ok := name.(string); ok {
					networks[text] = true
				}
			}
		}
		if len(networks) != 2 || !networks["tcp"] || !networks["udp"] {
			continue
		}
		// The pinned router prioritizes an explicit outbound even when both exist.
		if tag, _ := rule["outboundTag"].(string); tag != "" {
			return &fullProfileProxyDefault{outboundTag: tag, profile: profile}, nil
		}
		tag, _ := rule["balancerTag"].(string)
		if tag == "" {
			return nil, nil
		}
		balancers, _ := routing["balancers"].([]any)
		for _, value := range balancers {
			balancer := value.(map[string]any)
			if balancer["tag"] == tag {
				return &fullProfileProxyDefault{balancer: balancer, profile: profile}, nil
			}
		}
		return nil, errProfile
	}
	return nil, nil
}

// Select still applies upstream prefix matching. Expanding against the original
// tags preserves that membership, including descendants, without selecting a new
// helper whose name is outside every original tag's prefix namespace.
func fullProfileOriginalSelectors(value any, tags []string, stringList bool) ([]any, error) {
	var prefixes []string
	switch source := value.(type) {
	case nil:
	case string:
		if !stringList {
			return nil, errProfile
		}
		prefixes = strings.Split(source, ",")
	case []any:
		for _, value := range source {
			prefix, ok := value.(string)
			if !ok {
				return nil, errProfile
			}
			prefixes = append(prefixes, prefix)
		}
	default:
		return nil, errProfile
	}
	if stringList && len(prefixes) == 0 {
		return nil, errProfile // The pinned balancer also rejects an empty list.
	}
	selected := []any{}
	for _, tag := range tags {
		for _, prefix := range prefixes {
			if strings.HasPrefix(tag, prefix) {
				selected = append(selected, tag)
				break
			}
		}
	}
	return selected, nil
}

func fullProfileIsolateSelectors(profile map[string]any, originalTags []string, helperNamespace string) error {
	routing, _ := profile["routing"].(map[string]any)
	balancers, _ := routing["balancers"].([]any)
	for _, value := range balancers {
		balancer := value.(map[string]any)
		selectors, err := fullProfileOriginalSelectors(balancer["selector"], originalTags, true)
		if err != nil {
			return err
		}
		if len(selectors) == 0 {
			// The native parser requires a nonempty selector list even when the
			// source pool selected no member and relies on its fallback.
			selectors = []any{helperNamespace + "-unmatched-source-selector"}
		}
		balancer["selector"] = selectors
	}
	for _, key := range []string{"observatory", "burstObservatory"} {
		if value, exists := profile[key]; exists {
			if value == nil {
				continue // Native JSON null means the optional observer is absent.
			}
			observer, ok := value.(map[string]any)
			if !ok {
				return errProfile
			}
			selectors, err := fullProfileOriginalSelectors(observer["subjectSelector"], originalTags, false)
			if err != nil {
				return err
			}
			observer["subjectSelector"] = selectors
		}
	}
	return nil
}

func fullProfileHelperNamespace(tags []string) (string, error) {
	if len(tags) > 512 {
		return "", errProfile
	}
	safe := func(candidate string) bool {
		for _, tag := range tags {
			if strings.HasPrefix(candidate, tag) || strings.HasPrefix(tag, candidate) {
				return false
			}
		}
		return true
	}
	if candidate := "mcrf-full-profile-owned"; safe(candidate) {
		return candidate, nil
	}
	// Each nonempty original tag can exclude at most one distinct first rune.
	// 513 private-use first runes therefore suffice for the bounded 512 tags.
	for i := 0; i <= 512; i++ {
		candidate := string(rune(0xe000+i)) + "-mcrf-full-profile-owned"
		if safe(candidate) {
			return candidate, nil
		}
	}
	return "", errProfile
}

func prepareFullProfile(raw json.RawMessage, mode string, plan settings) (*core.Config, settings, error) {
	reject := func() (*core.Config, settings, error) { return nil, settings{}, errProfile }
	if plan.Schema != contract || plan.Mode != "vpn" || plan.MTU < 1280 || plan.MTU > 9000 || plan.FakeIP || plan.FakeIPv6 || plan.AWGRelay != nil || len(plan.DNS) < 1 || len(plan.DNS) > 4 {
		return reject()
	}
	for _, address := range plan.DNS {
		if !numericUnicast(address) {
			return reject()
		}
	}
	if plan.DoHURL != "" {
		if len(plan.DNS) != 1 || !netip.MustParseAddr(plan.DNS[0]).Is4() {
			return reject()
		}
		if _, err := dohTarget(string(plan.DoHURL)); err != nil {
			return reject()
		}
	}
	graph, sniffing, err := fullProfileGraph(raw, mode)
	if err != nil {
		return reject()
	}
	outputs := graph["outbounds"].([]any)
	originalTags := make([]string, 0, len(outputs))
	first := outputs[0].(map[string]any)["tag"].(string)
	plan.proxyTag = first
	tags := map[string]bool{}
	for _, out := range outputs {
		item := out.(map[string]any)
		originalTags = append(originalTags, item["tag"].(string))
		tags[item["tag"].(string)] = true
		if item["protocol"] != "blackhole" && item["protocol"] != "dns" {
			stream, ok := item["streamSettings"].(map[string]any)
			if !ok {
				stream = map[string]any{}
				item["streamSettings"] = stream
			}
			// Provider sockopt overrides were rejected above. The host supplies
			// only instance DNS, so sniffed names never use Android's resolver.
			stream["sockopt"] = map[string]any{"domainStrategy": "ForceIP"}
		}
	}
	var defaultBalancer map[string]any
	var balanceIngress string
	var explicitDefault string
	helperNamespace, err := fullProfileHelperNamespace(originalTags)
	if err != nil {
		return reject()
	}
	if mode == "mcrf" {
		proxyDefault, err := fullProfileDefaultProxy(raw)
		if err != nil {
			return reject()
		}
		if proxyDefault != nil && proxyDefault.outboundTag != "" {
			plan.proxyTag = proxyDefault.outboundTag
			explicitDefault = proxyDefault.outboundTag
		}
		if proxyDefault != nil && proxyDefault.balancer != nil {
			if fullProfileIsolateSelectors(proxyDefault.profile, originalTags, helperNamespace) != nil {
				return reject()
			}
			defaultBalancer = proxyDefault.balancer
			tag := helperNamespace + "-proxy"
			balanceIngress = tag + "-in"
			plan.proxyTag = tag
			tags[tag] = true
			outputs = append(outputs, map[string]any{"tag": tag, "protocol": "loopback", "settings": map[string]any{"inboundTag": balanceIngress}})
			for _, key := range []string{"observatory", "burstObservatory"} {
				if value, exists := proxyDefault.profile[key]; exists {
					graph[key] = value
				}
			}
		}
	}
	// Only host-owned ingress survives. All provider listeners have been validated
	// for equivalent policy before replacing them with this borrowed-TUN ingress.
	tun := map[string]any{"tag": "vpn", "protocol": "tun", "settings": map[string]any{"name": "mcrf-primary", "mtu": plan.MTU}}
	if sniffing != nil {
		tun["sniffing"] = sniffing
	}
	inputs := []any{tun}
	if plan.LocalProxy != nil {
		input, err := plan.LocalProxy.inbound()
		if err != nil {
			return reject()
		}
		if sniffing != nil {
			input["sniffing"] = sniffing
		}
		inputs = append(inputs, input)
	}
	graph["inbounds"] = inputs
	if mode == "server" {
		if len(plan.AddressRules) != 0 || plan.DoHURL != "" || len(plan.DNS) != 1 || plan.DNS[0] != "198.18.0.53" {
			return reject()
		}
		dns, ok := graph["dns"].(map[string]any)
		if !ok {
			return reject()
		}
		servers, ok := dns["servers"].([]any)
		if !ok || len(servers) == 0 {
			return reject()
		}
		if fullProfileIsolateSelectors(graph, originalTags, helperNamespace) != nil {
			return reject()
		}
		tag := helperNamespace + "-dns"
		graph["outbounds"] = append(outputs, map[string]any{"tag": tag, "protocol": "dns", "settings": map[string]any{}})
		routing, ok := graph["routing"].(map[string]any)
		if !ok {
			routing = map[string]any{}
			graph["routing"] = routing
		}
		rules, _ := routing["rules"].([]any)
		routing["rules"] = append([]any{map[string]any{"type": "field", "inboundTag": []any{"vpn", "local-proxy"}, "ip": []any{"198.18.0.53/32"}, "port": "53", "outboundTag": tag}}, rules...)
	} else {
		// Host resolves transport hostnames through its explicit server-bootstrap
		// policy. Reject an unresolved endpoint rather than using Android implicitly.
		var numericAddresses func(any) bool
		numericAddresses = func(value any) bool {
			switch node := value.(type) {
			case map[string]any:
				for key, item := range node {
					if key == "address" {
						v, ok := item.(string)
						if !ok || !numericUnicast(v) {
							return false
						}
					} else if !numericAddresses(item) {
						return false
					}
				}
			case []any:
				for _, item := range node {
					if !numericAddresses(item) {
						return false
					}
				}
			}
			return true
		}
		for _, out := range outputs {
			if !numericAddresses(out.(map[string]any)["settings"]) {
				return reject()
			}
		}
		rules, extra, err := compileAddressRules(plan.AddressRules)
		if err != nil {
			return reject()
		}
		helperTags := map[string]string{}
		for _, out := range extra {
			item := out.(map[string]any)
			oldTag := item["tag"].(string)
			role, ok := map[string]string{"mcrf-ip-direct": "direct", "mcrf-ip-block": "block"}[oldTag]
			if !ok {
				return reject()
			}
			newTag := helperNamespace + "-" + role
			helperTags[oldTag] = newTag
			item["tag"] = newTag
		}
		for _, row := range rules {
			rule := row.(map[string]any)
			if rule["outboundTag"] == "proxy" {
				rule["outboundTag"] = plan.proxyTag
			} else if renamed, ok := helperTags[rule["outboundTag"].(string)]; ok {
				rule["outboundTag"] = renamed
			}
		}
		for _, out := range extra {
			if tags[out.(map[string]any)["tag"].(string)] {
				return reject()
			}
		}
		dnsTag := plan.proxyTag
		if plan.DoHURL != "" {
			dnsTag = helperNamespace + "-doh"
			plan.dohHandlerTag = dnsTag
			if tags[dnsTag] {
				return reject()
			}
		}
		dnsRule := map[string]any{"type": "field", "inboundTag": []any{"vpn"}, "port": "53", "ip": plan.DNS, "outboundTag": dnsTag}
		graph["routing"] = map[string]any{"domainStrategy": "AsIs", "rules": append([]any{dnsRule}, rules...)}
		if defaultBalancer != nil {
			routing := graph["routing"].(map[string]any)
			routing["balancers"] = []any{defaultBalancer}
			ownedRules := routing["rules"].([]any)
			ownedRules = append([]any{map[string]any{"type": "field", "inboundTag": []any{balanceIngress}, "balancerTag": defaultBalancer["tag"]}}, ownedRules...)
			routing["rules"] = ownedRules
		}
		if defaultBalancer != nil || explicitDefault != "" {
			routing := graph["routing"].(map[string]any)
			ownedRules := routing["rules"].([]any)
			routing["rules"] = append(ownedRules, map[string]any{"type": "field", "inboundTag": []any{"vpn", "local-proxy"}, "network": "tcp,udp", "outboundTag": plan.proxyTag})
		}
		const resolverTag = "mcrf-full-host-dns"
		graph["dns"] = map[string]any{"tag": resolverTag, "servers": []any{map[string]any{"address": plan.DNS[0], "port": 53}}}
		ownedRules := graph["routing"].(map[string]any)["rules"].([]any)
		graph["routing"].(map[string]any)["rules"] = append([]any{map[string]any{"type": "field", "inboundTag": []any{resolverTag}, "outboundTag": dnsTag}}, ownedRules...)
		graph["outbounds"] = append(outputs, extra...)
	}
	secrets := []string{}
	var redact func(any)
	redact = func(value any) {
		switch node := value.(type) {
		case map[string]any:
			for key, item := range node {
				switch strings.ToLower(key) {
				case "id", "password", "pass", "auth", "auth_str", "token", "key", "privatekey", "secret", "username", "user":
					if text, ok := item.(string); ok && text != "" {
						secrets = append(secrets, text, "[redacted]")
					}
				}
				redact(item)
			}
		case []any:
			for _, item := range node {
				redact(item)
			}
		}
	}
	redact(graph)
	if len(secrets) != 0 {
		plan.redact = strings.NewReplacer(secrets...)
	}
	encoded, err := json.Marshal(graph)
	if err != nil {
		return reject()
	}
	config, err := serial.LoadJSONConfig(bytes.NewReader(encoded))
	if err != nil {
		return reject()
	}
	return config, plan, nil
}
