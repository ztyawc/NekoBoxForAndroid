package cmccsocks

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/netip"
	"time"

	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

type Client struct {
	dialer             N.Dialer
	server             M.Socksaddr
	username, password string
	method             byte
}

func NewClient(dialer N.Dialer, server M.Socksaddr, username, password string, method byte) (*Client, error) {
	if err := validate(username, password, method); err != nil {
		return nil, err
	}
	if dialer == nil || !server.IsValid() || server.Port == 0 {
		return nil, fmt.Errorf("CMCC requires a dialer and a valid server address")
	}
	return &Client{dialer, server, username, password, method}, nil
}

func (c *Client) DialContext(ctx context.Context, network string, destination M.Socksaddr) (result net.Conn, err error) {
	command := byte(1)
	switch N.NetworkName(network) {
	case N.NetworkTCP:
		if !destination.IsValid() || destination.Port == 0 {
			return nil, fmt.Errorf("invalid CMCC TCP destination")
		}
	case N.NetworkUDP:
		command = 3
	default:
		return nil, fmt.Errorf("unsupported CMCC network %q", network)
	}
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	raw, err := c.dialer.DialContext(ctx, N.NetworkTCP, c.server)
	if err != nil {
		return nil, err
	}
	conn := &streamConn{raw}
	stop := watchContext(ctx, raw)
	defer func() {
		stop()
		if ctx.Err() != nil {
			err = ctx.Err()
		}
		if err != nil {
			if result != nil {
				_ = result.Close()
				result = nil
			}
			_ = raw.Close()
		}
	}()
	deadline, _ := ctx.Deadline()
	if err = raw.SetDeadline(deadline); err != nil {
		return nil, err
	}
	target := destination
	if command == 3 {
		target = M.Socksaddr{Addr: netip.IPv4Unspecified()}
	}
	bind, err := handshake(conn, c.username, c.password, c.method, command, target)
	if err != nil {
		return nil, err
	}
	if err = raw.SetDeadline(time.Time{}); err != nil {
		return nil, err
	}
	if command == 1 {
		return conn, nil
	}
	if !bind.IsValid() || bind.Port == 0 {
		return nil, fmt.Errorf("invalid CMCC UDP relay address")
	}
	if bind.Addr.IsValid() && bind.Addr.IsUnspecified() {
		bind.Addr = M.SocksaddrFromNet(raw.RemoteAddr()).Addr.Unmap()
	}
	udp, err := c.dialer.DialContext(ctx, N.NetworkUDP, bind)
	if err != nil {
		return nil, err
	}
	packet := &packetConn{Conn: udp, control: conn, destination: destination}
	go func() {
		_, _ = io.Copy(io.Discard, conn)
		_ = packet.Close()
	}()
	return packet, nil
}

func (c *Client) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	conn, err := c.DialContext(ctx, N.NetworkUDP, destination)
	if err != nil {
		return nil, err
	}
	return conn.(*packetConn), nil
}

// Wait for the cancellation watcher to exit before handing off the socket.
func watchContext(ctx context.Context, socket io.Closer) func() {
	done, finished := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(finished)
		select {
		case <-ctx.Done():
			_ = socket.Close()
		case <-done:
		}
	}()
	return func() { close(done); <-finished }
}
