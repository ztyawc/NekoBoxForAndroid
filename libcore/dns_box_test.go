package libcore

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/miekg/dns"
	"github.com/sagernet/sing-box/option"
)

// Replies come from memory. These tests do not call a resolver on the runner.
type testAndroidDNS struct{ raw bool }

func (d testAndroidDNS) Raw() bool          { return d.raw }
func (testAndroidDNS) NetworkHandle() int64 { return 0 }
func (testAndroidDNS) Lookup(c *ExchangeContext, network, domain string) error {
	if network != "ip4" || domain != "example.invalid." {
		return errors.New("unexpected lookup")
	}
	c.Success("192.0.2.7\n2001:db8::1")
	c.ErrorCode(dns.RcodeNameError)
	return nil
}
func (testAndroidDNS) Exchange(c *ExchangeContext, data []byte) error {
	var query dns.Msg
	if err := query.Unpack(data); err != nil {
		return err
	}
	reply := new(dns.Msg).SetReply(&query)
	data, err := reply.Pack()
	if err != nil {
		return err
	}
	c.RawSuccess(data)
	return nil
}

func TestAndroidDNSCompletion(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	query := new(dns.Msg).SetQuestion("example.invalid.", dns.TypeA)
	transport := newPlatformTransport(testAndroidDNS{}, "dns-local", option.LocalDNSServerOptions{})
	reply, err := transport.Exchange(ctx, query)
	if err != nil || reply.Id != query.Id || len(reply.Answer) != 1 {
		t.Fatal("lookup or duplicate callback", err)
	}
	if rawQueryFunc == nil {
		raw := newPlatformTransport(testAndroidDNS{raw: true}, "dns-local", option.LocalDNSServerOptions{})
		query := new(dns.Msg).SetQuestion("example.invalid.", dns.TypeHTTPS)
		result := make(chan error, 1)
		raw.ExchangeAsync(ctx, query, func(reply *dns.Msg, err error) {
			if err == nil && (reply == nil || !reply.Response || reply.Id != query.Id) {
				err = errors.New("invalid raw response")
			}
			result <- err
		})
		select {
		case err := <-result:
			if err != nil {
				t.Fatal(err)
			}
		case <-ctx.Done():
			t.Fatal(ctx.Err())
		}
	}
	cancel()
	if _, err := transport.Exchange(ctx, query); !errors.Is(err, context.Canceled) {
		t.Fatal("cancelled lookup", err)
	}
}
