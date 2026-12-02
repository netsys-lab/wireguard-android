package main

import (
	"errors"
	"fmt"
	"reflect"
	"strings"
	"testing"

	bootstrap "golang.zx2c4.com/wireguard/translator/bootstrap"
)

func TestBootstrapTrustErrorsAndMock(t *testing.T) {
	if got := bootstrapInitError(fmt.Errorf("wrapped: %w", bootstrap.ErrHTTPNotAllowed)); got != "http_not_allowed" {
		t.Fatal(got)
	}
	if got := bootstrapInitError(errors.New("remote body: http_not_allowed")); !strings.HasPrefix(got, "bootstrap_failed: ") {
		t.Fatal(got)
	}
	if got := mockBootstrapResult("http_not_allowed", bootstrap.Options{AllowHTTP: true}); got != "ok" {
		t.Fatal(got)
	}
	got := mockBootstrapResult("untrusted_certificate", bootstrap.Options{})
	fp, _, _ := strings.Cut(strings.TrimPrefix(got, "untrusted_certificate sha256="), ":")
	if len(fp) != 64 {
		t.Fatal(got)
	}
	if got := mockBootstrapResult("untrusted_certificate", bootstrap.Options{TrustedCertSHA256: []string{fp}}); got != "ok" {
		t.Fatal(got)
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
