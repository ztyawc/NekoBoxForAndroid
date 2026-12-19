package cmccsocks

import (
	"bytes"
	"crypto/subtle"
	"errors"
	"io"
	"net"
	"sync"

	"github.com/sagernet/sing/common/buf"
	M "github.com/sagernet/sing/common/metadata"
)

var xorBlock = bytes.Repeat([]byte{0xff}, 4096)
var errInvalidPacket = errors.New("invalid or fragmented CMCC SOCKS UDP packet")

func xorFF(dst, src []byte) {
	for len(src) > 0 {
		n := subtle.XORBytes(dst, src, xorBlock)
		dst, src = dst[n:], src[n:]
	}
}

type streamConn struct{ net.Conn }

func (c *streamConn) Write(data []byte) (int, error) {
	buffer := buf.NewSize(len(data))
	defer buffer.Release()
	xorFF(buffer.Extend(len(data)), data)
	return c.Conn.Write(buffer.Bytes())
}

// Prevent sing's copy/splice optimizations from bypassing outgoing XOR.
func (c *streamConn) Upstream() any           { return c.Conn }
func (c *streamConn) ReaderReplaceable() bool { return true }
func (c *streamConn) WriterReplaceable() bool { return false }

func (c *streamConn) CloseWrite() error {
	if conn, ok := c.Conn.(interface{ CloseWrite() error }); ok {
		return conn.CloseWrite()
	}
	return c.Close()
}

func (c *streamConn) CloseRead() error {
	if conn, ok := c.Conn.(interface{ CloseRead() error }); ok {
		return conn.CloseRead()
	}
	return c.Close()
}

// packetConn uses a connected UDP socket, which filters relay source addresses.
// It owns the TCP association and returns application payload lengths, never
// the SOCKS UDP header length. Reads are bounded by the received datagram size.
type packetConn struct {
	net.Conn
	control     net.Conn
	destination M.Socksaddr
	once        sync.Once
}

func (c *packetConn) ReadFrom(data []byte) (int, net.Addr, error) {
	buffer := buf.NewSize(65535)
	defer buffer.Release()
	n, err := c.Conn.Read(buffer.FreeBytes())
	if err != nil {
		return 0, nil, err
	}
	raw := buffer.FreeBytes()[:n]
	if n < 5 || raw[0] != 0 || raw[1] != 0 || raw[2] != 0 {
		return 0, nil, errInvalidPacket
	}
	reader := bytes.NewReader(raw[3:])
	from, err := M.SocksaddrSerializer.ReadAddrPort(reader)
	if err != nil {
		return 0, nil, err
	}
	if !from.IsValid() || from.Port == 0 {
		return 0, nil, errInvalidPacket
	}
	start := n - reader.Len()
	return copy(data, raw[start:]), from, nil
}

func (c *packetConn) WriteTo(data []byte, address net.Addr) (int, error) {
	if address == nil {
		return 0, net.InvalidAddrError("nil CMCC UDP destination")
	}
	destination := M.SocksaddrFromNet(address).Unwrap()
	if !destination.IsValid() || destination.Port == 0 {
		return 0, net.InvalidAddrError("invalid CMCC UDP destination")
	}
	buffer := buf.NewSize(3 + M.SocksaddrSerializer.AddrPortLen(destination) + len(data))
	defer buffer.Release()
	_, _ = buffer.Write([]byte{0, 0, 0})
	if err := M.SocksaddrSerializer.WriteAddrPort(buffer, destination); err != nil {
		return 0, err
	}
	_, _ = buffer.Write(data)
	packet := buffer.Bytes()
	xorFF(packet, packet)
	n, err := c.Conn.Write(packet)
	if err != nil {
		return 0, err
	}
	if n != len(packet) {
		return 0, io.ErrShortWrite
	}
	return len(data), nil
}

func (c *packetConn) Read(data []byte) (int, error) {
	n, _, err := c.ReadFrom(data)
	return n, err
}

func (c *packetConn) Write(data []byte) (int, error) {
	return c.WriteTo(data, c.destination)
}

func (c *packetConn) RemoteAddr() net.Addr { return c.destination }

func (c *packetConn) Close() error {
	var err error
	c.once.Do(func() {
		_ = c.control.Close()
		err = c.Conn.Close()
	})
	return err
}

var _ net.PacketConn = (*packetConn)(nil)
