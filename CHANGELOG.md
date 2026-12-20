# Changelog

## 0.2.0

- `POST /repeater` with `send=1` also returns the response of that Repeater send: `status`, `time_ms`
  and `response` (base64). When nothing was observed, `response` is `null` and `response_missing` says why.
  The extension watches Repeater traffic with a Montoya `HttpHandler` (it never modifies a request or
  a response) and matches the send it armed by tool, service, method, path and body size. No marker
  header is added to the Repeater tab, so the screenshot shows exactly the request that was sent.
- `GET /health` reports `capabilities: ["repeater-response"]`.
- `clipoc repeater --send` prints that response.
- Concurrent `send=1` calls are serialized (they already switched the selected tab).

## 0.1.0

- Initial release.
