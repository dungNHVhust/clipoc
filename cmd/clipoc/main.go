// clipoc drives the clipoc Burp extension: send a request through Burp,
// open it in Repeater, file it in Organizer, pull Proxy history, and keep
// every exchange as PoC evidence (raw files, a pocing bundle, a PNG).
package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// version is set at build time: -ldflags "-X main.version=v1.2.3".
var version = "dev"

const usage = `clipoc — drive Burp Suite from the command line and keep PoC evidence

Usage:
  clipoc health
  clipoc send     REQUEST [send options]
  clipoc repeater REQUEST [--name TAB] [--send [--shot FILE.png [--scale N]]]
  clipoc shot     [--tab TITLE|INDEX] [--scale N] [-o FILE.png]
  clipoc history  [--contains TEXT] [--limit N] [--out DIR] [--bundle FILE.poc.zip]
  clipoc ui       [--match TEXT] [--depth N]
  clipoc version

REQUEST is one of:
  -r FILE                      a raw HTTP request ('-' reads stdin)
  -u URL [-X METHOD] [-H 'Name: value']... [-d DATA | -d @FILE]

Connection (flag or environment variable):
  --api URL      CLIPOC_URL     default http://127.0.0.1:8899
  --token TOKEN  CLIPOC_TOKEN   shown in Burp's clipoc tab

Target:
  --target URL       scheme://host[:port] (default: from -u, else the Host header)
  --http             with -r and no --target, use plain HTTP instead of HTTPS
  --raw              send the -r file byte for byte (no CRLF / Content-Length fix-up)

send options:
  --h2 | --h1        force HTTP/2 or HTTP/1.1 (default: Burp decides)
  --repeater NAME    also open the request in a Repeater tab called NAME
  --organizer NOTE   also file the exchange in Organizer with NOTE
  --out DIR          save NN-request.http / NN-response.http into DIR
  --bundle FILE      append the exchange to a pocing bundle (pocing video --bundle FILE)
  --step NAME        step name inside the bundle
  --png FILE         render a Burp-style image with pocing ($POCING or PATH)
  -m TEXT            box TEXT in that image (repeatable); --hr/--hs RANGES, --pocing 'ARGS'
  --max N            print at most N bytes of the response (default 20000, 0 = all)
  -q                 print only the status line

repeater options:
  --name TAB         Repeater tab title
  --send             press Send in the new tab and wait for the response
  --shot FILE.png    with --send, save Burp's own Request/Response panes as a PNG
  --scale N          enlarge the screenshot N times (default 1)

Docs: https://github.com/dungNHVhust/clipoc
`

func main() {
	if len(os.Args) < 2 {
		fmt.Fprint(os.Stderr, usage)
		os.Exit(2)
	}
	var err error
	switch os.Args[1] {
	case "health":
		err = cmdHealth(os.Args[2:])
	case "send":
		err = cmdSend(os.Args[2:], false)
	case "repeater":
		err = cmdSend(os.Args[2:], true)
	case "history":
		err = cmdHistory(os.Args[2:])
	case "ui":
		err = cmdUI(os.Args[2:])
	case "shot":
		err = cmdShot(os.Args[2:])
	case "version", "--version", "-v":
		fmt.Println("clipoc", version)
		return
	case "-h", "--help", "help":
		fmt.Print(usage)
		return
	default:
		fmt.Fprintf(os.Stderr, "unknown command %q\n\n%s", os.Args[1], usage)
		os.Exit(2)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "clipoc:", err)
		os.Exit(1)
	}
}

// ------------------------------------------------------------------ client

type multi []string

func (m *multi) String() string     { return strings.Join(*m, ", ") }
func (m *multi) Set(v string) error { *m = append(*m, v); return nil }

type conn struct{ api, token string }

func connFlags(fs *flag.FlagSet) *conn {
	c := &conn{}
	fs.StringVar(&c.api, "api", envOr("CLIPOC_URL", "http://127.0.0.1:8899"), "extension URL")
	fs.StringVar(&c.token, "token", os.Getenv("CLIPOC_TOKEN"), "extension token")
	return c
}

func envOr(k, d string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return d
}

func (c *conn) call(method, path string, q url.Values, body []byte, out any) error {
	if c.token == "" {
		return errors.New("no token: pass --token or set CLIPOC_TOKEN (copy it from Burp's clipoc tab)")
	}
	u := strings.TrimRight(c.api, "/") + path
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	req, err := http.NewRequest(method, u, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("X-Clipoc-Token", c.token)
	req.Header.Set("Content-Type", "application/octet-stream")
	// Burp's own timeouts govern the target; this only guards a hung extension.
	hc := &http.Client{Timeout: 10 * time.Minute}
	resp, err := hc.Do(req)
	if err != nil {
		return fmt.Errorf("cannot reach the clipoc extension at %s: %w", c.api, err)
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(resp.Body)
	if err != nil {
		return err
	}
	if err := json.Unmarshal(b, out); err != nil {
		return fmt.Errorf("extension answered HTTP %d with non-JSON: %.200s", resp.StatusCode, b)
	}
	if resp.StatusCode == 401 {
		return errors.New("extension refused the token (HTTP 401)")
	}
	return nil
}

// ------------------------------------------------------------------ health

func cmdHealth(args []string) error {
	fs := flag.NewFlagSet("health", flag.ExitOnError)
	c := connFlags(fs)
	fs.Parse(args)
	var r struct {
		OK        bool   `json:"ok"`
		Burp      string `json:"burp"`
		Extension string `json:"extension"`
		Error     string `json:"error"`
	}
	if err := c.call("GET", "/health", nil, nil, &r); err != nil {
		return err
	}
	if !r.OK {
		return errors.New(r.Error)
	}
	fmt.Printf("ok — %s · clipoc extension %s\n", r.Burp, r.Extension)
	return nil
}

// -------------------------------------------------------------------- send

type sendResult struct {
	Status      int    `json:"status"`
	TimeMs      int    `json:"time_ms"`
	Service     string `json:"service"`
	HTTPVersion string `json:"http_version"`
	Request     []byte `json:"request"`
	Response    []byte `json:"response"`
	Error       string `json:"error"`
	OK          bool   `json:"ok"`
	Clicked     bool   `json:"clicked"`
	RepStatus   string `json:"repeater_status"`
	RepInfo     string `json:"repeater_info"`
	Screenshot  []byte `json:"screenshot"`
	// RespMissing is set (extension 0.2.0+) when Repeater was pressed but no response was
	// observed; Response then stays empty.
	RespMissing string `json:"response_missing"`
}

func cmdSend(args []string, repeaterOnly bool) error {
	name := "send"
	if repeaterOnly {
		name = "repeater"
	}
	fs := flag.NewFlagSet(name, flag.ExitOnError)
	fs.Usage = func() { fmt.Fprint(os.Stderr, usage) }
	c := connFlags(fs)
	var headers, marks multi
	reqFile := fs.String("r", "", "raw request file ('-' = stdin)")
	rawURL := fs.String("u", "", "URL to build a request for")
	method := fs.String("X", "", "method for -u")
	fs.Var(&headers, "H", "header for -u (repeatable)")
	data := fs.String("d", "", "body for -u ('@file' reads a file)")
	target := fs.String("target", "", "scheme://host[:port]")
	plain := fs.Bool("http", false, "plain HTTP for -r without --target")
	h2 := fs.Bool("h2", false, "force HTTP/2")
	h1 := fs.Bool("h1", false, "force HTTP/1.1")
	raw := fs.Bool("raw", false, "send -r byte for byte")
	tab := fs.String("name", "", "Repeater tab name")
	click := fs.Bool("send", false, "repeater: also press Send in the new tab")
	shotOut := fs.String("shot", "", "repeater --send: save a PNG of the tab's request/response panes")
	scale := fs.Float64("scale", 1, "screenshot scale (2 = sharper for reports)")
	repeater := fs.String("repeater", "", "also open in Repeater with this tab name")
	organizer := fs.String("organizer", "", "also file in Organizer with this note")
	outDir := fs.String("out", "", "save raw exchange into DIR")
	bundle := fs.String("bundle", "", "append to pocing bundle")
	step := fs.String("step", "", "bundle step name")
	png := fs.String("png", "", "render PNG with pocing")
	fs.Var(&marks, "m", "pocing mark (repeatable)")
	hr := fs.String("hr", "", "pocing request highlight")
	hs := fs.String("hs", "", "pocing response highlight")
	pocingArgs := fs.String("pocing", "", "extra pocing http args")
	maxOut := fs.Int("max", 20000, "max response bytes to print")
	quiet := fs.Bool("q", false, "status line only")
	fs.Parse(args)

	reqBytes, tgt, err := buildRequest(*reqFile, *rawURL, *method, headers, *data, *target, *raw)
	if err != nil {
		return err
	}
	q := url.Values{}
	if tgt != nil {
		q.Set("host", tgt.Hostname())
		q.Set("port", tgt.Port())
		q.Set("https", strconv.FormatBool(tgt.Scheme == "https"))
	} else {
		q.Set("https", strconv.FormatBool(!*plain))
	}

	var r sendResult
	if repeaterOnly {
		if *tab != "" {
			q.Set("name", *tab)
		}
		if *click {
			q.Set("send", "1")
		}
		if *shotOut != "" {
			if !*click {
				return errors.New("--shot needs --send: the tab has no response until Send is pressed")
			}
			q.Set("shot", "1")
			q.Set("scale", strconv.FormatFloat(*scale, 'f', -1, 64))
		}
		if err := c.call("POST", "/repeater", q, reqBytes, &r); err != nil {
			return err
		}
		if !r.OK {
			return errors.New(r.Error)
		}
		fmt.Println("opened in Repeater →", r.Service)
		if *click {
			if !r.Clicked {
				return fmt.Errorf("Send was not pressed: %s", r.Error)
			}
			fmt.Printf("pressed Send in the new tab; Repeater says: %s  %s\n", r.RepStatus, r.RepInfo)
			// Extension 0.2.0+ also returns the response of that send (older ones leave it empty).
			if len(r.Response) > 0 {
				fmt.Fprintf(os.Stderr, "HTTP %d · %dms · %s\n", r.Status, r.TimeMs, humanBytes(len(r.Response)))
				if !*quiet {
					show := r.Response
					if *maxOut > 0 && len(show) > *maxOut {
						show = show[:*maxOut]
					}
					os.Stdout.Write(show)
					if len(show) > 0 && show[len(show)-1] != '\n' {
						fmt.Println()
					}
				}
			} else if r.RespMissing != "" {
				fmt.Fprintln(os.Stderr, "no response captured:", r.RespMissing)
			}
			if *shotOut != "" {
				if len(r.Screenshot) == 0 {
					return errors.New("Burp returned no screenshot")
				}
				if err := os.WriteFile(*shotOut, r.Screenshot, 0o644); err != nil {
					return err
				}
				fmt.Println("screenshot", *shotOut)
			}
		}
		return nil
	}

	switch {
	case *h2:
		q.Set("mode", "http2")
	case *h1:
		q.Set("mode", "http1")
	}
	if *repeater != "" {
		q.Set("repeater", *repeater)
	}
	if *organizer != "" {
		q.Set("organizer", *organizer)
	}
	if err := c.call("POST", "/send", q, reqBytes, &r); err != nil {
		return err
	}
	if r.Error != "" {
		return fmt.Errorf("%s (after %dms)", r.Error, r.TimeMs)
	}
	fmt.Fprintf(os.Stderr, "HTTP %d · %dms · %s · %s\n", r.Status, r.TimeMs, humanBytes(len(r.Response)), r.Service)
	if !*quiet {
		show := r.Response
		if *maxOut > 0 && len(show) > *maxOut {
			show = show[:*maxOut]
		}
		os.Stdout.Write(show)
		if len(show) < len(r.Response) {
			fmt.Printf("\n… [%d more bytes, use --max 0 or --out]\n", len(r.Response)-len(show))
		} else if len(show) > 0 && show[len(show)-1] != '\n' {
			fmt.Println()
		}
	}
	return keep(r.Request, r.Response, r.TimeMs, *outDir, *bundle, *step, *png, marks, *hr, *hs, *pocingArgs)
}

// keep stores one exchange in every place asked for.
func keep(req, res []byte, ms int, outDir, bundle, step, png string, marks multi, hr, hs, extra string) error {
	if outDir != "" {
		rp, sp, err := saveExchange(outDir, req, res)
		if err != nil {
			return err
		}
		fmt.Fprintln(os.Stderr, "saved", rp, sp)
	}
	if bundle != "" {
		n, err := appendBundle(bundle, step, req, res, ms)
		if err != nil {
			return fmt.Errorf("bundle: %w", err)
		}
		fmt.Fprintf(os.Stderr, "bundle %s: %d step(s)\n", bundle, n)
	}
	if png != "" {
		if err := renderPNG(png, req, res, marks, hr, hs, extra); err != nil {
			return fmt.Errorf("png: %w", err)
		}
		fmt.Fprintln(os.Stderr, "png", png)
	}
	return nil
}

// ----------------------------------------------------------------- history

func cmdHistory(args []string) error {
	fs := flag.NewFlagSet("history", flag.ExitOnError)
	c := connFlags(fs)
	contains := fs.String("contains", "", "URL substring")
	limit := fs.Int("limit", 20, "items, newest first (max 500)")
	outDir := fs.String("out", "", "save each exchange into DIR")
	bundle := fs.String("bundle", "", "append each exchange (oldest first) to a pocing bundle")
	fs.Parse(args)

	q := url.Values{"limit": {strconv.Itoa(*limit)}, "contains": {*contains}}
	if *outDir == "" && *bundle == "" {
		q.Set("bodies", "0")
	}
	var r struct {
		Total int `json:"total"`
		Items []struct {
			Index    int    `json:"index"`
			Method   string `json:"method"`
			URL      string `json:"url"`
			Status   *int   `json:"status"`
			Request  []byte `json:"request"`
			Response []byte `json:"response"`
		} `json:"items"`
		Error string `json:"error"`
	}
	if err := c.call("GET", "/history", q, nil, &r); err != nil {
		return err
	}
	if r.Error != "" {
		return errors.New(r.Error)
	}
	fmt.Fprintf(os.Stderr, "%d of %d proxy items\n", len(r.Items), r.Total)
	// Print and store oldest first, so a bundle plays in the order it happened.
	for i := len(r.Items) - 1; i >= 0; i-- {
		it := r.Items[i]
		st := "---"
		if it.Status != nil {
			st = strconv.Itoa(*it.Status)
		}
		fmt.Printf("#%-6d %-7s %s  %s\n", it.Index, it.Method, st, it.URL)
		if it.Response == nil {
			continue
		}
		if err := keep(it.Request, it.Response, 0, *outDir, *bundle, fmt.Sprintf("#%d", it.Index), "", nil, "", "", ""); err != nil {
			return err
		}
	}
	return nil
}

// ---------------------------------------------------------- request build

// buildRequest returns the raw request and, when known, the target URL.
func buildRequest(file, rawURL, method string, headers multi, data, target string, raw bool) ([]byte, *url.URL, error) {
	var tgt *url.URL
	if target != "" {
		t, err := url.Parse(target)
		if err != nil || (t.Scheme != "http" && t.Scheme != "https") || t.Host == "" {
			return nil, nil, fmt.Errorf("--target must look like https://host[:port]")
		}
		tgt = withPort(t)
	}
	switch {
	case file != "" && rawURL != "":
		return nil, nil, errors.New("use -r or -u, not both")
	case file != "":
		var b []byte
		var err error
		if file == "-" {
			b, err = io.ReadAll(os.Stdin)
		} else {
			b, err = os.ReadFile(file)
		}
		if err != nil {
			return nil, nil, err
		}
		if !raw {
			b = normalize(b)
		}
		return b, tgt, nil
	case rawURL != "":
		u, err := url.Parse(rawURL)
		if err != nil || u.Host == "" {
			return nil, nil, fmt.Errorf("bad -u URL %q", rawURL)
		}
		if tgt == nil {
			tgt = withPort(u)
		}
		var body []byte
		if strings.HasPrefix(data, "@") {
			if body, err = os.ReadFile(data[1:]); err != nil {
				return nil, nil, err
			}
		} else {
			body = []byte(data)
		}
		if method == "" {
			method = "GET"
			if len(body) > 0 {
				method = "POST"
			}
		}
		path := u.RequestURI()
		var b bytes.Buffer
		fmt.Fprintf(&b, "%s %s HTTP/1.1\r\n", method, path)
		has := func(k string) bool {
			for _, h := range headers {
				if i := strings.IndexByte(h, ':'); i > 0 && strings.EqualFold(strings.TrimSpace(h[:i]), k) {
					return true
				}
			}
			return false
		}
		if !has("Host") {
			fmt.Fprintf(&b, "Host: %s\r\n", u.Host)
		}
		if !has("User-Agent") {
			b.WriteString("User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36\r\n")
		}
		if !has("Accept") {
			b.WriteString("Accept: */*\r\n")
		}
		for _, h := range headers {
			b.WriteString(strings.TrimRight(h, "\r\n") + "\r\n")
		}
		if len(body) > 0 && !has("Content-Type") {
			b.WriteString("Content-Type: application/x-www-form-urlencoded\r\n")
		}
		if len(body) > 0 || method == "POST" || method == "PUT" || method == "PATCH" {
			fmt.Fprintf(&b, "Content-Length: %d\r\n", len(body))
		}
		b.WriteString("\r\n")
		b.Write(body)
		return b.Bytes(), tgt, nil
	}
	return nil, nil, errors.New("give a request: -r FILE or -u URL")
}

func withPort(u *url.URL) *url.URL {
	c := *u
	if c.Port() == "" {
		p := "443"
		if c.Scheme == "http" {
			p = "80"
		}
		c.Host = c.Host + ":" + p
	}
	return &c
}

// normalize turns a hand-edited request file into what a server expects:
// CRLF header lines, a blank line, and a Content-Length that matches the
// body. The body itself is never touched.
func normalize(b []byte) []byte {
	var head, body []byte
	if i := bytes.Index(b, []byte("\r\n\r\n")); i >= 0 {
		head, body = b[:i], b[i+4:]
	} else if i := bytes.Index(b, []byte("\n\n")); i >= 0 {
		head, body = b[:i], b[i+2:]
	} else {
		head = bytes.TrimRight(b, "\r\n")
	}
	lines := strings.Split(strings.ReplaceAll(string(head), "\r\n", "\n"), "\n")
	hasCL, chunked := false, false
	for i, l := range lines {
		k, v, ok := strings.Cut(l, ":")
		if i == 0 || !ok {
			continue
		}
		switch strings.ToLower(strings.TrimSpace(k)) {
		case "content-length":
			hasCL = true
			if strings.TrimSpace(v) != strconv.Itoa(len(body)) {
				lines[i] = strings.TrimSpace(k) + ": " + strconv.Itoa(len(body))
			}
		case "transfer-encoding":
			chunked = true
		}
	}
	if !hasCL && !chunked && len(body) > 0 {
		lines = append(lines, "Content-Length: "+strconv.Itoa(len(body)))
	}
	var out bytes.Buffer
	out.WriteString(strings.Join(lines, "\r\n"))
	out.WriteString("\r\n\r\n")
	out.Write(body)
	return out.Bytes()
}

// ----------------------------------------------------------------- storage

func saveExchange(dir string, req, res []byte) (string, string, error) {
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "", "", err
	}
	for n := 1; n < 10000; n++ {
		rp := filepath.Join(dir, fmt.Sprintf("%02d-request.http", n))
		if _, err := os.Stat(rp); err == nil {
			continue
		}
		sp := filepath.Join(dir, fmt.Sprintf("%02d-response.http", n))
		if err := os.WriteFile(rp, req, 0o644); err != nil {
			return "", "", err
		}
		return rp, sp, os.WriteFile(sp, res, 0o644)
	}
	return "", "", errors.New("too many files in " + dir)
}

func renderPNG(out string, req, res []byte, marks multi, hr, hs, extra string) error {
	bin := envOr("POCING", "pocing")
	if _, err := exec.LookPath(bin); err != nil {
		return fmt.Errorf("pocing not found (put it on PATH or set $POCING): %w", err)
	}
	tmp, err := os.MkdirTemp("", "clipoc-png-*")
	if err != nil {
		return err
	}
	defer os.RemoveAll(tmp)
	rp, sp := filepath.Join(tmp, "request.http"), filepath.Join(tmp, "response.http")
	if err := os.WriteFile(rp, req, 0o600); err != nil {
		return err
	}
	if err := os.WriteFile(sp, res, 0o600); err != nil {
		return err
	}
	args := []string{"http", "-r", rp, "-s", sp, "-o", out}
	for _, m := range marks {
		args = append(args, "-m", m)
	}
	if hr != "" {
		args = append(args, "--hr", hr)
	}
	if hs != "" {
		args = append(args, "--hs", hs)
	}
	args = append(args, strings.Fields(extra)...)
	cmd := exec.Command(bin, args...)
	cmd.Stdout, cmd.Stderr = os.Stderr, os.Stderr
	return cmd.Run()
}

func humanBytes(n int) string {
	switch {
	case n >= 1<<20:
		return fmt.Sprintf("%.1fMB", float64(n)/(1<<20))
	case n >= 1<<10:
		return fmt.Sprintf("%.1fKB", float64(n)/(1<<10))
	}
	return fmt.Sprintf("%dB", n)
}

// --------------------------------------------------------------------- ui

func cmdUI(args []string) error {
	fs := flag.NewFlagSet("ui", flag.ExitOnError)
	c := connFlags(fs)
	match := fs.String("match", "", "only lines containing TEXT")
	depth := fs.Int("depth", 60, "max depth")
	fs.Parse(args)
	if c.token == "" {
		return errors.New("no token")
	}
	u := strings.TrimRight(c.api, "/") + "/debug/ui?" + url.Values{"match": {*match}, "depth": {strconv.Itoa(*depth)}}.Encode()
	req, _ := http.NewRequest("GET", u, nil)
	req.Header.Set("X-Clipoc-Token", c.token)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	_, err = io.Copy(os.Stdout, resp.Body)
	return err
}

// -------------------------------------------------------------------- shot

func cmdShot(args []string) error {
	fs := flag.NewFlagSet("shot", flag.ExitOnError)
	c := connFlags(fs)
	tab := fs.String("tab", "", "Repeater tab title or index (default: the selected one)")
	scale := fs.Float64("scale", 1, "scale (2 = sharper)")
	out := fs.String("o", "repeater.png", "output PNG")
	fs.Parse(args)
	if c.token == "" {
		return errors.New("no token: pass --token or set CLIPOC_TOKEN")
	}
	q := url.Values{"scale": {strconv.FormatFloat(*scale, 'f', -1, 64)}}
	if *tab != "" {
		q.Set("tab", *tab)
	}
	req, _ := http.NewRequest("GET", strings.TrimRight(c.api, "/")+"/repeater/screenshot?"+q.Encode(), nil)
	req.Header.Set("X-Clipoc-Token", c.token)
	resp, err := (&http.Client{Timeout: time.Minute}).Do(req)
	if err != nil {
		return fmt.Errorf("cannot reach the clipoc extension at %s: %w", c.api, err)
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(resp.Body)
	if err != nil {
		return err
	}
	if resp.StatusCode != 200 || !bytes.HasPrefix(b, []byte("\x89PNG")) {
		return fmt.Errorf("HTTP %d: %.300s", resp.StatusCode, b)
	}
	if err := os.WriteFile(*out, b, 0o644); err != nil {
		return err
	}
	fmt.Println("screenshot", *out)
	return nil
}
