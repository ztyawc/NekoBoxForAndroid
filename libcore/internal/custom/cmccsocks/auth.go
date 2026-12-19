// Adapted from ztyawc/mihomo-cn2 transport/socks5/cmcc.go, under GPL-3.0.
package cmccsocks

import (
	"bytes"
	"crypto/hmac"
	"crypto/md5"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"strings"

	M "github.com/sagernet/sing/common/metadata"
)

const (
	Method80 byte = 0x80
	Method82 byte = 0x82
)

var fixed82 = [...]byte{
	0x14, 0x01, 0x01, 0x01, 0x02, 0x04, 0x00, 0x00, 0x00, 0x00,
	0x03, 0x02, 0x27, 0x10, 0x04, 0x01, 0x01, 0x05, 0x02, 0x00, 0x04,
}

func ParseMethod(value string) (byte, error) {
	switch strings.ToLower(strings.TrimSpace(value)) {
	case "", "0", "0x00":
		return 0, nil
	case "0x80", "80", "128":
		return Method80, nil
	case "0x82", "82", "130":
		return Method82, nil
	default:
		return 0, fmt.Errorf("unsupported cmcc_auth_method %q; expected 0x80 or 0x82", value)
	}
}

func validate(username, password string, method byte) error {
	if method != Method80 && method != Method82 {
		return fmt.Errorf("unsupported CMCC authentication method 0x%02x", method)
	}
	if len(username) == 0 || len(username) > 255 {
		return fmt.Errorf("CMCC requires a username of 1 to 255 bytes")
	}
	if password == "" {
		return fmt.Errorf("CMCC requires a password")
	}
	return nil
}

func authRequest(username, password string, method byte, challenge []byte) []byte {
	key := username + password
	if method == Method82 {
		digest := md5.Sum([]byte(password))
		key = username + hex.EncodeToString(digest[:])
	}
	mac := hmac.New(sha256.New, []byte(key))
	_, _ = mac.Write(challenge)
	request := append([]byte{1, byte(len(username))}, username...)
	request = append(request, sha256.Size)
	request = mac.Sum(request)
	if method == Method82 {
		request = append(request, fixed82[:]...)
	}
	return request
}

func writeFull(writer io.Writer, data []byte) error {
	for len(data) > 0 {
		n, err := writer.Write(data)
		if n < 0 || n > len(data) {
			return io.ErrShortWrite
		}
		data = data[n:]
		if err != nil {
			return err
		}
		if n == 0 {
			return io.ErrNoProgress
		}
	}
	return nil
}

// handshake expects client writes to be XOR-0xff encoded by the connection.
// Server responses remain plain. In 0x80 the second byte IS the challenge;
// it is not a SOCKS method-selection byte.
func handshake(rw io.ReadWriter, username, password string, method, command byte, destination M.Socksaddr) (M.Socksaddr, error) {
	if err := validate(username, password, method); err != nil {
		return M.Socksaddr{}, err
	}
	if command != 1 && command != 3 {
		return M.Socksaddr{}, fmt.Errorf("unsupported CMCC command 0x%02x", command)
	}
	if err := writeFull(rw, []byte{5, 1, method}); err != nil {
		return M.Socksaddr{}, err
	}
	var response [6]byte
	if _, err := io.ReadFull(rw, response[:2]); err != nil {
		return M.Socksaddr{}, err
	}
	if response[0] != 5 {
		return M.Socksaddr{}, fmt.Errorf("invalid CMCC SOCKS version 0x%02x", response[0])
	}
	challenge := response[1:2]
	if method == Method82 {
		if response[1] == 0xff {
			return M.Socksaddr{}, fmt.Errorf("CMCC server rejected authentication method 0x82")
		}
		if response[1] != Method82 {
			return M.Socksaddr{}, fmt.Errorf("invalid CMCC 0x82 method response")
		}
		if _, err := io.ReadFull(rw, response[2:]); err != nil {
			return M.Socksaddr{}, err
		}
		challenge = response[2:]
	}
	if err := writeFull(rw, authRequest(username, password, method, challenge)); err != nil {
		return M.Socksaddr{}, err
	}
	if _, err := io.ReadFull(rw, response[:2]); err != nil {
		return M.Socksaddr{}, err
	}
	if response[0] != 1 || response[1] != 0 {
		return M.Socksaddr{}, fmt.Errorf("CMCC authentication rejected: version=0x%02x status=0x%02x", response[0], response[1])
	}
	var request bytes.Buffer
	request.Write([]byte{5, command, 0})
	if err := M.SocksaddrSerializer.WriteAddrPort(&request, destination); err != nil {
		return M.Socksaddr{}, err
	}
	if err := writeFull(rw, request.Bytes()); err != nil {
		return M.Socksaddr{}, err
	}
	if _, err := io.ReadFull(rw, response[:3]); err != nil {
		return M.Socksaddr{}, err
	}
	if response[0] != 5 || response[2] != 0 {
		return M.Socksaddr{}, fmt.Errorf("invalid CMCC SOCKS reply header")
	}
	if response[1] != 0 {
		return M.Socksaddr{}, fmt.Errorf("CMCC SOCKS request rejected, code=0x%02x", response[1])
	}
	return M.SocksaddrSerializer.ReadAddrPort(rw)
}
