// libbox/dns.go

package libcore

import (
	"context"
	"net/netip"
	"strings"
	"sync"
	"syscall"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/dns"
	"github.com/sagernet/sing-box/option"
	E "github.com/sagernet/sing/common/exceptions"

	mDNS "github.com/miekg/dns"
)

var rawQueryFunc func(networkHandle int64, request []byte) ([]byte, error)

type LocalDNSTransport interface {
	Raw() bool
	NetworkHandle() int64
	Lookup(ctx *ExchangeContext, network string, domain string) error
	Exchange(ctx *ExchangeContext, message []byte) error
}

var gLocalDNSTransport *platformLocalDNSTransport = nil

type platformLocalDNSTransport struct {
	dns.TransportAdapter
	iif LocalDNSTransport
	raw bool
}

func newPlatformTransport(iif LocalDNSTransport, tag string, options option.LocalDNSServerOptions) *platformLocalDNSTransport {
	return &platformLocalDNSTransport{
		TransportAdapter: dns.NewTransportAdapterWithLocalOptions(constant.DNSTypeLocal, tag, options),
		iif:              iif,
		raw:              iif.Raw(),
	}
}

func (p *platformLocalDNSTransport) Start(stage adapter.StartStage, scope *adapter.Scope) error {
	return nil
}

func (p *platformLocalDNSTransport) Reset() {}

func (p *platformLocalDNSTransport) ExchangeAsync(ctx context.Context, msg *mDNS.Msg, callback func(*mDNS.Msg, error)) {
	go func() { callback(p.Exchange(ctx, msg)) }()
}

func (p *platformLocalDNSTransport) Exchange(ctx context.Context, message *mDNS.Msg) (*mDNS.Msg, error) {
	if len(message.Question) != 1 {
		return nil, dns.RcodeFormatError
	}
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	question := message.Question[0]
	response := &ExchangeContext{context: ctx, done: make(chan struct{})}
	if p.raw {
		data, err := message.Pack()
		if err != nil {
			return nil, err
		}
		if rawQueryFunc != nil {
			answer, err := rawQueryFunc(p.iif.NetworkHandle(), data)
			if err != nil {
				return nil, err
			}
			response.RawSuccess(answer)
		} else if err = p.iif.Exchange(response, data); err != nil {
			return nil, err
		}
	} else {
		var network string
		switch question.Qtype {
		case mDNS.TypeA:
			network = "ip4"
		case mDNS.TypeAAAA:
			network = "ip6"
		default:
			return nil, E.New("only IP queries are supported by current version of Android")
		}
		if err := p.iif.Lookup(response, network, question.Name); err != nil {
			return nil, err
		}
	}
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-response.done:
	}
	if response.err != nil {
		return nil, response.err
	}
	if response.message != nil {
		return response.message, nil
	}
	return dns.FixedResponse(message.Id, question, response.addresses, constant.DefaultDNSTTL), nil
}

type Func interface {
	Invoke() error
}

type ExchangeContext struct {
	context   context.Context
	once      sync.Once
	done      chan struct{}
	message   *mDNS.Msg
	addresses []netip.Addr
	err       error
}

func (c *ExchangeContext) OnCancel(callback Func) {
	go func() {
		select {
		case <-c.context.Done():
			_ = callback.Invoke()
		case <-c.done:
		}
	}()
}

// Only the first result may complete an Android DNS request. A late callback
// must not mutate the response while sing-box is consuming it.
func (c *ExchangeContext) Success(result string) {
	c.once.Do(func() {
		defer close(c.done)
		for _, value := range strings.Fields(result) {
			if addr, err := netip.ParseAddr(value); err == nil {
				c.addresses = append(c.addresses, addr.Unmap())
			}
		}
	})
}

func (c *ExchangeContext) RawSuccess(result []byte) {
	c.once.Do(func() {
		defer close(c.done)
		c.message = new(mDNS.Msg)
		if err := c.message.Unpack(result); err != nil {
			c.err = E.Cause(err, "parse response")
		}
	})
}

func (c *ExchangeContext) ErrorCode(code int32) {
	c.once.Do(func() {
		c.err = dns.RcodeError(code)
		close(c.done)
	})
}

func (c *ExchangeContext) ErrnoCode(code int32) {
	c.once.Do(func() {
		c.err = syscall.Errno(code)
		close(c.done)
	})
}
