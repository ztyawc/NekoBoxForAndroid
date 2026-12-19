package libcore

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"slices"
	"strings"
	"testing"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/adapter/certificate"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/service"
)

func parsed(t *testing.T, raw string) object {
	t.Helper()
	data, err := migrateConfig([]byte(raw))
	if err != nil {
		t.Fatal(err)
	}
	ctx := box.Context(service.ContextWithDefaultRegistry(context.Background()), nekoboxAndroidInboundRegistry(),
		nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(), nekoboxAndroidDNSTransportRegistry(nil),
		nekoboxAndroidServiceRegistry(), certificate.NewRegistry())
	var opts option.Options
	if err = opts.UnmarshalJSONContext(ctx, data); err != nil {
		t.Fatal(err)
	}
	var cfg object
	if err = json.Unmarshal(data, &cfg); err != nil {
		t.Fatal(err)
	}
	return cfg
}

func TestLegacyConfig(t *testing.T) {
	cfg := parsed(t, `{
 "inbounds":[{"type":"tun","tag":"tun-in","inet4_address":["172.19.0.1/30"],"inet6_address":["fd00::1/126"],
 "sniff":true,"sniff_override_destination":true,"domain_strategy":"prefer_ipv4","endpoint_independent_nat":true}],
 "outbounds":[{"type":"socks","tag":"proxy","server":"node.invalid","server_port":443,"domain_strategy":"ipv4_only"},{"type":"direct","tag":"direct"}],
 "route":{"rules":[{"action":"hijack-dns","port":[53]}]},
 "dns":{"independent_cache":true,"fakeip":{"enabled":true,"inet4_range":"198.18.0.0/15"},
 "servers":[{"tag":"dns-block","address":"rcode://success"},{"tag":"dns-local","address":"local","detour":"direct"},
 {"tag":"dns-direct","address":"tls://192.0.2.53","address_resolver":"dns-local","detour":"direct"},
 {"tag":"dns-remote","address":"https://dns.invalid:8443/query","address_resolver":"dns-direct","strategy":"prefer_ipv4"},
 {"tag":"dns-fake","address":"fakeip","strategy":"ipv4_only"}],
 "rules":[{"outbound":["any"],"server":"dns-direct"},{"domain":["blocked.invalid"],"server":"dns-block","disable_cache":true},
 {"inbound":["tun-in"],"server":"dns-fake","disable_cache":true}],"final":"dns-remote"}}`)
	in := cfg["inbounds"].([]any)[0].(object)
	if len(sequence(in["address"])) != 2 || in["sniff"] != nil || in["udp_mapping"] != "endpoint_independent" {
		t.Fatal("TUN migration")
	}
	route := cfg["route"].(object)
	rules := route["rules"].([]any)
	if len(rules) != 3 || rules[0].(object)["override_destination"] != true || rules[1].(object)["action"] != "resolve" || rules[2].(object)["action"] != "hijack-dns" {
		t.Fatal("route order")
	}
	if route["default_domain_resolver"] != "dns-direct" {
		t.Fatal("missing bootstrap resolver")
	}
	dns := cfg["dns"].(object)
	servers := dns["servers"].([]any)
	remote := servers[2].(object)
	if remote["detour"] != "proxy" || remote["server"] != "dns.invalid" || remote["path"] != "/query" || remote["server_port"] != float64(8443) {
		t.Fatal("remote DNS path")
	}
	if servers[1].(object)["detour"] != nil || servers[3].(object)["inet4_range"] != "198.18.0.0/15" {
		t.Fatal("direct or fake DNS")
	}
	if dns["rules"].([]any)[0].(object)["action"] != "predefined" {
		t.Fatal("lost DNS block rule")
	}
}

func TestLegacyRemoteDNSAndExport(t *testing.T) {
	raw := `{
 // A hand-written remote tag must use the selected proxy, too.
 "outbounds":[{"type":"socks","tag":"node","server":"192.0.2.4","server_port":1080},{"type":"direct","tag":"free"}],
 "dns":{"servers":[{"address":"192.0.2.53","tag":"bootstrap","detour":"free"},
 {"address":"https://resolver.invalid/dns-query","tag":"custom","address_resolver":"bootstrap"},
 {"type":"udp","tag":"modern","server":"192.0.2.54"}],"final":"custom"}}`
	exported, err := MigrateConfigForExport(raw)
	if err != nil {
		t.Fatal(err)
	}
	cfg := parsed(t, exported)
	s := cfg["dns"].(object)["servers"].([]any)
	if s[0].(object)["detour"] != nil || s[1].(object)["detour"] != "node" || s[2].(object)["detour"] != nil {
		t.Fatal("unexpected DNS detour")
	}
	repeated, err := MigrateConfigForExport(exported)
	if err != nil || repeated != exported {
		t.Fatal("export migration must be idempotent")
	}
}

func TestPackagedRouteDatabases(t *testing.T) {
	path := os.Getenv("NB4A_RULE_ASSETS")
	if path == "" {
		t.Skip("requires the pinned APK routing databases")
	}
	previous := externalAssetsPath
	externalAssetsPath = path
	t.Cleanup(func() { externalAssetsPath = previous })
	route := &option.RouteOptions{}
	for _, tag := range []string{"geoip:cn", "geosite:cn"} {
		route.RuleSet = append(route.RuleSet, option.RuleSet{
			Type: "local", Format: "binary", Tag: []string{tag}, LocalOptions: option.LocalRuleSet{Path: tag},
		})
	}
	if err := loadGeoRules(route); err != nil {
		t.Fatal(err)
	}
	for _, set := range route.RuleSet {
		if set.Type != "inline" || len(set.InlineOptions.Rules) == 0 {
			t.Fatal("empty rules for", set.Tag)
		}
	}
}

func TestWireGuardRemainsDefault(t *testing.T) {
	cfg := parsed(t, `{"outbounds":[{"type":"wireguard","tag":"proxy","server":"192.0.2.1","server_port":1234,
 "private_key":"synthetic","local_address":["10.0.0.2/32"],"peer_public_key":"synthetic","reserved":"AQID"},
 {"type":"direct","tag":"direct"}]}`)
	endpoint := cfg["endpoints"].([]any)[0].(object)
	peer := endpoint["peers"].([]any)[0].(object)
	if peer["address"] != "192.0.2.1" || peer["reserved"] != "AQID" || cfg["route"].(object)["final"] != "proxy" {
		t.Fatal("lost WireGuard route")
	}
}

func TestCustomRegistryAndLifecycle(t *testing.T) {
	types := nekoboxAndroidOutboundRegistry().OptionTypes()
	for _, name := range []string{"qyproxy", "socks", "uusni", "vk-s6", "shadowsocks", "vless", "vmess", "tuic", "hysteria2", "anytls", "trojan"} {
		if !slices.Contains(types, name) {
			t.Fatalf("missing %s", name)
		}
	}
	// Synthetic endpoints only. Nothing is dialed. Keep both test instances
	// alive to detect cache-file lock contention in concurrent latency tests.
	raw := `{"log":{"disabled":true},"outbounds":[
 {"type":"selector","tag":"proxy","outbounds":["primary","cn2","download","cmcc","cmcc80","uu","vk","plain"]},
 {"type":"qyproxy","tag":"primary","role":"primary","server":"192.0.2.1","server_port":443,"username":"sample","password":"synthetic","sn":"test","server_id":1,"game_id":2},
 {"type":"qyproxy","tag":"cn2","role":"cn2","server":"192.0.2.1","server_port":443,"username":"sample","password":"synthetic","sn":"test","server_id":1,"game_id":2},
 {"type":"qyproxy","tag":"download","role":"cn2_download","network":"tcp","server":"192.0.2.1","server_port":443,"username":"sample","password":"synthetic","sn":"test","server_id":1,"game_id":2},
 {"type":"socks","tag":"cmcc","version":"5","server":"192.0.2.2","server_port":443,"username":"sample","password":"synthetic","cmcc_auth_method":"0x82"},
 {"type":"socks","tag":"cmcc80","version":"5","network":"tcp","server":"192.0.2.2","server_port":443,"username":"sample","password":"synthetic","cmcc_auth_method":"0x80"},
 {"type":"uusni","tag":"uu","server":"192.0.2.3","server_port":443,"network":"tcp","obfs_key":0,"sni_crypt":false},
 {"type":"vk-s6","tag":"vk","server":"192.0.2.4","server_port":443,"port_end":446,"network":"tcp","username":"sample","password":"synthetic"},
 {"type":"socks","tag":"plain","server":"192.0.2.5","server_port":1080}]}`
	for range 2 {
		b, err := NewSingBoxInstance(raw, nil)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() {
			if err := b.Close(); err != nil {
				t.Error(err)
			}
		})
		if err = b.Start(); err != nil {
			t.Fatal(err)
		}
		if !b.SelectOutbound("vk") || b.SelectOutbound("missing") {
			t.Fatal("selector")
		}
		for _, tag := range []string{"uu", "vk", "download", "cmcc80"} {
			out, ok := b.Outbound().Outbound(tag)
			if !ok || !slices.Equal(out.Network(), []string{"tcp"}) {
				t.Fatal("TCP-only capability")
			}
			if _, err := out.ListenPacket(context.Background(), M.ParseSocksaddr("192.0.2.99:53")); err == nil {
				t.Fatal("UDP accepted")
			}
		}
		b.Network().ResetNetwork(context.Background())
	}
	for _, invalid := range []string{
		strings.Replace(raw, "0x82", "0x81", 1),
		strings.Replace(raw, `"0x82"`, "null", 1),
		strings.Replace(raw, `"obfs_key":0`, `"obfs_key":256`, 1),
		strings.Replace(raw, `"port_end":446`, `"port_end":1`, 1),
		strings.Replace(raw, `"role":"primary"`, `"role":"unknown"`, 1),
	} {
		if b, err := NewSingBoxInstance(invalid, nil); err == nil {
			_ = b.Close()
			t.Fatal("invalid node accepted")
		}
	}
}

func TestTrafficReadResetsOneDirection(t *testing.T) {
	b := new(BoxInstance)
	b.SetV2rayStats("proxy\nother")
	n := b.tracker.load("proxy")
	n.CountForward(11)
	n.CountReverse(19)
	if b.QueryStats("proxy", "uplink") != 11 || b.QueryStats("proxy", "uplink") != 0 ||
		b.QueryStats("other", "downlink") != 0 || b.QueryStats("proxy", "downlink") != 19 {
		t.Fatal("per-tag counters")
	}
}

func TestURLTestUsesConfiguredOutbound(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer server.Close()
	b, err := NewSingBoxInstance(`{"log":{"disabled":true},"outbounds":[{"type":"direct","tag":"proxy"}]}`, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	if err = b.Start(); err != nil {
		t.Fatal(err)
	}
	b.SetV2rayStats("proxy")
	if _, err = UrlTest(b, server.URL, 3000); err != nil {
		t.Fatal(err)
	}
	if b.QueryStats("proxy", "uplink") <= 0 || b.QueryStats("proxy", "downlink") <= 0 {
		t.Fatal("URL test bypassed the selected outbound")
	}
}

func TestExistingNodeFormats(t *testing.T) {
	parsed(t, `{
 "inbounds":[{"type":"mixed","tag":"mixed","listen":"127.0.0.1","listen_port":2080,"sniff":true,"domain_strategy":""}],
 "outbounds":[
 {"type":"shadowsocks","tag":"ss","server":"ss.invalid","server_port":443,"method":"aes-128-gcm","password":"synthetic"},
 {"type":"vmess","tag":"vm","server":"vm.invalid","server_port":443,"uuid":"00000000-0000-4000-8000-000000000001","alter_id":0,"security":"auto"},
 {"type":"vless","tag":"vl","server":"vl.invalid","server_port":443,"uuid":"00000000-0000-4000-8000-000000000002","packet_encoding":"xudp","transport":{"type":"ws","path":"/test"}},
 {"type":"trojan","tag":"tr","server":"tr.invalid","server_port":443,"password":"synthetic","tls":{"enabled":true}},
 {"type":"tuic","tag":"tu","server":"tu.invalid","server_port":443,"uuid":"00000000-0000-4000-8000-000000000003","password":"synthetic","congestion_control":"bbr","tls":{"enabled":true}},
 {"type":"hysteria2","tag":"hy","server":"hy.invalid","server_port":443,"password":"synthetic","tls":{"enabled":true,"alpn":["h3"]}},
 {"type":"anytls","tag":"at","server":"at.invalid","server_port":443,"password":"synthetic","tls":{"enabled":true}}
 ]}`)
}

func TestMalformedInputFailsClosed(t *testing.T) {
	for _, cfg := range []string{`{"outbounds":[null]}`, `{"dns":{"servers":[{"address":"unsupported://invalid"}]}}`, `{}{}`, `{"route":{"rules":"bad"}}`} {
		if _, err := migrateConfig([]byte(cfg)); err == nil {
			t.Fatal("invalid input accepted")
		}
	}
}
