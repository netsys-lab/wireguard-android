package main

import (
	"errors"
	"fmt"
	"reflect"
	"testing"

	bootstrap "golang.zx2c4.com/wireguard/translator/bootstrap"
)

const testFingerprint = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

func TestBootstrapInitError(t *testing.T) {
	wrapped := fmt.Errorf("wrapped: %w", &bootstrap.Error{
		Code: bootstrap.CodeUntrustedCertificate, Address: "https://h", Detail: "x509",
		FingerprintSHA256: testFingerprint, CertReason: bootstrap.CertReasonExpired,
		Err: errors.New("cause"),
	})
	want := `{"code":"untrusted_certificate","address":"https://h","detail":"x509","fingerprintSha256":"` +
		testFingerprint + `","certReason":"expired"}`
	if got := bootstrapInitError(wrapped); got != want {
		t.Errorf("got %s, want %s", got, want)
	}
	// Text that looks like a code must not become one.
	want = `{"code":"","address":"","detail":"device closed: http_not_allowed"}`
	if got := bootstrapInitError(errors.New("device closed: http_not_allowed")); got != want {
		t.Errorf("got %s, want %s", got, want)
	}
}

func TestMockBootstrapResult(t *testing.T) {
	const prefix = `{"code":"%s","address":"http://h:1","detail":"mock: %[1]s"`
	extra := map[string]string{
		"invalid_address": "", "dns_not_found": "", "unreachable": "", "http_available": "",
		"http_not_allowed": "", "tls_failed": "", "invalid_response": "", "scion_init_failed": "",
		"redirect_not_allowed":  `,"redirectTarget":"https://other.example.org/topology"`,
		"untrusted_certificate": `,"fingerprintSha256":"` + testFingerprint + `","certReason":"unknown_authority"`,
		"server_error":          `,"httpStatus":404`,
	}
	for code, fields := range extra {
		want := fmt.Sprintf(prefix, code) + fields + "}"
		if got := mockBootstrapResult(code, "http://H:1/", bootstrap.Options{}); got != want {
			t.Errorf("got %s, want %s", got, want)
		}
	}

	granted := bootstrap.Options{AllowHTTP: true, TrustedCertSHA256: []string{testFingerprint}}
	for _, scenario := range []string{"http_available", "http_not_allowed", "untrusted_certificate", "default"} {
		if got := mockBootstrapResult(scenario, "http://h:1", granted); got != "ok" {
			t.Errorf("%s with exceptions: got %s", scenario, got)
		}
	}
	if got := mockBootstrapResult("untrusted_certificate", "h", bootstrap.Options{AllowHTTP: true}); got == "ok" {
		t.Error("an HTTP exception must not accept a certificate")
	}
}

func TestParseBootstrapTrust(t *testing.T) {
	tests := []struct {
		name string
		raw  string
		want bootstrap.Options
		bad  bool
	}{
		{name: "empty"},
		{name: "strict", raw: "{}"},
		{name: "valid", raw: `{"allowHttp":true,"allowInsecureTls":true,"trustedCertSha256":["abc"],"future":1}`,
			want: bootstrap.Options{AllowHTTP: true, AllowInsecureTLS: true, TrustedCertSHA256: []string{"abc"}}},
		{name: "invalid", raw: `{"allowHttp":true,"trustedCertSha256":false}`, bad: true},
		{name: "malformed", raw: `{"allowHttp":true`, bad: true},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, err := parseBootstrapTrust(tt.raw)
			if (err != nil) != tt.bad || !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("got %+v, error %v; want %+v, error=%t", got, err, tt.want, tt.bad)
			}
		})
	}
}
