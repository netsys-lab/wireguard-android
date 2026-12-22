package main

import (
	"encoding/json"
	"errors"
	"strings"

	bootstrap "golang.zx2c4.com/wireguard/translator/bootstrap"
)

// bootstrapInitError returns the JSON the app receives when bootstrap or SCION
// init fails. Only an init that was cancelled has no code.
func bootstrapInitError(err error) string {
	var be *bootstrap.Error
	if !errors.As(err, &be) {
		be = &bootstrap.Error{Detail: err.Error()}
	}
	raw, err := json.Marshal(be)
	if err != nil {
		return err.Error()
	}
	return string(raw)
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

// mockBootstrapResult simulates the bootstrap. A scenario named like an error
// code fails with that code; exceptions the user granted turn it into "ok".
func mockBootstrapResult(scenario, rawAddress string, trust bootstrap.Options) string {
	const fingerprint = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	address, err := bootstrap.NormalizeAddress(rawAddress)
	if err != nil {
		address = strings.TrimSpace(rawAddress)
	}
	result := &bootstrap.Error{Code: bootstrap.Code(scenario), Address: address, Detail: "mock: " + scenario}
	switch result.Code {
	case bootstrap.CodeHTTPAvailable, bootstrap.CodeHTTPNotAllowed:
		if trust.AllowHTTP {
			return "ok"
		}
	case bootstrap.CodeUntrustedCertificate:
		if trust.AllowInsecureTLS {
			return "ok"
		}
		for _, trusted := range trust.TrustedCertSHA256 {
			if strings.EqualFold(trusted, fingerprint) {
				return "ok"
			}
		}
		result.FingerprintSHA256 = fingerprint
		result.CertReason = bootstrap.CertReasonUnknownAuthority
	case bootstrap.CodeRedirectNotAllowed:
		result.RedirectTarget = "https://other.example.org/topology"
	case bootstrap.CodeServerError:
		result.HTTPStatus = 404
	case bootstrap.CodeInvalidAddress, bootstrap.CodeDNSNotFound, bootstrap.CodeUnreachable,
		bootstrap.CodeTLSFailed, bootstrap.CodeInvalidResponse, bootstrap.CodeSCIONInitFailed:
	default:
		return "ok"
	}
	return bootstrapInitError(result)
}
