package cmccsocks

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/md5"
	"crypto/sha256"
	"encoding/hex"
	"io"
	"net"
	"net/netip"
	"sync"
	"testing"
	"time"

	"github.com/sagernet/sing/common/bufio"
	M "github.com/sagernet/sing/common/metadata"
	"github.com/stretchr/testify/require"
)

const testUser = "1234567899876543210"
const testPassword = "pAssWord"

func TestKnownAuthVectors(t *testing.T) {
	for _, test := range []struct {
		method    byte
		challenge []byte
		digest    string
		length    int
	}{
		{Method80, []byte{0x42}, "1adf689279da35824f8437556bc8295d38fee332f6b42458f5e6bacdfb7aa7ca", 54},
		{Method82, []byte{1, 2, 3, 4}, "d219186f50f158a5310eef407ceb76b8ffe9e98828eff1938f440efb981662d9", 75},
	} {
		request := authRequest(testUser, testPassword, test.method, test.challenge)
		require.Len(t, request, test.length)
		require.Equal(t, test.digest, hex.EncodeToString(request[22:54]))
		if test.method == Method82 {
			require.Equal(t, "140101010204000000000302271004010105020004", hex.EncodeToString(request[54:]))
		}
	}
}

type netDialer struct{}

func (netDialer) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	return (&net.Dialer{}).DialContext(ctx, network, destination.String())
}

func (netDialer) ListenPacket(ctx context.Context, _ M.Socksaddr) (net.PacketConn, error) {
	return (&net.ListenConfig{}).ListenPacket(ctx, "udp4", "127.0.0.1:0")
}

type decodedReader struct{ io.Reader }

func (r decodedReader) Read(data []byte) (int, error) {
	n, err := r.Reader.Read(data)
	// Deliberately independent of the client's optimized xorFF implementation.
	for i := 0; i < n; i++ {
		data[i] ^= 0xff
	}
	return n, err
}

type testServer struct {
	t           *testing.T
	tcp         net.Listener
	udp         *net.UDPConn
	mu          sync.Mutex
	connections map[net.Conn]bool
	closed      bool
	wg          sync.WaitGroup
}

func newServer(t *testing.T) *testServer {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	require.NoError(t, err)
	u, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	require.NoError(t, err)
	s := &testServer{t: t, tcp: l, udp: u, connections: make(map[net.Conn]bool)}
	s.wg.Add(2)
	go s.accept()
	go s.packets()
	t.Cleanup(func() {
		s.mu.Lock()
		s.closed = true
		_ = s.tcp.Close()
		_ = s.udp.Close()
		for c := range s.connections {
			_ = c.Close()
		}
		s.mu.Unlock()
		s.wg.Wait()
	})
	return s
}

func (s *testServer) client(t *testing.T, method byte) *Client {
	c, err := NewClient(netDialer{}, M.SocksaddrFromNet(s.tcp.Addr()), testUser, testPassword, method)
	require.NoError(t, err)
	return c
}

func (s *testServer) accept() {
	defer s.wg.Done()
	for {
		c, err := s.tcp.Accept()
		if err != nil {
			return
		}
		s.mu.Lock()
		if s.closed {
			s.mu.Unlock()
			_ = c.Close()
			return
		}
		s.connections[c] = true
		s.wg.Add(1)
		s.mu.Unlock()
		go func() {
			defer s.wg.Done()
			defer c.Close()
			defer func() { s.mu.Lock(); delete(s.connections, c); s.mu.Unlock() }()
			s.serve(c)
		}()
	}
}

func (s *testServer) serve(conn net.Conn) {
	_ = conn.SetDeadline(time.Now().Add(10 * time.Second))
	r := decodedReader{conn}
	var hello [3]byte
	if _, err := io.ReadFull(r, hello[:]); err != nil {
		return
	}
	if hello[0] != 5 || hello[1] != 1 || (hello[2] != Method80 && hello[2] != Method82) {
		s.t.Error("invalid CMCC greeting")
		return
	}
	challenge := []byte{0x42}
	response := []byte{5, 0x42}
	if hello[2] == Method82 {
		challenge = []byte{1, 2, 3, 4}
		response = append([]byte{5, Method82}, challenge...)
	}
	// Force ReadFull to handle fragmented control packets.
	for _, b := range response {
		if _, err := conn.Write([]byte{b}); err != nil {
			return
		}
	}
	var prefix [2]byte
	if _, err := io.ReadFull(r, prefix[:]); err != nil {
		return
	}
	username := make([]byte, int(prefix[1]))
	if _, err := io.ReadFull(r, username); err != nil {
		return
	}
	var length [1]byte
	if _, err := io.ReadFull(r, length[:]); err != nil {
		return
	}
	digest := make([]byte, int(length[0]))
	if _, err := io.ReadFull(r, digest); err != nil {
		return
	}
	key := testUser + testPassword
	if hello[2] == Method82 {
		md := md5.Sum([]byte(testPassword))
		key = testUser + hex.EncodeToString(md[:])
		extra := make([]byte, 21)
		if _, err := io.ReadFull(r, extra); err != nil {
			return
		}
		if hex.EncodeToString(extra) != "140101010204000000000302271004010105020004" {
			s.t.Error("invalid 0x82 extension")
			return
		}
	}
	mac := hmac.New(sha256.New, []byte(key))
	_, _ = mac.Write(challenge)
	if prefix[0] != 1 || string(username) != testUser || length[0] != 32 || !hmac.Equal(digest, mac.Sum(nil)) {
		_, _ = conn.Write([]byte{1, 1})
		return
	}
	_, _ = conn.Write([]byte{1, 0})
	var request [3]byte
	if _, err := io.ReadFull(r, request[:]); err != nil {
		return
	}
	if request[0] != 5 || request[2] != 0 {
		s.t.Error("invalid SOCKS command header")
		return
	}
	_, err := M.SocksaddrSerializer.ReadAddrPort(r)
	if err != nil {
		s.t.Error(err)
		return
	}
	var reply bytes.Buffer
	reply.Write([]byte{5, 0, 0})
	if request[1] == 3 {
		// The association must replace this wildcard with the TCP peer IP.
		bind := M.SocksaddrFromNet(s.udp.LocalAddr())
		bind.Addr = netip.IPv4Unspecified()
		_ = M.SocksaddrSerializer.WriteAddrPort(&reply, bind)
	} else {
		_ = M.SocksaddrSerializer.WriteAddrPort(&reply, M.ParseSocksaddr("127.0.0.1:80"))
	}
	_, _ = conn.Write(reply.Bytes())
	if request[1] == 3 {
		_, _ = io.Copy(io.Discard, r)
		return
	}
	_, _ = conn.Write([]byte("server-first"))
	_, _ = io.Copy(conn, r)
}

func (s *testServer) packets() {
	defer s.wg.Done()
	data := make([]byte, 65535)
	for {
		n, from, err := s.udp.ReadFromUDP(data)
		if err != nil {
			return
		}
		packet := append([]byte{}, data[:n]...)
		for i := range packet {
			packet[i] ^= 0xff
		}
		if n < 5 || packet[0] != 0 || packet[1] != 0 || packet[2] != 0 {
			s.t.Error("invalid XOR UDP frame")
			return
		}
		reader := bytes.NewReader(packet[3:])
		if _, err = M.SocksaddrSerializer.ReadAddrPort(reader); err != nil {
			s.t.Error(err)
			return
		}
		payload := packet[n-reader.Len():]
		if bytes.Equal(payload, []byte("fragment")) {
			packet[2] = 1
		}
		_, _ = s.udp.WriteToUDP(packet, from)
	}
}

func TestTCPAndUDPBothMethods(t *testing.T) {
	for _, method := range []byte{Method80, Method82} {
		t.Run(hex.EncodeToString([]byte{method}), func(t *testing.T) {
			s := newServer(t)
			client := s.client(t, method)
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			c, err := client.DialContext(ctx, "tcp", M.ParseSocksaddr("example.com:80"))
			require.NoError(t, err)
			defer c.Close()
			_ = c.SetDeadline(time.Now().Add(3 * time.Second))
			banner := make([]byte, 12)
			_, err = io.ReadFull(c, banner)
			require.NoError(t, err)
			require.Equal(t, "server-first", string(banner))
			payload := bytes.Repeat([]byte{0, 0xff, 1, 0x82, 0x80}, 40000)
			original := append([]byte{}, payload...)
			_, err = bufio.Copy(c, bytes.NewReader(payload))
			require.NoError(t, err)
			require.Equal(t, original, payload)
			require.NoError(t, c.(interface{ CloseWrite() error }).CloseWrite())
			echo, err := io.ReadAll(c)
			require.NoError(t, err)
			require.Equal(t, payload, echo)
			pc, err := client.ListenPacket(ctx, M.ParseSocksaddr("192.0.2.1:53"))
			require.NoError(t, err)
			defer pc.Close()
			require.NoError(t, pc.SetDeadline(time.Now().Add(3*time.Second)))
			for _, data := range [][]byte{bytes.Repeat([]byte("long"), 512), []byte("short"), []byte("fragment"), []byte("again")} {
				before := append([]byte{}, data...)
				n, err := pc.WriteTo(data, M.ParseSocksaddr("192.0.2.1:53"))
				require.NoError(t, err)
				require.Equal(t, len(data), n)
				require.Equal(t, before, data)
				b := make([]byte, 4096)
				n, from, err := pc.ReadFrom(b)
				if bytes.Equal(data, []byte("fragment")) {
					require.ErrorIs(t, err, errInvalidPacket)
					continue
				}
				require.NoError(t, err)
				require.Equal(t, "192.0.2.1:53", from.String())
				require.Equal(t, data, b[:n])
			}
			// The TCP control close must release the UDP socket and unblock reads.
			require.NoError(t, pc.(*packetConn).control.Close())
			_, _, err = pc.ReadFrom(make([]byte, 100))
			require.Error(t, err)
		})
	}
}

func TestReject82WithoutWaitingForChallenge(t *testing.T) {
	client, server := net.Pipe()
	defer client.Close()
	defer server.Close()
	done := make(chan error, 1)
	go func() {
		var greeting [3]byte
		_, _ = io.ReadFull(server, greeting[:])
		_, _ = server.Write([]byte{5, 0xff})
	}()
	go func() {
		_, err := handshake(client, testUser, testPassword, Method82, 1, M.ParseSocksaddr("example.com:80"))
		done <- err
	}()
	select {
	case err := <-done:
		require.ErrorContains(t, err, "rejected authentication method")
	case <-time.After(time.Second):
		t.Fatal("waited for a nonexistent challenge")
	}
}

func TestCancellationClosesHandshake(t *testing.T) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	require.NoError(t, err)
	defer l.Close()
	accepted := make(chan net.Conn, 1)
	go func() {
		c, e := l.Accept()
		if e == nil {
			accepted <- c
		}
	}()
	client, err := NewClient(netDialer{}, M.SocksaddrFromNet(l.Addr()), testUser, testPassword, Method80)
	require.NoError(t, err)
	ctx, cancel := context.WithCancel(context.Background())
	result := make(chan error, 1)
	go func() { _, e := client.DialContext(ctx, "tcp", M.ParseSocksaddr("example.com:80")); result <- e }()
	conn := <-accepted
	defer conn.Close()
	var hello [3]byte
	_, err = io.ReadFull(conn, hello[:])
	require.NoError(t, err)
	cancel()
	select {
	case err := <-result:
		require.ErrorIs(t, err, context.Canceled)
	case <-time.After(time.Second):
		t.Fatal("cancellation did not unblock the handshake")
	}
	_ = conn.SetReadDeadline(time.Now().Add(time.Second))
	_, err = conn.Read(make([]byte, 1))
	require.Error(t, err)
}
