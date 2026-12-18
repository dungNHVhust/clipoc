package main

import (
	"bytes"
	"path/filepath"
	"strings"
	"testing"
)

func TestNormalizeFixesLineEndingsAndLength(t *testing.T) {
	in := "POST /login HTTP/1.1\nHost: example.com\nContent-Length: 999\n\nuser=a&pass=b"
	got := string(normalize([]byte(in)))
	want := "POST /login HTTP/1.1\r\nHost: example.com\r\nContent-Length: 13\r\n\r\nuser=a&pass=b"
	if got != want {
		t.Fatalf("normalize:\n got %q\nwant %q", got, want)
	}
}

func TestNormalizeAddsMissingLength(t *testing.T) {
	got := string(normalize([]byte("POST / HTTP/1.1\r\nHost: x\r\n\r\n{}")))
	if !strings.Contains(got, "Content-Length: 2\r\n\r\n{}") {
		t.Fatalf("no Content-Length added: %q", got)
	}
}

func TestNormalizeLeavesChunkedAndBodylessAlone(t *testing.T) {
	got := string(normalize([]byte("GET / HTTP/1.1\nHost: x")))
	if got != "GET / HTTP/1.1\r\nHost: x\r\n\r\n" {
		t.Fatalf("GET: %q", got)
	}
	chunked := "POST / HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n2\r\n{}\r\n0\r\n\r\n"
	if got := string(normalize([]byte(chunked))); strings.Contains(got, "Content-Length") {
		t.Fatalf("chunked request gained a Content-Length: %q", got)
	}
}

func TestBuildRequestFromURL(t *testing.T) {
	req, tgt, err := buildRequest("", "https://api.example.com/v1/me?id=1", "", multi{"Authorization: Bearer t"}, `{"a":1}`, "", false)
	if err != nil {
		t.Fatal(err)
	}
	s := string(req)
	for _, want := range []string{
		"POST /v1/me?id=1 HTTP/1.1\r\n",
		"Host: api.example.com\r\n",
		"Authorization: Bearer t\r\n",
		"Content-Length: 7\r\n\r\n{\"a\":1}",
	} {
		if !strings.Contains(s, want) {
			t.Errorf("request lacks %q:\n%s", want, s)
		}
	}
	if tgt.Host != "api.example.com:443" || tgt.Scheme != "https" {
		t.Errorf("target = %s", tgt)
	}
}

func TestBuildRequestHonoursUserHeaders(t *testing.T) {
	req, _, err := buildRequest("", "http://example.com:8080/", "PUT", multi{"Host: other", "Content-Type: text/plain"}, "x", "", false)
	if err != nil {
		t.Fatal(err)
	}
	s := string(req)
	if strings.Count(s, "Host:") != 1 || strings.Count(s, "Content-Type:") != 1 {
		t.Fatalf("duplicate headers:\n%s", s)
	}
	if !strings.HasPrefix(s, "PUT / HTTP/1.1\r\n") {
		t.Fatalf("method: %q", s)
	}
}

func TestBuildRequestRejectsBadInput(t *testing.T) {
	if _, _, err := buildRequest("", "", "", nil, "", "", false); err == nil {
		t.Error("no request: want error")
	}
	if _, _, err := buildRequest("a", "https://x", "", nil, "", "", false); err == nil {
		t.Error("-r and -u together: want error")
	}
	if _, _, err := buildRequest("", "https://x/", "", nil, "", "ftp://x", false); err == nil {
		t.Error("ftp target: want error")
	}
}

func TestBundleAppendRoundTrip(t *testing.T) {
	p := filepath.Join(t.TempDir(), "chain.poc.zip")
	for i, name := range []string{"login", "read"} {
		n, err := appendBundle(p, name, []byte("GET /"+name+" HTTP/1.1\r\n\r\n"), []byte("HTTP/1.1 200 OK\r\n\r\n"+name), 10*(i+1))
		if err != nil {
			t.Fatal(err)
		}
		if n != i+1 {
			t.Fatalf("step count = %d, want %d", n, i+1)
		}
	}
	steps, err := readBundle(p)
	if err != nil {
		t.Fatal(err)
	}
	if len(steps) != 2 {
		t.Fatalf("got %d steps", len(steps))
	}
	if steps[1].spec.Name != "read" || steps[1].spec.DelayMs != 20 || steps[1].spec.RequestPath != "02-request.http" {
		t.Errorf("step 2 spec = %+v", steps[1].spec)
	}
	if !bytes.HasSuffix(steps[0].res, []byte("login")) {
		t.Errorf("step 1 response = %q", steps[0].res)
	}
}
