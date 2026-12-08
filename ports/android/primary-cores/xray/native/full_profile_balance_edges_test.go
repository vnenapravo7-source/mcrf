//go:build android

// SPDX-License-Identifier: GPL-3.0-or-later
package xrayprimary

import (
	"encoding/json"
	"reflect"
	"sort"
	"strings"
	"testing"
	"unicode/utf8"

	"github.com/xtls/xray-core/app/observatory"
	"github.com/xtls/xray-core/app/observatory/burst"
	"github.com/xtls/xray-core/app/router"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/outbound"
)

func balanceEdgeGraph(selector any, observer string, subjects []any) map[string]any {
	graph := map[string]any{
		"inbounds": []any{map[string]any{"protocol": "socks", "tag": "input"}},
		"outbounds": []any{
			map[string]any{"protocol": "blackhole", "tag": "m"},
			map[string]any{"protocol": "freedom", "tag": "m-child"},
			map[string]any{"protocol": "freedom", "tag": "z"},
		},
		"routing": map[string]any{
			"rules":     []any{map[string]any{"type": "field", "network": "tcp,udp", "balancerTag": "owned-balance"}},
			"balancers": []any{map[string]any{"tag": "owned-balance", "selector": selector, "fallbackTag": "z", "strategy": map[string]any{"type": "random"}}},
		},
	}
	if observer == "observatory" {
		graph[observer] = map[string]any{"subjectSelector": subjects, "probeURL": "https://fixture.invalid/health", "enableConcurrency": true}
	} else {
		graph[observer] = map[string]any{"subjectSelector": subjects, "pingConfig": map[string]any{"destination": "https://fixture.invalid/health", "interval": "10s", "sampling": 1, "timeout": "1s"}}
	}
	return graph
}

func selectedEdgeTags(tags, prefixes []string) []string {
	result := []string{}
	for _, tag := range tags {
		for _, prefix := range prefixes {
			if strings.HasPrefix(tag, prefix) {
				result = append(result, tag)
				break
			}
		}
	}
	sort.Strings(result)
	return result
}

func TestFullProfileDefaultExplicitOutboundWinsAmbiguousBalancer(t *testing.T) {
	graph := balanceEdgeGraph([]any{""}, "observatory", []any{""})
	rule := graph["routing"].(map[string]any)["rules"].([]any)[0].(map[string]any)
	rule["outboundTag"] = "z"
	raw, _ := json.Marshal(graph)
	proxyDefault, err := fullProfileDefaultProxy(raw)
	if err != nil || proxyDefault == nil || proxyDefault.outboundTag != "z" || proxyDefault.balancer != nil {
		t.Fatal("explicit outbound lost upstream target precedence")
	}
	config, prepared, err := prepareFullProfile(raw, "mcrf", settings{Schema: 1, Mode: "vpn", MTU: 1400, DNS: []string{"192.0.2.53"}})
	if err != nil || prepared.proxyTag != "z" {
		t.Fatal("MCRF used first outbound or ambiguous balancer instead of explicit default")
	}
	for _, app := range config.App {
		decoded, err := app.GetInstance()
		if err != nil {
			t.Fatal(err)
		}
		if routing, ok := decoded.(*router.Config); ok {
			last := routing.Rule[len(routing.Rule)-1]
			if last.GetTag() != "z" || !reflect.DeepEqual(last.InboundTag, []string{"vpn", "local-proxy"}) {
				t.Fatal("explicit default is not the final ingress route after local policy")
			}
		}
	}
}

func TestFullProfilePrefixExpansionPreservesOriginalMembersAndExcludesLoopback(t *testing.T) {
	for _, observer := range []string{"observatory", "burstObservatory"} {
		for _, tc := range []struct {
			name     string
			selector any
			prefixes []string
		}{
			{"broad", []any{"m"}, []string{"m"}},
			{"all", []any{""}, []string{""}},
			{"overlap", []any{"m", "m-child"}, []string{"m", "m-child"}},
			{"native-scalar-list", "m,z", []string{"m", "z"}},
			{"empty-pool-with-fallback", []any{"absent-"}, []string{"absent-"}},
		} {
			t.Run(observer+"/"+tc.name, func(t *testing.T) {
				subjects := make([]any, 0, len(tc.prefixes))
				for _, prefix := range tc.prefixes {
					subjects = append(subjects, prefix)
				}
				raw, _ := json.Marshal(balanceEdgeGraph(tc.selector, observer, subjects))
				config, prepared, err := prepareFullProfile(raw, "mcrf", settings{Schema: 1, Mode: "vpn", MTU: 1400, DNS: []string{"192.0.2.53"}})
				if err != nil {
					t.Fatal(err)
				}
				original := []string{"m", "m-child", "z"}
				for _, tag := range original {
					if strings.HasPrefix(prepared.proxyTag, tag) {
						t.Fatal("internal tag remains inside an original prefix namespace")
					}
				}
				all := append(append([]string{}, original...), prepared.proxyTag)
				want := selectedEdgeTags(original, tc.prefixes)
				var balancePrefixes, observerPrefixes []string
				for _, app := range config.App {
					decoded, err := app.GetInstance()
					if err != nil {
						t.Fatal(err)
					}
					switch value := decoded.(type) {
					case *router.Config:
						if len(value.BalancingRule) != 1 || value.BalancingRule[0].FallbackTag != "z" || value.BalancingRule[0].Strategy != "random" {
							t.Fatal("default group settings or fallback changed")
						}
						balancePrefixes = value.BalancingRule[0].OutboundSelector
					case *observatory.Config:
						observerPrefixes = value.SubjectSelector
						if !value.EnableConcurrency || value.ProbeUrl != "https://fixture.invalid/health" {
							t.Fatal("observer settings changed")
						}
					case *burst.Config:
						observerPrefixes = value.SubjectSelector
						if value.PingConfig.Destination != "https://fixture.invalid/health" {
							t.Fatal("burst health settings changed")
						}
					}
				}
				if len(balancePrefixes) == 0 || !reflect.DeepEqual(selectedEdgeTags(all, balancePrefixes), want) || !reflect.DeepEqual(selectedEdgeTags(all, observerPrefixes), want) {
					t.Fatal("prefix expansion changed original membership or admitted internal loopback")
				}
			})
		}
	}
}

func TestFullProfilePrivateUseTagSearchIsBoundedAndOutside512OriginalPrefixes(t *testing.T) {
	tags := []string{"m"}
	for i := 0; i < 511; i++ {
		tags = append(tags, string(rune(0xe000+i)))
	}
	tag, err := fullProfileHelperNamespace(tags)
	if err != nil || !utf8.ValidString(tag) || len(tag) > 256 {
		t.Fatal("bounded private-use fallback failed")
	}
	for _, original := range tags {
		if strings.HasPrefix(tag, original) || strings.HasPrefix(original, tag) {
			t.Fatal("internal tag collides with an original prefix namespace")
		}
	}
}

func TestFullProfileProviderPoolsExcludeAllLocalRuleAndDoHHelpers(t *testing.T) {
	for _, observer := range []string{"observatory", "burstObservatory"} {
		for _, prefixes := range [][]string{{""}, {"m", "v"}} {
			t.Run(observer+"/"+strings.Join(prefixes, ","), func(t *testing.T) {
				subjects := make([]any, 0, len(prefixes))
				for _, prefix := range prefixes {
					subjects = append(subjects, prefix)
				}
				graph := balanceEdgeGraph(subjects, observer, subjects)
				graph["outbounds"] = append(graph["outbounds"].([]any), map[string]any{"protocol": "freedom", "tag": "v"})
				raw, _ := json.Marshal(graph)
				config, prepared, err := prepareFullProfile(raw, "mcrf", settings{
					Schema: 1, Mode: "vpn", MTU: 1400, DNS: []string{"192.0.2.53"}, DoHURL: "https://fixture.invalid/dns-query",
					AddressRules: []addressRule{{Target: "direct", CIDRs: []string{"192.0.2.10/32"}}, {Target: "block", CIDRs: []string{"192.0.2.11/32"}}},
				})
				if err != nil {
					t.Fatal(err)
				}
				original := []string{"m", "m-child", "z", "v"}
				originalSet := map[string]bool{"m": true, "m-child": true, "z": true, "v": true}
				helperTags := []string{prepared.dohHandlerTag}
				var groupPrefixes, healthPrefixes []string
				var routes *router.Config
				for _, app := range config.App {
					decoded, err := app.GetInstance()
					if err != nil {
						t.Fatal(err)
					}
					switch value := decoded.(type) {
					case *router.Config:
						routes = value
						groupPrefixes = value.BalancingRule[0].OutboundSelector
					case *observatory.Config:
						healthPrefixes = value.SubjectSelector
					case *burst.Config:
						healthPrefixes = value.SubjectSelector
					}
				}
				for _, out := range config.Outbound {
					if !originalSet[out.Tag] {
						helperTags = append(helperTags, out.Tag)
					}
				}
				if len(helperTags) != 4 || prepared.dohHandlerTag == "" || prepared.dohHandlerTag == dohTag {
					t.Fatal("full profile did not allocate the four isolated helper tags")
				}
				for _, tag := range helperTags {
					for _, original := range original {
						if strings.HasPrefix(tag, original) {
							t.Fatal("helper remains inside an original prefix namespace")
						}
					}
					used := false
					for _, rule := range routes.Rule {
						used = used || rule.GetTag() == tag
					}
					if !used {
						t.Fatal("helper tag was renamed without remapping its routing rule")
					}
				}
				config.Inbound = nil // Manager/router construction only; no listeners or probes.
				instance, err := core.New(config)
				if err != nil {
					t.Fatal(err)
				}
				defer instance.Close()
				if err := installDoHOnOutboundTag(instance, string(prepared.DoHURL), prepared.DNS[0], prepared.proxyTag, prepared.dohHandlerTag); err != nil {
					t.Fatal(err)
				}
				manager := instance.GetFeature(outbound.ManagerType()).(outbound.Manager)
				if manager.GetHandler(prepared.dohHandlerTag) == nil || manager.GetHandler(dohTag) != nil {
					t.Fatal("runtime DoH handler does not match the namespaced DNS route")
				}
				selector := manager.(outbound.HandlerSelector)
				want := selectedEdgeTags(original, prefixes)
				if !reflect.DeepEqual(selector.Select(groupPrefixes), want) || !reflect.DeepEqual(selector.Select(healthPrefixes), want) {
					t.Fatal("native prefix selection admitted a helper or lost an original member")
				}
			})
		}
	}
}

func TestFullProfileServerPoolsExcludeDNSHelperWithoutChangingSourceRouting(t *testing.T) {
	for _, observer := range []string{"observatory", "burstObservatory"} {
		t.Run(observer, func(t *testing.T) {
			graph := balanceEdgeGraph([]any{""}, observer, []any{""})
			graph["outbounds"] = append(graph["outbounds"].([]any), map[string]any{"protocol": "freedom", "tag": "v"})
			graph["dns"] = map[string]any{"servers": []any{"192.0.2.53"}}
			routing := graph["routing"].(map[string]any)
			routing["rules"].([]any)[0].(map[string]any)["ruleTag"] = "provider-default"
			routing["balancers"] = append(routing["balancers"].([]any),
				map[string]any{"tag": "other-group", "selector": []any{"m", "v"}, "fallbackTag": "z", "strategy": map[string]any{"type": "random"}},
				map[string]any{"tag": "empty-group", "selector": []any{"absent-"}, "fallbackTag": "z", "strategy": map[string]any{"type": "random"}},
			)
			raw, _ := json.Marshal(graph)
			config, prepared, err := prepareFullProfile(raw, "server", settings{Schema: 1, Mode: "vpn", MTU: 1400, DNS: []string{"198.18.0.53"}})
			if err != nil {
				t.Fatal(err)
			}
			original := []string{"m", "m-child", "z", "v"}
			originalSet := map[string]bool{"m": true, "m-child": true, "z": true, "v": true}
			dnsHelper := ""
			for _, out := range config.Outbound {
				if !originalSet[out.Tag] {
					if dnsHelper != "" {
						t.Fatal("server profile unexpectedly added another outbound")
					}
					dnsHelper = out.Tag
				}
			}
			if dnsHelper == "" || prepared.proxyTag != "m" || prepared.dohHandlerTag != "" {
				t.Fatal("server profile ingress/default handling changed")
			}
			for _, tag := range original {
				if strings.HasPrefix(dnsHelper, tag) {
					t.Fatal("server DNS helper remains inside source prefix namespace")
				}
			}
			var routes *router.Config
			var healthPrefixes []string
			for _, app := range config.App {
				decoded, err := app.GetInstance()
				if err != nil {
					t.Fatal(err)
				}
				switch value := decoded.(type) {
				case *router.Config:
					routes = value
				case *observatory.Config:
					healthPrefixes = value.SubjectSelector
				case *burst.Config:
					healthPrefixes = value.SubjectSelector
				}
			}
			if len(routes.BalancingRule) != 3 || len(routes.Rule) != 2 || routes.Rule[0].GetTag() != dnsHelper ||
				!reflect.DeepEqual(routes.Rule[0].InboundTag, []string{"vpn", "local-proxy"}) ||
				routes.Rule[1].GetBalancingTag() != "owned-balance" || routes.Rule[1].RuleTag != "provider-default" {
				t.Fatal("source rule/target changed or DNS capture missed its namespaced handler")
			}
			config.Inbound = nil
			instance, err := core.New(config)
			if err != nil {
				t.Fatal(err)
			}
			defer instance.Close()
			manager := instance.GetFeature(outbound.ManagerType()).(outbound.Manager)
			if manager.GetHandler(dnsHelper) == nil {
				t.Fatal("server DNS route points at an absent handler")
			}
			selector := manager.(outbound.HandlerSelector)
			wantPrefixes := [][]string{{""}, {"m", "v"}, {"absent-"}}
			for i, group := range routes.BalancingRule {
				if group.FallbackTag != "z" || group.Strategy != "random" ||
					!reflect.DeepEqual(selector.Select(group.OutboundSelector), selectedEdgeTags(original, wantPrefixes[i])) {
					t.Fatal("a source balancer lost members/settings or captured the DNS helper")
				}
			}
			if !reflect.DeepEqual(selector.Select(healthPrefixes), selectedEdgeTags(original, []string{""})) {
				t.Fatal("server observer lost members or captured the DNS helper")
			}
		})
	}
}
