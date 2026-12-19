package libcore

import (
	"crypto/x509"
	"log"

	"github.com/sagernet/sing-box/option"
)

// The app's optional CA bundle replaces system roots for its own clients only.
// Avoid reaching into crypto/x509 private state.
var externalRoots *x509.CertPool
var externalPEM string

func updateRootCACerts(pem []byte) {
	roots := x509.NewCertPool()
	if !roots.AppendCertsFromPEM(pem) {
		log.Println("failed to load external ca.pem")
		return
	}
	externalRoots = roots
	externalPEM = string(pem)
}

func applyCertificateStore(opts *option.Options) {
	if externalRoots != nil && opts.Certificate == nil {
		opts.Certificate = &option.CertificateOptions{Store: "none", Certificate: []string{externalPEM}}
	}
}
