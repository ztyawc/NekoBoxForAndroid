package libcore

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"libcore/device"
	"net"
	"net/http"
	"runtime"
	"runtime/debug"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/matsuridayo/libneko/protect_server"
	"github.com/matsuridayo/libneko/speedtest"
	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/certificate"
	"github.com/sagernet/sing-box/common/urltest"
	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/protocol/group"
	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/common/observable"
	"github.com/sagernet/sing/service"
	"github.com/sagernet/sing/service/pause"
)

var mainInstance atomic.Pointer[BoxInstance]
var protectMu sync.Mutex

func VersionBox() string {
	version := []string{
		"sing-box: " + constant.Version,
		runtime.Version() + "@" + runtime.GOOS + "/" + runtime.GOARCH,
	}

	var tags string
	debugInfo, loaded := debug.ReadBuildInfo()
	if loaded {
		for _, setting := range debugInfo.Settings {
			switch setting.Key {
			case "-tags":
				tags = setting.Value
			}
		}
	}

	if tags != "" {
		version = append(version, tags)
	}

	return strings.Join(version, "\n")
}

func ResetAllConnections(system bool) {
	if !system {
		return
	}
	if b := mainInstance.Load(); b != nil {
		b.access.Lock()
		defer b.access.Unlock()
		if b.state == 1 && mainInstance.Load() == b {
			b.Network().ResetNetwork(b.ctx)
			b.Network().UpdateWIFIState(b.ctx)
		}
	}
}

type BoxInstance struct {
	access sync.Mutex

	*box.Box
	cancel context.CancelFunc
	state  int

	ctx          context.Context
	tracker      trafficTracker
	updates      *observable.Subscriber[struct{}]
	selector     *group.Selector
	pauseManager pause.Manager
}

func NewSingBoxInstance(config string, localTransport LocalDNSTransport) (b *BoxInstance, err error) {
	defer device.DeferPanicToError("NewSingBoxInstance", func(err_ error) { err = err_ })

	// create box context
	ctx, cancel := context.WithCancel(context.Background())
	defer func() {
		if b == nil {
			cancel()
		}
	}()
	ctx = service.ContextWithDefaultRegistry(ctx)
	ctx = box.Context(ctx,
		nekoboxAndroidInboundRegistry(), nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(localTransport), nekoboxAndroidServiceRegistry(), certificate.NewRegistry(),
	)
	service.MustRegister[adapter.PlatformInterface](ctx, &boxPlatformInterfaceWrapper{})
	history := urltest.NewHistoryStorage()
	service.MustRegisterPtr(ctx, history)

	// parse options
	var options option.Options
	input, err := migrateConfig([]byte(config))
	if err != nil {
		return nil, fmt.Errorf("migrate config: %w", err)
	}
	err = options.UnmarshalJSONContext(ctx, input)
	if err != nil {
		return nil, fmt.Errorf("decode config: %v", err)
	}

	if err = loadGeoRules(options.Route); err != nil {
		return nil, err
	}
	applyCertificateStore(&options)
	// create box
	instance, err := box.New(box.Options{
		Options: options,
		Context: ctx,
	})
	if err != nil {
		cancel()
		return nil, fmt.Errorf("create service: %v", err)
	}

	b = &BoxInstance{
		Box: instance, ctx: ctx,
		cancel:       cancel,
		pauseManager: service.FromContext[pause.Manager](ctx),
	}

	// Passing PlatformLogWriter to box.New also enables cache.db. Attaching
	// here keeps simultaneous latency tests from competing for its file lock.
	if intfNB4A != nil {
		instance.LogFactory().AttachPlatformWriter(boxPlatformLogWriter)
	}
	instance.Router().AppendTracker(&b.tracker)
	// selector
	if proxy, ok := b.Outbound().Outbound("proxy"); ok {
		if selector, ok := proxy.(*group.Selector); ok {
			b.selector = selector
			b.updates = observable.NewSubscriber[struct{}](1)
			history.AddUpdateHook(b.updates)
		}
	}

	return b, nil
}

func (b *BoxInstance) Start() (err error) {
	b.access.Lock()
	defer b.access.Unlock()

	defer device.DeferPanicToError("box.Start", func(err_ error) { err = err_ })

	if b.state == 0 {
		if err := b.Box.Start(); err != nil {
			b.cancel()
			return err
		}
		b.state = 1
		if b.selector != nil {
			go b.watchSelector(b.selector.Selected("tcp").Tag())
		}
		return nil
	}
	return errors.New("already started")
}

func (b *BoxInstance) Close() (err error) {
	b.access.Lock()
	defer b.access.Unlock()

	defer device.DeferPanicToError("box.Close", func(err_ error) { err = err_ })

	// no double close
	if b.state == 2 {
		return nil
	}
	b.state = 2

	// clear main instance
	protectMu.Lock()
	if mainInstance.CompareAndSwap(b, nil) {
		goServeProtect(false)
	}
	protectMu.Unlock()

	// close box
	if b.cancel != nil {
		b.cancel()
	}
	if b.Box != nil {
		return b.Box.Close()
	}

	return nil
}

func (b *BoxInstance) Sleep() {
	if b.pauseManager != nil {
		b.pauseManager.DevicePause()
	}
	// _ = b.Box.Router().ResetNetwork()
}

func (b *BoxInstance) Wake() {
	if b.pauseManager != nil {
		b.pauseManager.DeviceWake()
	}
}

func (b *BoxInstance) SetAsMain() {
	protectMu.Lock()
	defer protectMu.Unlock()
	mainInstance.Store(b)
	goServeProtect(true)
}

// The history hook is shared by the Android selector and Clash API changes.
func (b *BoxInstance) watchSelector(last string) {
	defer b.updates.Close()
	events, _ := b.updates.Subscription()
	for {
		select {
		case <-b.ctx.Done():
			return
		case <-events:
			selected := b.selector.Selected("tcp")
			if selected != nil && selected.Tag() != last {
				last = selected.Tag()
				if mainInstance.Load() == b && intfNB4A != nil {
					intfNB4A.Selector_OnProxySelected(b.selector.Tag(), last)
				}
			}
		}
	}
}

func (b *BoxInstance) SetV2rayStats(outbounds string) {
	for _, tag := range strings.Split(outbounds, "\n") {
		if tag != "" {
			b.tracker.tags.LoadOrStore(tag, new(byteCounts))
		}
	}
}
func (b *BoxInstance) QueryStats(tag, direction string) int64 {
	if n := b.tracker.load(tag); n != nil {
		switch direction {
		case "uplink":
			return n.up.Swap(0)
		case "downlink":
			return n.down.Swap(0)
		}
	}
	return 0
}
func (b *BoxInstance) SelectOutbound(tag string) bool {
	return b.selector != nil && b.selector.SelectOutbound(tag)
}

func UrlTest(i *BoxInstance, link string, timeout int32) (latency int32, err error) {
	defer device.DeferPanicToError("box.UrlTest", func(e error) { err = e })
	if i == nil {
		i = mainInstance.Load()
	}
	transport := &http.Transport{TLSHandshakeTimeout: 3 * time.Second, ResponseHeaderTimeout: 3 * time.Second, TLSClientConfig: &tls.Config{RootCAs: externalRoots}}
	defer transport.CloseIdleConnections()
	if i != nil {
		out := i.Outbound().Default()
		if out == nil {
			return 0, errors.New("no default outbound")
		}
		transport.DialContext = func(ctx context.Context, network, address string) (net.Conn, error) {
			conn, err := out.DialContext(ctx, network, M.ParseSocksaddr(address))
			if err == nil {
				if n := i.tracker.load(out.Tag()); n != nil {
					conn = n.wrap(conn, true)
				}
			}
			return conn, err
		}
	}
	return speedtest.UrlTest(&http.Client{Transport: transport}, link, timeout, speedtest.UrlTestStandard_RTT)
}

var protectCloser io.Closer

func goServeProtect(start bool) {
	if protectCloser != nil {
		protectCloser.Close()
		protectCloser = nil
	}
	if start && intfBox != nil {
		protectCloser = protect_server.ServeProtect("protect_path", false, 0, func(fd int) {
			intfBox.AutoDetectInterfaceControl(int32(fd))
		})
	}
}
