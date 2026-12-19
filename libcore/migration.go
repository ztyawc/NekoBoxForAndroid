package libcore

import (
	"bytes"
	stdjson "encoding/json"
	"errors"
	"fmt"
	"io"
	"net/netip"
	"net/url"
	"strconv"
	"strings"

	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/json"
)

// Translate after all Android and per-node overrides have been merged. Never
// write a migrated document back to the profile database.
type object = map[string]any

func field(o object, key string) string { s, _ := o[key].(string); return s }
func take(o object, key string) any     { v := o[key]; delete(o, key); return v }
func sequence(v any) []any {
	if v == nil {
		return nil
	}
	if a, ok := v.([]any); ok {
		return a
	}
	return []any{v}
}
func objects(o object, key string) ([]any, error) {
	if o[key] == nil {
		return nil, nil
	}
	list, ok := o[key].([]any)
	if !ok {
		return nil, fmt.Errorf("%s must be an array", key)
	}
	for i, item := range list {
		if _, ok := item.(object); !ok {
			return nil, fmt.Errorf("%s[%d] must be an object", key, i)
		}
	}
	return list, nil
}

// MigrateConfigForExport uses the same translation as the runtime, before
// expanding local GeoIP and GeoSite references into in-memory rules.
func MigrateConfigForExport(config string) (string, error) {
	data, err := migrateConfig([]byte(config))
	if err != nil {
		return "", err
	}
	var pretty bytes.Buffer
	if err = stdjson.Indent(&pretty, data, "", "  "); err != nil {
		return "", err
	}
	return pretty.String(), nil
}

func migrateConfig(content []byte) ([]byte, error) {
	var cfg object
	dec := json.NewDecoder(bytes.NewReader(content))
	dec.UseNumber()
	if err := dec.Decode(&cfg); err != nil || cfg == nil {
		return nil, errors.New("expected a JSON configuration object")
	}
	if dec.Decode(new(any)) != io.EOF {
		return nil, errors.New("unexpected data after configuration")
	}
	route, ok := cfg["route"].(object)
	if !ok {
		if cfg["route"] != nil {
			return nil, errors.New("route must be an object")
		}
		route = object{}
		cfg["route"] = route
	}
	inbounds, err := objects(cfg, "inbounds")
	if err != nil {
		return nil, err
	}
	rules, err := objects(route, "rules")
	if err != nil {
		return nil, err
	}
	var actions []any
	for i, item := range inbounds {
		in := item.(object)
		if in["type"] == "tun" {
			for _, name := range []string{"address", "route_address", "route_exclude_address"} {
				v4, v6 := take(in, "inet4_"+name), take(in, "inet6_"+name)
				if v4 != nil || v6 != nil {
					in[name] = append(append(sequence(in[name]), sequence(v4)...), sequence(v6)...)
				}
			}
			if take(in, "endpoint_independent_nat") == true && in["udp_mapping"] == nil {
				in["udp_mapping"] = "endpoint_independent"
			}
		}
		sniff, override, timeout, strategy := take(in, "sniff"), take(in, "sniff_override_destination"), take(in, "sniff_timeout"), take(in, "domain_strategy")
		if sniff != true && (strategy == nil || strategy == "") {
			continue
		}
		tag := field(in, "tag")
		if tag == "" {
			tag = strconv.Itoa(i)
			in["tag"] = tag
		}
		if sniff == true {
			action := object{"action": "sniff", "inbound": tag}
			if override == true {
				action["override_destination"] = true
			}
			if timeout != nil {
				action["timeout"] = timeout
			}
			actions = append(actions, action)
		}
		if strategy != nil && strategy != "" {
			actions = append(actions, object{"action": "resolve", "inbound": tag, "strategy": strategy})
		}
	}
	if len(actions) > 0 {
		route["rules"] = append(actions, rules...)
	}
	outbounds, err := objects(cfg, "outbounds")
	if err != nil {
		return nil, err
	}
	endpoints, err := objects(cfg, "endpoints")
	if err != nil {
		return nil, err
	}
	var remaining []any
	for i, item := range outbounds {
		out := item.(object)
		if method, present := out["cmcc_auth_method"]; present && method == nil {
			return nil, fmt.Errorf("outbounds[%d]: invalid cmcc_auth_method", i)
		}
		if i == 0 && field(route, "final") == "" && out["type"] == "wireguard" {
			if field(out, "tag") == "" {
				out["tag"] = "0"
			}
			route["final"] = out["tag"]
		}
		if out["type"] == "wireguard" {
			if err := moveWireGuard(out); err != nil {
				return nil, fmt.Errorf("outbounds[%d]: %w", i, err)
			}
			endpoints = append(endpoints, out)
		} else {
			remaining = append(remaining, out)
		}
	}
	if len(remaining) != len(outbounds) {
		cfg["endpoints"] = endpoints
		cfg["outbounds"] = append([]any{}, remaining...)
	}
	if dns, ok := cfg["dns"].(object); ok {
		if err := moveDNS(dns, route, outbounds); err != nil {
			return nil, err
		}
	}
	return json.Marshal(cfg)
}

func moveWireGuard(out object) error {
	if out["address"] == nil {
		out["address"] = take(out, "local_address")
	}
	if system := take(out, "system_interface"); system != nil {
		out["system"] = system
	}
	if name := take(out, "interface_name"); name != nil {
		out["name"] = name
	}
	// The endpoint implementation uses userspace WireGuard unless system is enabled.
	delete(out, "gso")
	delete(out, "network")
	peers, err := objects(out, "peers")
	if err != nil {
		return err
	}
	if len(peers) == 0 {
		peer := object{"address": take(out, "server"), "port": take(out, "server_port"), "public_key": take(out, "peer_public_key"), "allowed_ips": []string{"0.0.0.0/0", "::/0"}}
		for _, key := range []string{"pre_shared_key", "reserved", "persistent_keepalive_interval"} {
			if v := take(out, key); v != nil {
				peer[key] = v
			}
		}
		peers = []any{peer}
	} else {
		for _, item := range peers {
			peer := item.(object)
			if v := take(peer, "server"); v != nil {
				peer["address"] = v
			}
			if v := take(peer, "server_port"); v != nil {
				peer["port"] = v
			}
		}
	}
	out["peers"] = peers
	return nil
}

func moveDNS(dns, route object, outbounds []any) error {
	servers, err := objects(dns, "servers")
	if err != nil {
		return fmt.Errorf("dns: %w", err)
	}
	rules, err := objects(dns, "rules")
	if err != nil {
		return fmt.Errorf("dns: %w", err)
	}
	fake, _ := take(dns, "fakeip").(object)
	strategies := map[string]string{}
	codes := map[string]string{}
	var migrated []any
	var hasDirect bool
	var defaultOutbound string
	direct := map[string]bool{}
	for i, item := range outbounds {
		o := item.(object)
		tag := field(o, "tag")
		if tag == "" {
			tag = strconv.Itoa(i)
		}
		if i == 0 {
			defaultOutbound = tag
		}
		if o["type"] == "direct" && (len(o) == 1 || len(o) == 2 && o["tag"] != nil) {
			direct[tag] = true
		}
	}
	if v := field(route, "final"); v != "" {
		defaultOutbound = v
	}
	for i, item := range servers {
		s := item.(object)
		tag := field(s, "tag")
		if tag == "dns-direct" {
			hasDirect = true
		}
		if s["type"] != nil && s["type"] != "legacy" {
			migrated = append(migrated, s)
			continue
		}
		addr, _ := take(s, "address").(string)
		if addr == "" {
			return fmt.Errorf("dns.servers[%d]: missing address", i)
		}
		if strings.HasPrefix(addr, "rcode://") {
			code := map[string]string{"success": "NOERROR", "format_error": "FORMERR", "server_failure": "SERVFAIL", "name_error": "NXDOMAIN", "not_implemented": "NOTIMP", "refused": "REFUSED"}[strings.TrimPrefix(addr, "rcode://")]
			if code == "" || tag == "" || dns["final"] == tag {
				return fmt.Errorf("dns.servers[%d]: unsupported rcode server", i)
			}
			codes[tag] = code
			continue
		}
		if strategy, ok := take(s, "strategy").(string); ok && strategy != "" {
			strategies[tag] = strategy
		}
		resolve, resolveStrategy := take(s, "address_resolver"), take(s, "address_strategy")
		detour := field(s, "detour")
		if direct[detour] {
			delete(s, "detour")
		}
		switch addr {
		case "local":
			if field(s, "detour") != "" {
				return fmt.Errorf("dns.servers[%d]: Android local DNS cannot use a detour", i)
			}
			s["type"] = "local"
		case "fakeip":
			s["type"] = "fakeip"
			for _, key := range []string{"inet4_range", "inet6_range"} {
				if fake[key] != nil {
					s[key] = fake[key]
				}
			}
		default:
			if err := parseDNSServer(s, addr); err != nil {
				return fmt.Errorf("dns.servers[%d]: %w", i, err)
			}
			_, parseErr := netip.ParseAddr(field(s, "server"))
			if resolve != nil && resolve != "" && parseErr != nil {
				resolver := object{"server": resolve}
				if resolveStrategy != nil && resolveStrategy != "" {
					resolver["strategy"] = resolveStrategy
				}
				s["domain_resolver"] = resolver
			}
			// Old DNS transports without a detour used the default outbound. The new
			// ones default to direct, so retain the remote DNS path explicitly.
			if detour == "" && defaultOutbound != "" && !direct[defaultOutbound] {
				s["detour"] = defaultOutbound
			}
			if delay := take(s, "address_fallback_delay"); delay != nil {
				s["fallback_delay"] = delay
			}
		}
		migrated = append(migrated, s)
	}
	if len(servers) > 0 {
		dns["servers"] = migrated
	}
	if v := strategies[field(dns, "final")]; v != "" && dns["strategy"] == nil {
		dns["strategy"] = v
	}
	var retained []any
	for _, item := range rules {
		r := item.(object)
		tag := field(r, "server")
		if matches := sequence(r["outbound"]); len(matches) == 1 && matches[0] == "any" && tag == "dns-direct" && hasDirect && len(r) == 2 {
			if route["default_domain_resolver"] == nil {
				route["default_domain_resolver"] = tag
			}
			continue
		}
		if code := codes[tag]; code != "" {
			for _, key := range []string{"server", "strategy", "disable_cache", "rewrite_ttl", "client_subnet"} {
				delete(r, key)
			}
			r["action"] = "predefined"
			r["rcode"] = code
		} else if v := strategies[tag]; v != "" && r["strategy"] == nil {
			r["strategy"] = v
		}
		retained = append(retained, r)
	}
	if len(rules) > 0 {
		dns["rules"] = append([]any{}, retained...)
	}
	if hasDirect {
		if route["default_domain_resolver"] == nil {
			route["default_domain_resolver"] = "dns-direct"
		}
		for _, item := range outbounds {
			o := item.(object)
			if v, ok := take(o, "domain_strategy").(string); ok && v != "" && o["domain_resolver"] == nil && o["detour"] == nil && (o["server"] != nil || o["type"] == "wireguard") {
				o["domain_resolver"] = object{"server": "dns-direct", "strategy": v}
			}
		}
	}
	return nil
}

func parseDNSServer(server object, address string) error {
	if ip, err := netip.ParseAddr(address); err == nil {
		server["type"] = "udp"
		server["server"] = ip.String()
		return nil
	}
	if !strings.Contains(address, "://") {
		address = "udp://" + address
	}
	u, err := url.Parse(address)
	if err != nil || u.Hostname() == "" || u.User != nil || u.Fragment != "" {
		return errors.New("invalid DNS server URL")
	}
	switch u.Scheme {
	case "udp", "tcp", "quic", "tls":
		if u.Path != "" || u.RawQuery != "" {
			return errors.New("unsupported DNS URL path")
		}
	case "https", "h3":
		if u.RequestURI() != "/" {
			server["path"] = u.RequestURI()
		}
	default:
		return errors.New("unsupported DNS server scheme")
	}
	server["type"] = u.Scheme
	server["server"] = u.Hostname()
	if u.Port() != "" {
		port, err := strconv.ParseUint(u.Port(), 10, 16)
		if err != nil || port == 0 {
			return errors.New("invalid DNS port")
		}
		server["server_port"] = port
	}
	return nil
}

// Keep the .db files local and turn their named entries into native inline
// rules after decoding, avoiding giant intermediate JSON strings.
func loadGeoRules(route *option.RouteOptions) error {
	if route == nil {
		return nil
	}
	for i := range route.RuleSet {
		set := &route.RuleSet[i]
		if set.Type != "local" {
			continue
		}
		kind, name, _ := strings.Cut(set.LocalOptions.Path, ":")
		if kind != "geoip" && kind != "geosite" {
			continue
		}
		// On first launch the service may still be unpacking the databases.
		assetExtraction.Wait()
		var rules []option.HeadlessRule
		var err error
		if kind == "geoip" {
			rules, err = readGeoIP(name)
		} else {
			rules, err = readGeoSite(name)
		}
		if err != nil {
			return fmt.Errorf("route.rule_set[%d]: %w", i, err)
		}
		set.Type = "inline"
		set.Format = ""
		set.LocalOptions = option.LocalRuleSet{}
		set.InlineOptions = option.PlainRuleSet{Rules: rules}
	}
	return nil
}
