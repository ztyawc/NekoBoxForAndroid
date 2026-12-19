package libcore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"libcore/procfs"
	"net/netip"
	"os"
	"strings"
	"syscall"

	"github.com/matsuridayo/libneko/neko_log"
	"github.com/sagernet/sing-box/adapter"
	sblog "github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/logger"
	"golang.org/x/sys/unix"
)

var _ adapter.PlatformInterface = (*boxPlatformInterfaceWrapper)(nil)

type boxPlatformInterfaceWrapper struct {
	addresses []netip.Addr
	network   adapter.NetworkManager
}

func (w *boxPlatformInterfaceWrapper) Initialize(network adapter.NetworkManager) error {
	w.network = network
	return nil
}
func (w *boxPlatformInterfaceWrapper) UsePlatformAutoDetectInterfaceControl() bool { return true }
func (w *boxPlatformInterfaceWrapper) AutoDetectInterfaceControl(fd int) error {
	if !isBgProcess {
		// A standalone latency test may run without a VPN or a protect server.
		err := sendFdToProtect(fd, "protect_path")
		if err != nil && !errors.Is(err, os.ErrNotExist) && !errors.Is(err, syscall.ECONNREFUSED) {
			return err
		}
		return nil
	}
	return intfBox.AutoDetectInterfaceControl(int32(fd))
}
func (w *boxPlatformInterfaceWrapper) UsePlatformInterface() bool { return true }
func (w *boxPlatformInterfaceWrapper) ProcessPlatformOptions(option.TunPlatformOptions) error {
	return nil
}
func (w *boxPlatformInterfaceWrapper) OpenInterface(o *tun.Options, p option.TunPlatformOptions) (tun.Tun, error) {
	if len(o.IncludeUID)+len(o.ExcludeUID)+len(o.IncludeAndroidUser) > 0 {
		return nil, fmt.Errorf("unsupported Android UID/user options")
	}
	// The Android service owns addresses, routes and application lists.
	a, err := json.Marshal(struct {
		MTU                        uint32
		Inet4Address, Inet6Address []netip.Prefix
	}{o.MTU, o.Inet4Address, o.Inet6Address})
	if err != nil {
		return nil, fmt.Errorf("encode TUN options: %w", err)
	}
	b, err := json.Marshal(p)
	if err != nil {
		return nil, err
	}
	fd, err := intfBox.OpenTun(string(a), string(b))
	if err != nil {
		return nil, fmt.Errorf("open Android TUN: %w", err)
	}
	dup, err := syscall.Dup(fd)
	if err != nil {
		return nil, err
	}
	unix.CloseOnExec(dup)
	o.FileDescriptor = dup
	for _, prefixes := range [][]netip.Prefix{o.Inet4Address, o.Inet6Address} {
		for _, prefix := range prefixes {
			w.addresses = append(w.addresses, prefix.Addr())
		}
	}
	device, err := tun.New(*o)
	if err != nil {
		_ = syscall.Close(dup)
	}
	return device, err
}
func (w *boxPlatformInterfaceWrapper) MyInterfaceAddress() []netip.Addr         { return w.addresses }
func (w *boxPlatformInterfaceWrapper) UsePlatformDefaultInterfaceMonitor() bool { return true }
func (w *boxPlatformInterfaceWrapper) CreateDefaultInterfaceMonitor(logger.Logger) tun.DefaultInterfaceMonitor {
	return &interfaceMonitorStub{}
}
func (w *boxPlatformInterfaceWrapper) UsePlatformNetworkInterfaces() bool { return false }
func (w *boxPlatformInterfaceWrapper) NetworkInterfaces() ([]adapter.NetworkInterface, error) {
	return nil, os.ErrInvalid
}
func (w *boxPlatformInterfaceWrapper) UnderNetworkExtension() bool              { return false }
func (w *boxPlatformInterfaceWrapper) UnderAppStore() bool                      { return false }
func (w *boxPlatformInterfaceWrapper) NetworkExtensionIncludeAllNetworks() bool { return false }
func (w *boxPlatformInterfaceWrapper) ClearDNSCache()                           {}
func (w *boxPlatformInterfaceWrapper) RequestPermissionForWIFIState() error     { return nil }
func (w *boxPlatformInterfaceWrapper) UsePlatformWIFIMonitor() bool             { return true }
func (w *boxPlatformInterfaceWrapper) ReadWIFIState(context.Context) adapter.WIFIState {
	if intfBox == nil || w.network == nil || !w.network.NeedWIFIState() {
		return adapter.WIFIState{}
	}
	ssid, bssid, _ := strings.Cut(intfBox.WIFIState(), ",")
	return adapter.WIFIState{SSID: ssid, BSSID: bssid}
}
func (w *boxPlatformInterfaceWrapper) UsePlatformConnectionOwnerFinder() bool { return true }
func (w *boxPlatformInterfaceWrapper) FindConnectionOwner(r *adapter.FindConnectionOwnerRequest) (*adapter.ConnectionOwner, error) {
	var uid int32
	var err error
	if useProcfs {
		network := "tcp"
		if r.IpProtocol == syscall.IPPROTO_UDP {
			network = "udp"
		} else if r.IpProtocol != syscall.IPPROTO_TCP {
			return nil, os.ErrInvalid
		}
		ip, err := netip.ParseAddr(r.SourceAddress)
		if err != nil {
			return nil, err
		}
		uid = procfs.ResolveSocketByProcSearch(network, netip.AddrPortFrom(ip, uint16(r.SourcePort)), netip.AddrPort{})
	} else {
		uid, err = intfBox.FindConnectionOwner(r.IpProtocol, r.SourceAddress, r.SourcePort, r.DestinationAddress, r.DestinationPort)
		if err != nil {
			return nil, err
		}
	}
	if uid < 0 {
		return nil, os.ErrNotExist
	}
	owner := &adapter.ConnectionOwner{UserId: uid}
	if pkg, err := intfBox.PackageNameByUid(uid); err == nil && pkg != "" {
		owner.AndroidPackageNames = []string{pkg}
	}
	return owner, nil
}

// These optional platform services are not exposed by NekoBox.
func (*boxPlatformInterfaceWrapper) UsePlatformNotification() bool { return false }
func (*boxPlatformInterfaceWrapper) SendNotification(*adapter.Notification) error {
	return os.ErrInvalid
}
func (*boxPlatformInterfaceWrapper) CancelNotification(string, int32) error { return os.ErrInvalid }
func (*boxPlatformInterfaceWrapper) UsePlatformNeighborResolver() bool      { return false }
func (*boxPlatformInterfaceWrapper) StartNeighborMonitor(adapter.NeighborUpdateListener) error {
	return os.ErrInvalid
}
func (*boxPlatformInterfaceWrapper) CloseNeighborMonitor(adapter.NeighborUpdateListener) error {
	return nil
}
func (*boxPlatformInterfaceWrapper) UsePlatformShell() bool    { return false }
func (*boxPlatformInterfaceWrapper) CheckPlatformShell() error { return os.ErrInvalid }
func (*boxPlatformInterfaceWrapper) OpenShellSession(*adapter.PlatformUser, string, []string, string, int32, int32) (adapter.ShellSession, error) {
	return nil, os.ErrInvalid
}
func (*boxPlatformInterfaceWrapper) LookupUser(string) (*adapter.PlatformUser, error) {
	return nil, os.ErrInvalid
}
func (*boxPlatformInterfaceWrapper) LookupSFTPServer() (string, error)     { return "", os.ErrInvalid }
func (*boxPlatformInterfaceWrapper) ReadSystemSSHHostKey() ([]byte, error) { return nil, os.ErrInvalid }
func (*boxPlatformInterfaceWrapper) TailscaleHostname() string             { return "" }
func (*boxPlatformInterfaceWrapper) UsePlatformBridge() bool               { return false }
func (*boxPlatformInterfaceWrapper) CreateBridge(adapter.BridgeOptions) (adapter.BridgeSession, error) {
	return nil, os.ErrInvalid
}

type boxPlatformLogWriterWrapper struct{}

var boxPlatformLogWriter sblog.PlatformWriter = &boxPlatformLogWriterWrapper{}

func (*boxPlatformLogWriterWrapper) WriteMessage(_ sblog.Level, message string) {
	if !strings.HasSuffix(message, "\n") {
		message += "\n"
	}
	_, _ = neko_log.LogWriter.Write([]byte(message))
}
