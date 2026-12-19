package libcore

import (
	"context"
	"net"
	"sync"
	"sync/atomic"

	"github.com/sagernet/sing-box/adapter"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/bufio"
	N "github.com/sagernet/sing/common/network"
)

// Register before the router starts. The UI enables counters later, when it
// has associated outbound tags with profiles.
type trafficTracker struct{ tags sync.Map }
type byteCounts struct{ up, down atomic.Int64 }

func (t *trafficTracker) load(tag string) *byteCounts {
	v, _ := t.tags.Load(tag)
	if v == nil {
		return nil
	}
	return v.(*byteCounts)
}
func (t *trafficTracker) RoutedConnection(_ context.Context, c net.Conn, _ adapter.InboundContext, _ adapter.Rule, out adapter.Outbound) net.Conn {
	if out != nil {
		if n := t.load(out.Tag()); n != nil {
			return n.wrap(c, false)
		}
	}
	return c
}
func (n *byteCounts) wrap(c net.Conn, client bool) net.Conn {
	read, write := &n.up, &n.down
	if client {
		read, write = write, read
	}
	return bufio.NewInt64CounterConn(c, []*atomic.Int64{read}, []*atomic.Int64{write})
}
func (t *trafficTracker) RoutedPacketConnection(_ context.Context, c N.PacketConn, _ adapter.InboundContext, _ adapter.Rule, out adapter.Outbound) N.PacketConn {
	if out != nil {
		if n := t.load(out.Tag()); n != nil {
			return bufio.NewInt64CounterPacketConn(c, []*atomic.Int64{&n.up}, nil, []*atomic.Int64{&n.down}, nil)
		}
	}
	return c
}
func (t *trafficTracker) RoutedFlow(_ context.Context, _ adapter.InboundContext, _ adapter.Rule, out adapter.Outbound) tun.FlowTracker {
	if out != nil {
		if n := t.load(out.Tag()); n != nil {
			return n
		}
	}
	return nil
}
func (*byteCounts) AttachFlow(tun.FlowHandle)     {}
func (n *byteCounts) CountForward(b int)          { n.up.Add(int64(b)) }
func (n *byteCounts) CountReverse(b int)          { n.down.Add(int64(b)) }
func (*byteCounts) FlowEstablished()              {}
func (*byteCounts) CloseFlow(tun.FlowCloseReason) {}
