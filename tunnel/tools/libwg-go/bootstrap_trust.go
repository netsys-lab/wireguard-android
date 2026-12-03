package main

import (
	"encoding/json"
	"errors"
	"strings"

	bootstrap "golang.zx2c4.com/wireguard/translator/bootstrap"
)

func bootstrapInitError(err error) string {
	if errors.Is(err, bootstrap.ErrHTTPNotAllowed) {
		return bootstrap.ErrHTTPNotAllowed.Error()
	}
	var cert *bootstrap.UntrustedCertificateError
	if errors.As(err, &cert) {
		return cert.Error()
	}
	// A server can put arbitrary text in an HTTP error response.
	return "bootstrap_failed: " + err.Error()
}

func parseBootstrapTrust(raw string) (bootstrap.Options, error) {
	var trust struct {
		AllowHTTP         bool     `json:"allowHttp"`
		AllowInsecureTLS  bool     `json:"allowInsecureTls"`
		TrustedCertSHA256 []string `json:"trustedCertSha256"`
	}
	if strings.TrimSpace(raw) == "" {
		return bootstrap.Options{}, nil
	}
	if err := json.Unmarshal([]byte(raw), &trust); err != nil {
		return bootstrap.Options{}, err
	}
	return bootstrap.Options{
		AllowHTTP:         trust.AllowHTTP,
		AllowInsecureTLS:  trust.AllowInsecureTLS,
		TrustedCertSHA256: trust.TrustedCertSHA256,
	}, nil
}

func mockBootstrapResult(scenario string, trust bootstrap.Options) string {
	const fingerprint = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	switch scenario {
	case "http_not_allowed":
		if !trust.AllowHTTP {
			return "http_not_allowed"
		}
	case "untrusted_certificate":
		if trust.AllowInsecureTLS {
			return "ok"
		}
		for _, trusted := range trust.TrustedCertSHA256 {
			if strings.EqualFold(trusted, fingerprint) {
				return "ok"
			}
		}
		return "untrusted_certificate sha256=" + fingerprint + ": mock certificate"
	}
	return "ok"
}
