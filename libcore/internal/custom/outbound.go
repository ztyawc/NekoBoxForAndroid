// Package custom registers private client transports in NekoBox's own registry.
// All connections to a node use the box dialer (VPN protection and detours).
package custom

import (
	"context"
	"errors"
	"libcore/internal/custom/cmccsocks"
	"libcore/internal/custom/qyproxy"
	"libcore/internal/custom/uusni"
	"libcore/internal/custom/vks6"
	"net"
	"net/netip"
	"slices"
	"sync"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/dialer"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/protocol/socks"
	"github.com/sagernet/sing/common/bufio"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	"github.com/sagernet/sing/service"
)

func Register(registry *outbound.Registry) {
	outbound.Register(registry, C.TypeSOCKS, newSOCKS)
	outbound.Register(registry, "qyproxy", newQY)
	outbound.Register(registry, "uusni", newUU)
	outbound.Register(registry, "vk-s6", newVK)
}

type socksOptions struct {
	option.SOCKSOutboundOptions
	Method *string `json:"cmcc_auth_method,omitempty"`
}

type cmccOutbound struct {
	outbound.Adapter
	client *cmccsocks.Client
}

func (h *cmccOutbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if !slices.Contains(h.Network(), N.NetworkName(network)) {
		return nil, N.ErrUnknownNetwork
	}
	return h.client.DialContext(ctx, network, destination)
}

func (h *cmccOutbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	if !slices.Contains(h.Network(), N.NetworkUDP) {
		return nil, N.ErrUnknownNetwork
	}
	return h.client.ListenPacket(ctx, destination)
}

func newSOCKS(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, o socksOptions) (adapter.Outbound, error) {
	if o.Method == nil {
		return socks.NewOutbound(ctx, router, logger, tag, o.SOCKSOutboundOptions)
	}
	method, err := cmccsocks.ParseMethod(*o.Method)
	if err != nil || method == 0 || (o.Version != "" && o.Version != "5") || (o.UDPOverTCP != nil && o.UDPOverTCP.Enabled) {
		return nil, errors.New("invalid CMCC SOCKS5 method, version or UDP-over-TCP")
	}
	d, err := dialer.New(ctx, o.DialerOptions, o.ServerIsDomain())
	if err != nil {
		return nil, err
	}
	client, err := cmccsocks.NewClient(d, o.ServerOptions.Build(), o.Username, o.Password, method)
	if err != nil {
		return nil, err
	}
	return &cmccOutbound{outbound.NewAdapterWithDialerOptions(C.TypeSOCKS, tag, o.Network.Build(), o.DialerOptions), client}, nil
}

type nodeDialer struct{ N.Dialer }

func (d nodeDialer) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	return d.Dialer.DialContext(ctx, network, M.ParseSocksaddr(address))
}
func (d nodeDialer) ListenPacket(ctx context.Context, _, _ string, destination netip.AddrPort) (net.PacketConn, error) {
	return d.Dialer.ListenPacket(ctx, M.SocksaddrFromNetIP(destination))
}

type resolver struct {
	dns     adapter.DNSRouter
	manager adapter.DNSTransportManager
}

func newResolver(ctx context.Context) resolver {
	return resolver{service.FromContext[adapter.DNSRouter](ctx), service.FromContext[adapter.DNSTransportManager](ctx)}
}

func (r resolver) fakeStore(ip netip.Addr) adapter.FakeIPStore {
	if r.manager != nil && ip.IsValid() {
		if transport := r.manager.FakeIP(); transport != nil {
			if store := transport.Store(); store != nil && store.Contains(ip) {
				return store
			}
		}
	}
	return nil
}

// Route handling normally restores FakeIP. Also handle direct outbound calls.
func (r resolver) restore(dst M.Socksaddr) (M.Socksaddr, error) {
	if !dst.IsValid() || dst.Port == 0 {
		return M.Socksaddr{}, errors.New("invalid target")
	}
	if store := r.fakeStore(dst.Addr); store != nil {
		domain, ok := store.Lookup(dst.Addr)
		if !ok || domain == "" {
			return M.Socksaddr{}, errors.New("missing FakeIP mapping")
		}
		dst = M.Socksaddr{Fqdn: domain, Port: dst.Port}
	}
	if dst.IsIPv6() {
		return M.Socksaddr{}, qyproxy.ErrIPv6
	}
	return dst, nil
}

func (r resolver) ipv4(ctx context.Context, host string, options adapter.DNSQueryOptions) (netip.Addr, error) {
	if ip, err := netip.ParseAddr(host); err == nil {
		if !ip.Unmap().Is4() || r.fakeStore(ip) != nil {
			return netip.Addr{}, errors.New("real IPv4 address required")
		}
		return ip.Unmap(), nil
	}
	if r.dns == nil {
		return netip.Addr{}, errors.New("missing DNS router")
	}
	options.Strategy = C.DomainStrategyIPv4Only
	addresses, err := r.dns.Lookup(ctx, host, options)
	if err != nil {
		return netip.Addr{}, err
	}
	for _, ip := range addresses {
		if ip.Unmap().Is4() && r.fakeStore(ip) == nil {
			return ip.Unmap(), nil
		}
	}
	return netip.Addr{}, errors.New("no real IPv4 address")
}

type qyOptions struct {
	option.DialerOptions
	option.ServerOptions
	Role       string             `json:"role,omitempty"`
	Username   string             `json:"username"`
	Password   string             `json:"password"`
	SN         string             `json:"sn"`
	GameID     uint32             `json:"game_id"`
	ServerID   uint32             `json:"server_id"`
	ClientType uint32             `json:"client_type,omitempty"`
	GameArea   string             `json:"game_area,omitempty"`
	Zone       string             `json:"zone,omitempty"`
	Product    string             `json:"product,omitempty"`
	Version    string             `json:"version,omitempty"`
	Network    option.NetworkList `json:"network,omitempty"`
}

type qyOutbound struct {
	outbound.Adapter
	resolver
	mu     sync.Mutex
	client *qyproxy.Client
	create func() (*qyproxy.Client, error)
}

func newQY(ctx context.Context, _ adapter.Router, logger log.ContextLogger, tag string, o qyOptions) (adapter.Outbound, error) {
	if o.ServerOptions.Build().IsIPv6() {
		return nil, qyproxy.ErrIPv6
	}
	d, err := dialer.New(ctx, o.DialerOptions, o.ServerIsDomain())
	if err != nil {
		return nil, err
	}
	options := qyproxy.Options{Server: o.Server, Port: o.ServerPort, Role: o.Role, Username: o.Username, Password: o.Password, SN: o.SN, GameID: o.GameID, ServerID: o.ServerID, ClientType: o.ClientType, GameArea: o.GameArea, Zone: o.Zone, Product: o.Product, Version: o.Version}
	r := newResolver(ctx)
	var query adapter.DNSQueryOptions
	if o.ServerIsDomain() {
		query, err = dialer.NewDNSQueryOptions(ctx, o.DomainResolver, false)
		if err != nil {
			return nil, err
		}
	}
	create := func() (*qyproxy.Client, error) {
		return qyproxy.New(options, nodeDialer{d}, func(ctx context.Context, host string) (netip.Addr, error) {
			return r.ipv4(ctx, host, query)
		}, func(event string) { logger.Debug("[QyProxy] ", event) })
	}
	client, err := create()
	if err != nil {
		return nil, err
	}
	return &qyOutbound{Adapter: outbound.NewAdapterWithDialerOptions("qyproxy", tag, o.Network.Build(), o.DialerOptions), resolver: r, client: client, create: create}, nil
}

func (h *qyOutbound) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	if stage == adapter.StartStateInitialize {
		scope.Add(h.Close)
	}
	return nil
}
func (h *qyOutbound) Close() error {
	h.mu.Lock()
	client := h.client
	h.client = nil
	h.mu.Unlock()
	if client != nil {
		return client.Close()
	}
	return nil
}

// The old session owns both transport sockets and its in-tunnel DNS cache.
func (h *qyOutbound) InterfaceUpdated(context.Context) {
	h.mu.Lock()
	previous := h.client
	if previous != nil {
		fresh, err := h.create()
		if err != nil {
			h.mu.Unlock()
			return
		}
		h.client = fresh
	}
	h.mu.Unlock()
	if previous != nil {
		_ = previous.Close()
	}
}
func (h *qyOutbound) target(ctx context.Context, dst M.Socksaddr) (*qyproxy.Client, netip.AddrPort, error) {
	h.mu.Lock()
	c := h.client
	h.mu.Unlock()
	if c == nil {
		return nil, netip.AddrPort{}, net.ErrClosed
	}
	ip := dst.Addr.Unmap()
	if dst.IsDomain() {
		var err error
		ip, err = c.Resolve(ctx, dst.Fqdn)
		if err != nil {
			return nil, netip.AddrPort{}, err
		}
	}
	if !ip.Is4() {
		return nil, netip.AddrPort{}, qyproxy.ErrIPv6
	}
	return c, netip.AddrPortFrom(ip, dst.Port), nil
}
func (h *qyOutbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if !slices.Contains(h.Network(), N.NetworkName(network)) {
		return nil, N.ErrUnknownNetwork
	}
	switch N.NetworkName(network) {
	case N.NetworkTCP:
		dst, err := h.restore(destination)
		if err != nil {
			return nil, err
		}
		client, target, err := h.target(ctx, dst)
		if err != nil {
			return nil, err
		}
		return client.DialContext(ctx, target)
	case N.NetworkUDP:
		c, err := h.ListenPacket(ctx, destination)
		if err != nil {
			return nil, err
		}
		return bufio.NewBindPacketConn(c, destination), nil
	default:
		return nil, N.ErrUnknownNetwork
	}
}
func (h *qyOutbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	if !slices.Contains(h.Network(), N.NetworkUDP) {
		return nil, N.ErrUnknownNetwork
	}
	dst, err := h.restore(destination)
	if err != nil {
		return nil, err
	}
	client, target, err := h.target(ctx, dst)
	if err != nil {
		return nil, err
	}
	c, err := client.ListenPacket(ctx)
	if err != nil {
		return nil, err
	}
	if dst.IsDomain() {
		return bufio.NewNATPacketConn(bufio.NewPacketConn(c), M.SocksaddrFromNetIP(target), destination), nil
	}
	return c, nil
}

type uuOptions struct {
	option.DialerOptions
	option.ServerOptions
	ObfsKey  *uint8             `json:"obfs_key"`
	SNICrypt *bool              `json:"sni_crypt"`
	Network  option.NetworkList `json:"network,omitempty"`
}
type vkOptions struct {
	option.DialerOptions
	option.ServerOptions
	PortEnd  uint16             `json:"port_end,omitempty"`
	Username string             `json:"username"`
	Password string             `json:"password"`
	Network  option.NetworkList `json:"network,omitempty"`
}
type downloadOutbound struct {
	outbound.Adapter
	resolver
	dial        func(context.Context, M.Socksaddr) (net.Conn, error)
	closeClient func() error
}

func (h *downloadOutbound) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	if stage == adapter.StartStateInitialize {
		scope.Add(h.closeClient)
	}
	return nil
}
func (h *downloadOutbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	if N.NetworkName(network) != N.NetworkTCP {
		return nil, N.ErrUnknownNetwork
	}
	dst, err := h.restore(destination)
	if err != nil {
		return nil, err
	}
	return h.dial(ctx, dst)
}
func (h *downloadOutbound) ListenPacket(context.Context, M.Socksaddr) (net.PacketConn, error) {
	return nil, N.ErrUnknownNetwork
}
func newUU(ctx context.Context, _ adapter.Router, _ log.ContextLogger, tag string, o uuOptions) (adapter.Outbound, error) {
	if o.ObfsKey == nil || o.SNICrypt == nil || (o.Network != "" && o.Network != "tcp") {
		return nil, errors.New("uusni requires obfs_key, sni_crypt and TCP")
	}
	d, err := dialer.New(ctx, o.DialerOptions, false)
	if err != nil {
		return nil, err
	}
	c, err := uusni.NewClient(uusni.Config{Server: o.Server, Port: int(o.ServerPort), ObfsKey: int(*o.ObfsKey), SNICrypt: *o.SNICrypt}, nodeDialer{d})
	if err != nil {
		return nil, err
	}
	return &downloadOutbound{outbound.NewAdapterWithDialerOptions("uusni", tag, []string{N.NetworkTCP}, o.DialerOptions), newResolver(ctx), func(ctx context.Context, dst M.Socksaddr) (net.Conn, error) {
		return c.DialContext(ctx, dst.AddrString(), dst.Port)
	}, c.Close}, nil
}
func newVK(ctx context.Context, _ adapter.Router, _ log.ContextLogger, tag string, o vkOptions) (adapter.Outbound, error) {
	if o.Network != "" && o.Network != "tcp" {
		return nil, errors.New("vk-s6 requires TCP")
	}
	if o.PortEnd == 0 {
		o.PortEnd = o.ServerPort
	}
	d, err := dialer.New(ctx, o.DialerOptions, false)
	if err != nil {
		return nil, err
	}
	c, err := vks6.NewClient(vks6.Config{Server: o.Server, Port: int(o.ServerPort), PortEnd: int(o.PortEnd), Username: o.Username, Password: o.Password}, nodeDialer{d})
	if err != nil {
		return nil, err
	}
	r := newResolver(ctx)
	return &downloadOutbound{outbound.NewAdapterWithDialerOptions("vk-s6", tag, []string{N.NetworkTCP}, o.DialerOptions), r, func(ctx context.Context, dst M.Socksaddr) (net.Conn, error) {
		ip, err := r.ipv4(ctx, dst.AddrString(), adapter.DNSQueryOptions{})
		if err != nil {
			return nil, err
		}
		return c.DialContext(ctx, netip.AddrPortFrom(ip, dst.Port))
	}, c.Close}, nil
}
