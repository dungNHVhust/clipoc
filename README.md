# clipoc

[![CI](https://github.com/dungNHVhust/clipoc/actions/workflows/ci.yml/badge.svg)](https://github.com/dungNHVhust/clipoc/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/dungNHVhust/clipoc)](https://github.com/dungNHVhust/clipoc/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

**English** · [Tiếng Việt](README.vi.md)

Drive Burp Suite from the command line, and keep every proof of concept as evidence you can put straight into a report.

clipoc has two parts:

- **A Burp extension** (`clipoc-burp.jar`) that opens a small, token-protected HTTP API on your machine.
- **A CLI** (`clipoc`) that talks to it. Scripts, CI jobs and AI agents can use it too.

With them you can send a request through Burp, open it in Repeater, press **Send** in that tab, and save a PNG of Burp's own Request/Response panes. You can also file the exchange in Organizer and pull Proxy history. Each exchange can be kept as raw files or as a [pocing](https://github.com/anhtv-uwu/pocing) bundle that replays as a Repeater-style video.

```console
$ clipoc repeater -u https://www.google.com/robots.txt --name "clipoc demo" --send --shot repeater.png
opened in Repeater → https://www.google.com
pressed Send in the new tab; Repeater says: Done  13,194 bytes | 100 millis
screenshot repeater.png
```

![Burp Repeater's Request and Response panes, saved by clipoc](docs/images/repeater.png)

## Why

- **Burp's REST API can't do this.** The API that ships with Burp Professional starts scans and reads their status. It cannot send a request to Repeater or Intruder.
- **MCP adds lag.** An MCP bridge puts another layer between your tool and Burp. clipoc is one plain HTTP call to an extension running inside Burp, so the overhead is a few milliseconds plus the request itself.
- **Screenshots take time.** Repeater screenshots for a report are usually taken by hand, one at a time. clipoc renders Burp's own panes off-screen, so you get the same image every time, without cropping.

## Features

| | |
|---|---|
| **Send through Burp** | Requests go through Burp's own HTTP stack: its TLS settings, its upstream proxy, and any session handling rules scoped to Extensions. HTTP/1.1 or HTTP/2. |
| **Repeater** | Open a request in a named Repeater tab, and optionally press **Send** in that tab and wait for the response. |
| **Real Repeater screenshots** | Save the tab's Request \| Response panes as a PNG, exactly as Burp draws them, even while another tool tab is on screen. |
| **Organizer** | File an exchange in Organizer with a note. |
| **Proxy history** | List or export Proxy history, filtered by URL, newest first. |
| **Evidence** | Save raw `NN-request.http` / `NN-response.http` files, append to a pocing `.poc.zip` bundle, or render a Burp-style PNG with highlights. |
| **Easy to script** | Request files with LF line endings and a stale `Content-Length` are fixed for you, or sent byte for byte with `--raw`. You can also build a request curl-style with `-u`, `-H` and `-d`. |
| **No dependencies** | The extension uses nothing but the Montoya API. The CLI is one static Go binary. |

## How it works

```
 clipoc CLI / script / agent                       Burp Suite
 ───────────────────────────                       ──────────────────────────────────────
  clipoc send ...        ── HTTP + X-Clipoc-Token ──▶  clipoc extension (127.0.0.1:8899)
                                                         ├─ Montoya: http().sendRequest()
                                                         ├─ Montoya: repeater(), organizer(), proxy()
                                                         └─ Swing:   press Send, paint the panes to PNG
```

## Requirements

- **Burp Suite** 2025.12 or newer. Tested with Burp Suite Professional 2026.6.
- **Building from source:** Java 21+ and Maven, plus Go 1.23+.
- **Optional:** [pocing](https://github.com/anhtv-uwu/pocing) on your `PATH` for `--png` and for turning bundles into videos.

## Installation

### 1. The Burp extension

Download `clipoc-burp.jar` from the [latest release](https://github.com/dungNHVhust/clipoc/releases/latest), or build it yourself:

```sh
make extension          # → bin/clipoc-burp.jar
```

Then load it in Burp:

1. Go to **Extensions → Installed → Add**.
2. Set **Extension type** to **Java** and select `clipoc-burp.jar`.

A **clipoc** tab appears. It shows the address the extension listens on (default `127.0.0.1:8899`) and a random token that is kept across restarts. Use **Copy** to copy the token, or **New token** to rotate it.

### 2. The CLI

Download the binary for your platform from the [latest release](https://github.com/dungNHVhust/clipoc/releases/latest), or:

```sh
go install github.com/dungNHVhust/clipoc/cmd/clipoc@latest
# or
make cli                # → bin/clipoc
```

### 3. Connect

```sh
export CLIPOC_TOKEN=<token from the clipoc tab>
export CLIPOC_URL=http://127.0.0.1:8899      # the default
clipoc health
# ok — Burp Suite Professional 2026.6-48833 · clipoc extension 0.2.0
```

## Usage

### Describe a request

Every command that takes a request accepts one of these:

```sh
-r request.http                          # a raw request file ('-' reads stdin)
-u URL [-X METHOD] [-H 'Name: value']... [-d DATA | -d @file]
```

Use `--target https://host[:port]` to choose where a `-r` request goes. Without it, clipoc uses the `Host` header over HTTPS, or plain HTTP with `--http`.

### Send through Burp

```sh
clipoc send -u 'https://app.example.com/api/users/2' -H 'Authorization: Bearer …'
clipoc send -r login.http --target https://app.example.com --h2
```

The status line goes to stderr and the raw response to stdout. Output is capped at 20 000 bytes (`--max 0` prints everything); `-q` prints only the status line.

At the same time you can:

```sh
--repeater "IDOR #1"      # open the request in a Repeater tab
--organizer "IDOR #1"     # file the exchange in Organizer
--out evidence/idor       # save 01-request.http / 01-response.http
--bundle idor.poc.zip --step "read user 2"   # append to a pocing bundle
--png idor.png -m '"email"'                  # render a Burp-style PNG, boxing a value
```

### Repeater, and a real screenshot

```sh
# Open a tab only
clipoc repeater -r req.http --target https://app.example.com --name "PoC"

# Open it, press Send, wait for the response, and save Burp's own panes
clipoc repeater -r req.http --target https://app.example.com --name "PoC" \
  --send --shot poc.png

# Screenshot an existing tab, by title or by index (default: the selected tab)
clipoc shot --tab "PoC" -o poc.png
clipoc shot --tab 3 --scale 2 -o poc@2x.png
```

The screenshot covers the Request | Response panes, without the Inspector. It is painted at Burp's own scale; `--scale N` enlarges the finished image without changing the text layout.

### Proxy history

```sh
clipoc history --contains /api/users --limit 20
clipoc history --contains /api/users --limit 5 --bundle chain.poc.zip
pocing video --bundle chain.poc.zip -o chain.gif
```

### Two kinds of evidence image

| | Source | Best for |
|---|---|---|
| `repeater --send --shot` / `shot` | Burp's real Repeater panes | "This is what Burp showed" |
| `send --png` | Re-drawn by pocing from the raw exchange | Highlighting lines, boxing a value, very long responses |

## Using clipoc from an agent or a script

clipoc's output is meant to be read by a program: the response goes to stdout, the status line to stderr, and the exit code is non-zero on any failure. One way to file evidence for a finding:

```sh
F=evidence/FIND-042
clipoc send -r "$F/request.http" --target https://app.example.com \
  --out "$F" --bundle "$F/chain.poc.zip" --step "read another user's profile" -q
clipoc repeater -r "$F/request.http" --target https://app.example.com \
  --name "FIND-042" --send --shot "$F/burp.png"
```

The API underneath is small, so you can also call it directly. See below.

## HTTP API

Every request must carry `X-Clipoc-Token`. Requests to send are passed as the raw HTTP bytes in the body. Binary data in responses is base64-encoded.

| Endpoint | Query parameters | Response |
|---|---|---|
| `GET /health` | | `{ok, burp, extension, capabilities}` (`capabilities` has `repeater-response` from 0.2.0) |
| `POST /send` | `host` `port` `https` `mode=auto\|http1\|http2` `repeater=<tab>` `organizer=<note>` | `{status, time_ms, service, http_version, request, response}`, or HTTP 502 when there is no response |
| `POST /repeater` | `host` `port` `https` `name` `send=1` `wait_ms` `shot=1` `scale` | `{ok, service, clicked, repeater_status, repeater_info, screenshot}` and, from 0.2.0 with `send=1`, `{status, time_ms, response, response_missing}`: the response of that very Repeater send (base64), or `response_missing` saying why there is none |
| `GET /repeater/screenshot` | `tab=<title\|index>` `scale` | `image/png` |
| `GET /history` | `contains` `limit≤500` `bodies=0\|1` | `{total, items:[{index, method, url, status, request, response}]}` |
| `GET /debug/ui` | `match` `depth` | Burp's Swing component tree, as text |

If `host` is omitted, the target is taken from the request's `Host` header.

```sh
curl -s -H "X-Clipoc-Token: $CLIPOC_TOKEN" \
  --data-binary @req.http 'http://127.0.0.1:8899/send?host=app.example.com&port=443&https=1'
```

## Security

- **The token is a password for your Burp.** Anyone who has it can make Burp send requests, read your Proxy history (cookies, tokens, bodies) and use Repeater. Keep it secret, and rotate it with **New token** if it leaks.
- **Bind to loopback.** The default is `127.0.0.1`. If a container or VM needs to reach Burp, bind to an address that only it can reach rather than `0.0.0.0`. The extension warns when it listens beyond loopback.
- **Evidence files hold secrets.** Raw exchanges, bundles and screenshots contain whatever the target sent back. The included `.gitignore` excludes `*.http`, `*.poc.zip` and `*.png`. Keep it that way.
- **Use only where you are authorized.** clipoc only automates what you could already do by hand in Burp.

## Limitations

- **Pressing Send and taking screenshots rely on Burp's UI internals.** Montoya has no API to press Send in a Repeater tab or to paint one, so clipoc finds named Swing components: `secondarySuiteTabBar`, `repeaterSendButton`, `repeaterStatusLabel` and `rrvSplitViewerSplitPane`. A future Burp release may rename them. If that happens, `clipoc ui --match repeater` shows what changed. Everything else uses the public Montoya API.
- **`--send` switches the selected Repeater tab.** Repeater only builds a tab's editor once that tab is selected, so clipoc selects the new tab, as you would yourself.
- **`--scale` enlarges pixels.** Burp lays its text out at 1×, so a sharper screenshot needs Burp itself running at a higher UI scale.
- **The extension's API serves one request per connection** and does not accept chunked request bodies. The CLI never sends either.

## Troubleshooting

| Symptom | Cause |
|---|---|
| `cannot reach the clipoc extension` | The extension is not loaded, the port is different, or you are calling from a container or VM that cannot reach Burp's loopback address. |
| `extension refused the token (HTTP 401)` | The token was rotated, or you are using a token from a different Burp profile. Copy it again from the clipoc tab. |
| `no response from https://…` | Burp got no answer. Check Burp's Event log; a corporate proxy or upstream-proxy setting is the usual cause. |
| `Send was not pressed` | Burp's UI has changed. Run `clipoc ui --match repeater` and open an issue with the output. |

## Development

```sh
make test        # Go unit tests
make vet         # go vet + gofmt check
make all         # bin/clipoc and bin/clipoc-burp.jar
```

Releases are built by GitHub Actions when a tag `v*` is pushed. Each release contains the extension jar, CLI binaries for Linux, macOS and Windows (amd64 and arm64), and `checksums.txt`.

## Credits

- [pocing](https://github.com/anhtv-uwu/pocing) renders the Burp-style evidence images and videos; its bundle format is what `--bundle` writes.
- Built on PortSwigger's [Montoya API](https://github.com/PortSwigger/burp-extensions-montoya-api).

clipoc is an independent project. It is not affiliated with or endorsed by PortSwigger. Burp Suite is a trademark of PortSwigger Ltd.

## License

[MIT](LICENSE)
