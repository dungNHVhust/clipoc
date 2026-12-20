# clipoc

[![CI](https://github.com/dungNHVhust/clipoc/actions/workflows/ci.yml/badge.svg)](https://github.com/dungNHVhust/clipoc/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/dungNHVhust/clipoc)](https://github.com/dungNHVhust/clipoc/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

[English](README.md) · **Tiếng Việt**

Điều khiển Burp Suite từ dòng lệnh, và giữ lại mọi PoC thành bằng chứng có thể đưa thẳng vào báo cáo.

clipoc gồm hai phần:

- **Extension cho Burp** (`clipoc-burp.jar`): mở một HTTP API nhỏ trên máy bạn, có token bảo vệ.
- **CLI** (`clipoc`): gọi vào API đó. Script, CI và AI agent cũng dùng được.

Với hai phần này, bạn gửi được request qua Burp, mở nó trong Repeater, bấm **Send** ngay trong tab đó, rồi lưu khung Request/Response thật của Burp thành ảnh PNG. Bạn cũng lưu được request và response vào Organizer, và lấy lại Proxy history. Mỗi lượt request/response có thể lưu thành file thô, hoặc thành bundle [pocing](https://github.com/anhtv-uwu/pocing) để dựng lại thành video kiểu Repeater.

```console
$ clipoc repeater -u https://www.google.com/robots.txt --name "clipoc demo" --send --shot repeater.png
opened in Repeater → https://www.google.com
pressed Send in the new tab; Repeater says: Done  13,194 bytes | 100 millis
screenshot repeater.png
```

![Khung Request và Response của Burp Repeater, do clipoc lưu ra](docs/images/repeater.png)

## Vì sao làm clipoc

- **REST API của Burp không làm được việc này.** API đi kèm Burp Professional chỉ chạy scan và xem trạng thái scan. Nó không đẩy được request vào Repeater hay Intruder.
- **MCP thì chậm.** Cầu nối MCP thêm một lớp nữa giữa công cụ của bạn và Burp. clipoc chỉ là một lời gọi HTTP tới extension chạy ngay trong Burp, nên thêm vài mili giây so với thời gian của chính request.
- **Chụp ảnh tay mất thời gian.** Ảnh Repeater cho báo cáo thường phải chụp tay từng cái. clipoc để Burp tự vẽ khung của nó ra ảnh, nên lần nào cũng ra cùng một kiểu, không cần cắt ảnh.

## Tính năng

| | |
|---|---|
| **Gửi qua Burp** | Request đi qua đúng HTTP stack của Burp: cấu hình TLS, upstream proxy, và các session handling rule áp cho Extensions. Chọn được HTTP/1.1 hoặc HTTP/2. |
| **Repeater** | Mở request trong một tab Repeater có tên. Tùy chọn bấm **Send** trong tab đó và chờ có response. |
| **Ảnh Repeater thật** | Lưu khung Request \| Response của tab thành PNG, đúng như Burp vẽ, kể cả khi Burp đang mở tab khác. |
| **Organizer** | Lưu request và response vào Organizer kèm ghi chú. |
| **Proxy history** | Liệt kê hoặc xuất Proxy history, lọc theo URL, mới nhất trước. |
| **Bằng chứng** | Lưu file thô `NN-request.http` / `NN-response.http`, nối vào bundle `.poc.zip` của pocing, hoặc dựng ảnh PNG kiểu Burp có đóng khung chỗ cần chỉ. |
| **Dễ dùng trong script** | File request có xuống dòng LF hoặc `Content-Length` sai được sửa tự động; muốn gửi nguyên văn thì dùng `--raw`. Có thể dựng request kiểu curl bằng `-u`, `-H` và `-d`. |
| **Không phụ thuộc gì thêm** | Extension chỉ dùng Montoya API. CLI là một file Go chạy độc lập. |

## Cách hoạt động

```
 CLI clipoc / script / agent                       Burp Suite
 ───────────────────────────                       ──────────────────────────────────────
  clipoc send ...        ── HTTP + X-Clipoc-Token ──▶  extension clipoc (127.0.0.1:8899)
                                                         ├─ Montoya: http().sendRequest()
                                                         ├─ Montoya: repeater(), organizer(), proxy()
                                                         └─ Swing:   bấm Send, vẽ khung ra PNG
```

## Yêu cầu

- **Burp Suite** 2025.12 trở lên. Đã chạy thử trên Burp Suite Professional 2026.6.
- **Tự build:** Java 21+ và Maven, cùng Go 1.23+.
- **Không bắt buộc:** [pocing](https://github.com/anhtv-uwu/pocing) có trong `PATH`, để dùng `--png` và dựng video từ bundle.

## Cài đặt

### 1. Extension cho Burp

Tải `clipoc-burp.jar` từ [bản release mới nhất](https://github.com/dungNHVhust/clipoc/releases/latest), hoặc tự build:

```sh
make extension          # → bin/clipoc-burp.jar
```

Rồi nạp vào Burp:

1. Vào **Extensions → Installed → Add**.
2. Chọn **Extension type** là **Java**, rồi chọn file `clipoc-burp.jar`.

Burp sẽ có thêm tab **clipoc**. Tab này hiện địa chỉ extension đang nghe (mặc định `127.0.0.1:8899`) và một token ngẫu nhiên, được giữ lại sau khi khởi động lại Burp. Bấm **Copy** để sao chép token, hoặc **New token** để đổi token.

### 2. CLI

Tải file chạy cho hệ điều hành của bạn từ [bản release mới nhất](https://github.com/dungNHVhust/clipoc/releases/latest), hoặc:

```sh
go install github.com/dungNHVhust/clipoc/cmd/clipoc@latest
# hoặc
make cli                # → bin/clipoc
```

### 3. Kết nối

```sh
export CLIPOC_TOKEN=<token trong tab clipoc>
export CLIPOC_URL=http://127.0.0.1:8899      # giá trị mặc định
clipoc health
# ok — Burp Suite Professional 2026.6-48833 · clipoc extension 0.2.0
```

## Cách dùng

### Cách đưa request vào

Mọi lệnh cần request đều nhận một trong hai cách:

```sh
-r request.http                          # file request thô ('-' để đọc từ stdin)
-u URL [-X METHOD] [-H 'Name: value']... [-d DATA | -d @file]
```

Dùng `--target https://host[:port]` để chọn nơi gửi request `-r`. Không có cờ này thì clipoc lấy đích từ header `Host` và gửi qua HTTPS; thêm `--http` để gửi HTTP thường.

### Gửi qua Burp

```sh
clipoc send -u 'https://app.example.com/api/users/2' -H 'Authorization: Bearer …'
clipoc send -r login.http --target https://app.example.com --h2
```

Dòng trạng thái in ra stderr, response thô in ra stdout. Mặc định chỉ in 20 000 byte đầu; `--max 0` để in hết, `-q` để chỉ in dòng trạng thái.

Trong cùng lệnh có thể làm thêm:

```sh
--repeater "IDOR #1"      # mở request trong một tab Repeater
--organizer "IDOR #1"     # lưu request và response vào Organizer
--out evidence/idor       # lưu 01-request.http / 01-response.http
--bundle idor.poc.zip --step "đọc user 2"    # nối vào bundle pocing
--png idor.png -m '"email"'                  # dựng ảnh kiểu Burp, đóng khung một giá trị
```

### Repeater và ảnh chụp thật

```sh
# Chỉ mở tab
clipoc repeater -r req.http --target https://app.example.com --name "PoC"

# Mở tab, bấm Send, chờ response rồi lưu khung thật của Burp
clipoc repeater -r req.http --target https://app.example.com --name "PoC" \
  --send --shot poc.png

# Chụp một tab có sẵn, theo tên hoặc số thứ tự (mặc định: tab đang chọn)
clipoc shot --tab "PoC" -o poc.png
clipoc shot --tab 3 --scale 2 -o poc@2x.png
```

Ảnh gồm khung Request | Response, không có Inspector. Ảnh được vẽ ở tỉ lệ của Burp; `--scale N` phóng to ảnh đã vẽ mà không làm xô lệch chữ.

### Proxy history

```sh
clipoc history --contains /api/users --limit 20
clipoc history --contains /api/users --limit 5 --bundle chain.poc.zip
pocing video --bundle chain.poc.zip -o chain.gif
```

### Hai loại ảnh bằng chứng

| | Nguồn | Hợp với |
|---|---|---|
| `repeater --send --shot` / `shot` | Khung Repeater thật của Burp | Cho thấy đúng những gì Burp hiển thị |
| `send --png` | pocing vẽ lại từ request/response thô | Tô dòng, đóng khung giá trị, response rất dài |

## Dùng clipoc từ agent hoặc script

Kết quả của clipoc dễ cho chương trình đọc: response ra stdout, dòng trạng thái ra stderr, và mã thoát khác 0 khi có lỗi. Ví dụ lưu bằng chứng cho một finding:

```sh
F=evidence/FIND-042
clipoc send -r "$F/request.http" --target https://app.example.com \
  --out "$F" --bundle "$F/chain.poc.zip" --step "đọc hồ sơ của user khác" -q
clipoc repeater -r "$F/request.http" --target https://app.example.com \
  --name "FIND-042" --send --shot "$F/burp.png"
```

API bên dưới rất gọn nên cũng có thể gọi trực tiếp, xem mục tiếp theo.

## HTTP API

Mọi request phải có header `X-Clipoc-Token`. Request cần gửi đi nằm nguyên văn trong body. Dữ liệu nhị phân trong response được mã hóa base64.

| Endpoint | Tham số query | Kết quả |
|---|---|---|
| `GET /health` | | `{ok, burp, extension, capabilities}` |
| `POST /send` | `host` `port` `https` `mode=auto\|http1\|http2` `repeater=<tab>` `organizer=<ghi chú>` | `{status, time_ms, service, http_version, request, response}`, hoặc HTTP 502 khi không có response |
| `POST /repeater` | `host` `port` `https` `name` `send=1` `wait_ms` `shot=1` `scale` | `{ok, service, clicked, repeater_status, repeater_info, screenshot}`; từ 0.2.0 với `send=1` có thêm `{status, time_ms, response, response_missing}` (response của đúng lần Send đó, base64) |
| `GET /repeater/screenshot` | `tab=<tên\|số thứ tự>` `scale` | `image/png` |
| `GET /history` | `contains` `limit≤500` `bodies=0\|1` | `{total, items:[{index, method, url, status, request, response}]}` |
| `GET /debug/ui` | `match` `depth` | Cây thành phần Swing của Burp, dạng văn bản |

Nếu không có `host`, đích được lấy từ header `Host` của request.

```sh
curl -s -H "X-Clipoc-Token: $CLIPOC_TOKEN" \
  --data-binary @req.http 'http://127.0.0.1:8899/send?host=app.example.com&port=443&https=1'
```

## Bảo mật

- **Token là mật khẩu của Burp.** Ai có token đều bắt Burp gửi request được, đọc được Proxy history (cookie, token, nội dung request) và dùng được Repeater. Giữ token kín, và bấm **New token** nếu lỡ để lộ.
- **Chỉ nghe trên loopback.** Mặc định là `127.0.0.1`. Nếu container hoặc máy ảo cần gọi vào Burp, hãy bind vào một địa chỉ chỉ nó với tới được, đừng dùng `0.0.0.0`. Extension sẽ cảnh báo khi nghe ngoài loopback.
- **File bằng chứng chứa dữ liệu nhạy cảm.** File thô, bundle và ảnh chụp chứa mọi thứ target trả về. `.gitignore` đi kèm đã loại `*.http`, `*.poc.zip` và `*.png`; đừng bỏ các dòng đó.
- **Chỉ dùng ở nơi được phép kiểm thử.** clipoc chỉ tự động hóa những việc bạn vốn làm tay được trong Burp.

## Giới hạn

- **Bấm Send và chụp ảnh dựa vào cấu trúc giao diện bên trong Burp.** Montoya không có API để bấm Send trong tab Repeater hay vẽ tab đó ra ảnh, nên clipoc tìm các thành phần Swing có tên: `secondarySuiteTabBar`, `repeaterSendButton`, `repeaterStatusLabel` và `rrvSplitViewerSplitPane`. Phiên bản Burp sau có thể đổi các tên này. Khi đó, `clipoc ui --match repeater` cho thấy chỗ đã đổi. Mọi phần khác dùng Montoya API công khai.
- **`--send` đổi tab Repeater đang chọn.** Repeater chỉ dựng nội dung của tab khi tab đó được chọn, nên clipoc chọn tab mới, như khi bạn tự mở.
- **`--scale` chỉ phóng to điểm ảnh.** Burp sắp xếp chữ ở tỉ lệ 1×, nên muốn ảnh nét hơn thì phải tăng tỉ lệ giao diện của chính Burp.
- **API của extension xử lý một request trên mỗi kết nối** và không nhận body dạng chunked. CLI không bao giờ gửi kiểu đó.

## Xử lý sự cố

| Triệu chứng | Nguyên nhân |
|---|---|
| `cannot reach the clipoc extension` | Extension chưa được nạp, sai port, hoặc bạn gọi từ container/máy ảo không với tới được loopback của Burp. |
| `extension refused the token (HTTP 401)` | Token đã bị đổi, hoặc bạn dùng token của một profile Burp khác. Copy lại từ tab clipoc. |
| `no response from https://…` | Burp không nhận được phản hồi. Xem Event log của Burp; nguyên nhân thường gặp là proxy công ty hoặc cấu hình upstream proxy. |
| `Send was not pressed` | Giao diện Burp đã thay đổi. Chạy `clipoc ui --match repeater` và mở issue kèm kết quả. |

## Phát triển

```sh
make test        # unit test Go
make vet         # go vet + kiểm tra gofmt
make all         # bin/clipoc và bin/clipoc-burp.jar
```

Bản release được GitHub Actions build khi push tag `v*`. Mỗi bản gồm jar của extension, file chạy CLI cho Linux, macOS và Windows (amd64 và arm64), và `checksums.txt`.

## Ghi công

- [pocing](https://github.com/anhtv-uwu/pocing) dựng ảnh và video bằng chứng kiểu Burp; `--bundle` ghi đúng định dạng bundle của pocing.
- Xây dựng trên [Montoya API](https://github.com/PortSwigger/burp-extensions-montoya-api) của PortSwigger.

clipoc là dự án độc lập, không liên kết và không được PortSwigger bảo trợ. Burp Suite là nhãn hiệu của PortSwigger Ltd.

## Giấy phép

[MIT](LICENSE)
