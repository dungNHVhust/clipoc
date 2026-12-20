package clipoc;

import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.HttpMode;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.handler.HttpHandler;
import burp.api.montoya.http.handler.HttpRequestToBeSent;
import burp.api.montoya.http.handler.HttpResponseReceived;
import burp.api.montoya.http.handler.RequestToBeSentAction;
import burp.api.montoya.http.handler.ResponseReceivedAction;
import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.core.ToolType;
import burp.api.montoya.persistence.Preferences;
import burp.api.montoya.proxy.ProxyHttpRequestResponse;

import javax.swing.BorderFactory;
import java.awt.Component;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * clipoc: drive Burp from the command line. Exposes a token-protected local
 * HTTP API to send requests through Burp's HTTP stack, open them in Repeater,
 * file them in Organizer, and read Proxy history back out.
 */
public class Clipoc implements BurpExtension {

    /** Features a client can rely on, reported by /health (0.2.0: the response of a Repeater send). */
    static final String CAPABILITIES = "[\"repeater-response\"]";

    // From the jar manifest (pom version), so a release build reports its tag.
    static final String VERSION = java.util.Objects.requireNonNullElse(
            Clipoc.class.getPackage().getImplementationVersion(), "dev");

    private static final String P_BIND = "clipoc.bind";
    private static final String P_PORT = "clipoc.port";
    private static final String P_TOKEN = "clipoc.token";

    private MontoyaApi api;
    private Preferences prefs;
    private volatile MiniHttp server;
    private volatile String token;

    private final JTextField bindField = new JTextField(14);
    private final JTextField portField = new JTextField(6);
    private final JTextField tokenField = new JTextField(34);
    private final JLabel status = new JLabel();
    private final JTextArea log = new JTextArea(20, 100);

    @Override
    public void initialize(MontoyaApi api) {
        this.api = api;
        this.prefs = api.persistence().preferences();
        api.extension().setName("clipoc");

        String bind = orDefault(prefs.getString(P_BIND), "127.0.0.1");
        Integer port = prefs.getInteger(P_PORT);
        token = prefs.getString(P_TOKEN);
        if (token == null || token.length() < 16) {
            token = newToken();
            prefs.setString(P_TOKEN, token);
        }
        bindField.setText(bind);
        portField.setText(String.valueOf(port == null ? 8899 : port));
        tokenField.setText(token);

        api.http().registerHttpHandler(new RepeaterTap());
        api.userInterface().registerSuiteTab("clipoc", buildUi());
        api.extension().registerUnloadingHandler(this::stop);
        restart();
    }

    // ---------------------------------------------------------------- server

    private synchronized void restart() {
        stop();
        String bind = bindField.getText().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException e) {
            setStatus("port is not a number");
            return;
        }
        String t = tokenField.getText().trim();
        if (t.length() < 16) {
            setStatus("token must be at least 16 characters");
            return;
        }
        token = t;
        prefs.setString(P_BIND, bind);
        prefs.setInteger(P_PORT, port);
        prefs.setString(P_TOKEN, token);
        try {
            server = new MiniHttp(bind, port, this::route);
            String msg = "listening on " + bind + ":" + port;
            if (!bind.equals("127.0.0.1") && !bind.equals("localhost") && !bind.equals("::1")) {
                msg += "  (reachable from the network: anyone with the token can drive Burp)";
            }
            setStatus(msg);
            api.logging().logToOutput("clipoc " + msg);
        } catch (Exception e) {
            setStatus("cannot listen on " + bind + ":" + port + ": " + e.getMessage());
            api.logging().logToError("clipoc: " + e);
        }
    }

    private synchronized void stop() {
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    private MiniHttp.Response route(MiniHttp.Request r) throws Exception {
        if (!authorized(r)) {
            note(r, 401, "bad or missing token");
            return MiniHttp.Response.json(401, "{\"error\":\"bad or missing X-Clipoc-Token\"}");
        }
        MiniHttp.Response resp = switch (r.method() + " " + r.path()) {
            case "GET /health" -> MiniHttp.Response.json(200, Json.obj(
                    "ok", "true",
                    "burp", Json.str(api.burpSuite().version().toString()),
                    "extension", Json.str(VERSION),
                    "capabilities", CAPABILITIES));
            case "POST /send" -> send(r);
            case "POST /repeater" -> repeater(r);
            case "GET /history" -> history(r);
            case "GET /debug/ui" -> debugUi(r);
            case "GET /repeater/screenshot" -> screenshot(r);
            default -> MiniHttp.Response.json(404, "{\"error\":\"unknown endpoint\"}");
        };
        note(r, resp.status(), "");
        return resp;
    }

    private boolean authorized(MiniHttp.Request r) {
        String got = r.header("x-clipoc-token");
        if (got == null) return false;
        return MessageDigest.isEqual(got.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    /** Target from ?host/&port/&https, falling back to the request's Host header. */
    private HttpService service(MiniHttp.Request r, byte[] raw) throws MiniHttp.BadRequest {
        String host = r.q("host", null);
        String hostHeader = null;
        if (host == null) {
            HttpRequest probe = HttpRequest.httpRequest(ByteArray.byteArray(raw));
            hostHeader = probe.headerValue("Host");
            if (hostHeader == null || hostHeader.isBlank()) {
                throw new MiniHttp.BadRequest("no ?host= and the request has no Host header");
            }
            host = hostHeader.trim();
        }
        int port = -1;
        // host may carry a port: "example.com:8443" or "[::1]:8443".
        String portPart = null;
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            if (end < 0) throw new MiniHttp.BadRequest("bad IPv6 host");
            if (host.length() > end + 1 && host.charAt(end + 1) == ':') portPart = host.substring(end + 2);
            host = host.substring(1, end);
        } else if (host.indexOf(':') > 0 && host.indexOf(':') == host.lastIndexOf(':')) {
            portPart = host.substring(host.indexOf(':') + 1);
            host = host.substring(0, host.indexOf(':'));
        }
        if (portPart != null) {
            try {
                port = Integer.parseInt(portPart);
            } catch (NumberFormatException e) {
                throw new MiniHttp.BadRequest("bad port in host: " + portPart);
            }
        }
        String https = r.q("https", null);
        if (r.query().containsKey("port")) {
            try {
                port = Integer.parseInt(r.q("port", ""));
            } catch (NumberFormatException e) {
                throw new MiniHttp.BadRequest("bad port");
            }
        }
        boolean secure = https != null ? truthy(https) : port != 80 && port != 8080;
        if (port <= 0) port = secure ? 443 : 80;
        return HttpService.httpService(host, port, secure);
    }

    private MiniHttp.Response send(MiniHttp.Request r) throws Exception {
        if (r.body().length == 0) throw new MiniHttp.BadRequest("empty body: POST the raw HTTP request");
        HttpService svc = service(r, r.body());
        HttpRequest req = HttpRequest.httpRequest(svc, ByteArray.byteArray(r.body()));
        HttpMode mode = switch (r.q("mode", "auto").toLowerCase(Locale.ROOT)) {
            case "http1", "1", "http/1.1" -> HttpMode.HTTP_1;
            case "http2", "2", "h2" -> HttpMode.HTTP_2;
            default -> HttpMode.AUTO;
        };
        long t0 = System.nanoTime();
        HttpRequestResponse rr = api.http().sendRequest(req, mode);
        long ms = (System.nanoTime() - t0) / 1_000_000;

        String repeaterName = r.q("repeater", null);
        if (repeaterName != null) {
            SwingUtilities.invokeLater(() -> api.repeater().sendToRepeater(req, repeaterName));
        }
        String organizerNote = r.q("organizer", null);
        if (organizerNote != null && rr.response() != null) {
            rr.annotations().setNotes(organizerNote);
            api.organizer().sendToOrganizer(rr);
        }
        if (rr.response() == null) {
            return MiniHttp.Response.json(502, Json.obj(
                    "error", Json.str("no response from " + svc),
                    "time_ms", Long.toString(ms),
                    "request", Json.b64(rr.request().toByteArray().getBytes())));
        }
        return MiniHttp.Response.json(200, Json.obj(
                "status", Integer.toString(rr.response().statusCode()),
                "time_ms", Long.toString(ms),
                "service", Json.str(svc.toString()),
                "http_version", Json.str(rr.response().httpVersion()),
                "request", Json.b64(rr.request().toByteArray().getBytes()),
                "response", Json.b64(rr.response().toByteArray().getBytes())));
    }

    private MiniHttp.Response repeater(MiniHttp.Request r) throws Exception {
        if (r.body().length == 0) throw new MiniHttp.BadRequest("empty body: POST the raw HTTP request");
        HttpService svc = service(r, r.body());
        HttpRequest req = HttpRequest.httpRequest(svc, ByteArray.byteArray(r.body()));
        String name = r.q("name", null);
        boolean click = truthy(r.q("send", "0"));
        if (!click) {
            SwingUtilities.invokeLater(() -> {
                if (name == null) api.repeater().sendToRepeater(req);
                else api.repeater().sendToRepeater(req, name);
            });
            return MiniHttp.Response.json(200, Json.obj("ok", "true", "service", Json.str(svc.toString())));
        }
        // Montoya cannot press Send in a Repeater tab, so press it through Swing.
        // Burp keeps Repeater's tabs in a JTabbedPane named secondarySuiteTabBar
        // and builds a tab's panel (with repeaterSendButton) only once it is
        // selected: wait for the new tab, select it, then press its Send button.
        JTabbedPane[] bar = new JTabbedPane[1];
        int[] before = new int[1];
        onEdt(() -> {
            bar[0] = Ui.repeaterTabs(frame());
            before[0] = bar[0] == null ? -1 : bar[0].getTabCount();
            if (name == null) api.repeater().sendToRepeater(req);
            else api.repeater().sendToRepeater(req, name);
        });
        if (bar[0] == null) {
            return clickFail(svc, "Repeater's tab bar (secondarySuiteTabBar) was not found");
        }
        Component panel = null;
        // Up to 15 s: the first Repeater tab after Burp starts can take several seconds to build.
        for (int i = 0; i < 300 && panel == null; i++) {
            Thread.sleep(50);
            Component[] got = new Component[1];
            onEdt(() -> {
                JTabbedPane tp = bar[0];
                if (tp.getTabCount() <= before[0]) return;
                int idx = tp.getTabCount() - 1;
                if (tp.getSelectedIndex() != idx) tp.setSelectedIndex(idx);
                Component c = tp.getComponentAt(idx);
                if (Ui.byName(c, "repeaterSendButton") != null) got[0] = c;
            });
            panel = got[0];
        }
        if (panel == null) {
            return clickFail(svc, "the new Repeater tab never showed a Send button");
        }
        Component tabPanel = panel;
        String[] start = new String[1];
        // Arm the tap just before the click: the next REPEATER request to this service with this
        // method/path/body is the one we pressed Send for. Only one send is armed at a time.
        tapLock.lock();
        try {
            return repeaterSend(r, svc, req, tabPanel, start);
        } finally {
            tap = null;
            tapLock.unlock();
        }
    }

    private MiniHttp.Response repeaterSend(MiniHttp.Request r, HttpService svc, HttpRequest req,
                                           Component tabPanel, String[] start) throws Exception {
        Tap armed = new Tap(req);
        tap = armed;
        onEdt(() -> {
            start[0] = Ui.text(Ui.byName(tabPanel, "repeaterStatusLabel"));
            Ui.click(Ui.byName(tabPanel, "repeaterSendButton"));
        });
        // Wait for Repeater to report the exchange finished.
        long deadline = System.currentTimeMillis() + Long.parseLong(r.q("wait_ms", "30000"));
        String statusText = start[0];
        boolean sawBusy = false;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(150);
            String[] now = new String[2];
            onEdt(() -> {
                now[0] = Ui.text(Ui.byName(tabPanel, "repeaterStatusLabel"));
                Component cancel = Ui.byName(tabPanel, "repeaterCancelButton");
                now[1] = cancel != null && cancel.isEnabled() ? "busy" : "idle";
            });
            statusText = now[0];
            if ("busy".equals(now[1])) {
                sawBusy = true;
                continue;
            }
            if (sawBusy || (statusText != null && !statusText.equals(start[0]))) break;
        }
        // The response normally arrived before the status label changed; give a slow one the rest of wait_ms.
        long left = Math.max(500, deadline - System.currentTimeMillis());
        armed.done.await(left, TimeUnit.MILLISECONDS);
        String[] extra = new String[1];
        onEdt(() -> extra[0] = Ui.text(Ui.byName(tabPanel, "repeaterAdditionalDataLabel")));
        String shot = "null";
        if (truthy(r.q("shot", "0"))) {
            // Give the editors a moment to lay out the response Repeater just received.
            Thread.sleep(400);
            shot = Json.b64(Shot.png(tabPanel, scale(r)));
        }
        String why = armed.response != null ? "" : armed.why();
        return MiniHttp.Response.json(200, Json.obj("ok", "true", "clicked", "true",
                "service", Json.str(svc.toString()),
                "repeater_status", Json.str(statusText),
                "repeater_info", Json.str(extra[0]),
                "status", armed.response != null ? Integer.toString(armed.status) : "null",
                "time_ms", armed.response != null ? Long.toString(armed.ms) : "null",
                "response", armed.response != null ? Json.b64(armed.response) : "null",
                "response_missing", why.isEmpty() ? "null" : Json.str(why),
                "screenshot", shot));
    }

    // ------------------------------------------------------- repeater response tap

    private final ReentrantLock tapLock = new ReentrantLock();
    private volatile Tap tap;

    /**
     * One armed Repeater send. The request handler claims the matching request (by Burp's message
     * id) and the response handler stores its response. Matching is by tool, service, method, path
     * and body size rather than a marker header: a header added to the tab would show up in the
     * Request pane of the screenshot, which is the proof.
     */
    private static final class Tap {
        final String host, method, path;
        final int port, bodyLen;
        final boolean secure;
        final CountDownLatch done = new CountDownLatch(1);
        volatile int messageId = -1;
        volatile long t0;
        volatile byte[] response;
        volatile int status;
        volatile long ms;

        Tap(HttpRequest req) {
            HttpService s = req.httpService();
            host = s.host().toLowerCase(Locale.ROOT);
            port = s.port();
            secure = s.secure();
            method = req.method();
            path = req.path();
            bodyLen = req.body().length();
        }

        boolean matches(HttpRequest q) {
            HttpService s = q.httpService();
            return s.host().equalsIgnoreCase(host) && s.port() == port && s.secure() == secure
                    && q.method().equals(method) && q.path().equals(path) && q.body().length() == bodyLen;
        }

        String why() {
            return messageId < 0
                    ? "Burp did not report a Repeater request matching the one sent (the click may have done nothing)"
                    : "the target did not answer within wait_ms";
        }
    }

    /** Observes Repeater traffic only; never changes a request or a response. */
    private final class RepeaterTap implements HttpHandler {
        @Override
        public RequestToBeSentAction handleHttpRequestToBeSent(HttpRequestToBeSent request) {
            Tap t = tap;
            if (t != null && t.messageId < 0 && request.toolSource().isFromTool(ToolType.REPEATER) && t.matches(request)) {
                t.t0 = System.nanoTime();
                t.messageId = request.messageId();
            }
            return RequestToBeSentAction.continueWith(request);
        }

        @Override
        public ResponseReceivedAction handleHttpResponseReceived(HttpResponseReceived response) {
            Tap t = tap;
            if (t != null && t.messageId == response.messageId() && t.response == null) {
                t.ms = (System.nanoTime() - t.t0) / 1_000_000;
                t.status = response.statusCode();
                t.response = response.toByteArray().getBytes();
                t.done.countDown();
            }
            return ResponseReceivedAction.continueWith(response);
        }
    }

    /** PNG of a Repeater tab's request/response panes: the selected tab, or ?tab=title|index. */
    private MiniHttp.Response screenshot(MiniHttp.Request r) throws Exception {
        String want = r.q("tab", null);
        JTabbedPane[] bar = new JTabbedPane[1];
        String[] err = new String[1];
        onEdt(() -> {
            bar[0] = Ui.repeaterTabs(frame());
            if (bar[0] == null) {
                err[0] = "Repeater's tab bar was not found";
                return;
            }
            if (want == null) return;
            int idx = -1;
            try {
                idx = Integer.parseInt(want);
            } catch (NumberFormatException e) {
                // Last tab with that title wins: names repeat, the newest is the one wanted.
                for (int i = bar[0].getTabCount() - 1; i >= 0; i--) {
                    if (want.equals(bar[0].getTitleAt(i))) {
                        idx = i;
                        break;
                    }
                }
            }
            if (idx < 0 || idx >= bar[0].getTabCount()) err[0] = "no Repeater tab " + want;
            else bar[0].setSelectedIndex(idx);
        });
        if (err[0] != null) return MiniHttp.Response.json(404, "{\"error\":" + Json.str(err[0]) + "}");
        Component panel = null;
        for (int i = 0; i < 60 && panel == null; i++) {
            Component[] got = new Component[1];
            onEdt(() -> {
                Component c = bar[0].getSelectedComponent();
                if (Ui.byName(c, "rrvSplitViewerSplitPane") != null) got[0] = c;
            });
            panel = got[0];
            if (panel == null) Thread.sleep(50);
        }
        if (panel == null) return MiniHttp.Response.json(404, "{\"error\":\"the Repeater tab has no request/response viewer\"}");
        Thread.sleep(150);
        return new MiniHttp.Response(200, "image/png", Shot.png(panel, scale(r)));
    }

    private static double scale(MiniHttp.Request r) throws MiniHttp.BadRequest {
        try {
            double s = Double.parseDouble(r.q("scale", "1"));
            if (s < 0.5 || s > 4) throw new MiniHttp.BadRequest("scale must be 0.5-4");
            return s;
        } catch (NumberFormatException e) {
            throw new MiniHttp.BadRequest("bad scale");
        }
    }

    private static MiniHttp.Response clickFail(HttpService svc, String why) {
        return MiniHttp.Response.json(200, Json.obj("ok", "true", "clicked", "false",
                "service", Json.str(svc.toString()),
                "error", Json.str(why + "; GET /debug/ui shows Burp's component tree")));
    }

    private MiniHttp.Response debugUi(MiniHttp.Request r) throws Exception {
        String match = r.q("match", "");
        int depth;
        try {
            depth = Integer.parseInt(r.q("depth", "60"));
        } catch (NumberFormatException e) {
            throw new MiniHttp.BadRequest("bad depth");
        }
        StringBuilder sb = new StringBuilder();
        onEdt(() -> Ui.dump(frame(), 0, depth, match, sb));
        return new MiniHttp.Response(200, "text/plain; charset=utf-8", sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private Component frame() {
        return api.userInterface().swingUtils().suiteFrame();
    }

    private static void onEdt(Runnable r) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) r.run();
        else SwingUtilities.invokeAndWait(r);
    }

    private MiniHttp.Response history(MiniHttp.Request r) throws MiniHttp.BadRequest {
        String contains = r.q("contains", "").toLowerCase(Locale.ROOT);
        int limit;
        try {
            limit = Math.max(1, Math.min(500, Integer.parseInt(r.q("limit", "20"))));
        } catch (NumberFormatException e) {
            throw new MiniHttp.BadRequest("bad limit");
        }
        boolean bodies = truthy(r.q("bodies", "1"));
        List<ProxyHttpRequestResponse> all = api.proxy().history();
        List<String> out = new ArrayList<>();
        // Newest first: walk backwards and stop once the limit is met.
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            ProxyHttpRequestResponse h = all.get(i);
            HttpRequest req = h.finalRequest();
            String url = req.url();
            if (!contains.isEmpty() && !url.toLowerCase(Locale.ROOT).contains(contains)) continue;
            boolean has = h.hasResponse();
            out.add(Json.obj(
                    "index", Integer.toString(i),
                    "method", Json.str(req.method()),
                    "url", Json.str(url),
                    "status", has ? Integer.toString(h.response().statusCode()) : "null",
                    "request", bodies ? Json.b64(req.toByteArray().getBytes()) : "null",
                    "response", bodies && has ? Json.b64(h.response().toByteArray().getBytes()) : "null"));
        }
        return MiniHttp.Response.json(200, "{\"total\":" + all.size() + ",\"items\":[" + String.join(",", out) + "]}");
    }

    // -------------------------------------------------------------------- ui

    private JPanel buildUi() {
        JPanel root = new JPanel(new BorderLayout());
        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT));
        row1.add(new JLabel("Bind"));
        row1.add(bindField);
        row1.add(new JLabel("Port"));
        row1.add(portField);
        JButton apply = new JButton("Apply / restart");
        apply.addActionListener(e -> new Thread(this::restart, "clipoc-restart").start());
        row1.add(apply);
        top.add(row1);

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT));
        row2.add(new JLabel("Token (X-Clipoc-Token)"));
        row2.add(tokenField);
        JButton regen = new JButton("New token");
        regen.addActionListener(e -> {
            tokenField.setText(newToken());
            new Thread(this::restart, "clipoc-restart").start();
        });
        row2.add(regen);
        JButton copy = new JButton("Copy");
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(tokenField.getText()), null));
        row2.add(copy);
        top.add(row2);

        JPanel row3 = new JPanel(new FlowLayout(FlowLayout.LEFT));
        row3.add(status);
        top.add(row3);

        log.setEditable(false);
        root.add(top, BorderLayout.NORTH);
        root.add(new JScrollPane(log), BorderLayout.CENTER);
        return root;
    }

    private void setStatus(String s) {
        SwingUtilities.invokeLater(() -> status.setText(s));
    }

    private void note(MiniHttp.Request r, int code, String extra) {
        String line = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + "  " + r.remote()
                + "  " + r.method() + " " + r.path() + "  -> " + code
                + (r.query().containsKey("host") ? "  host=" + r.query().get("host") : "")
                + (extra.isEmpty() ? "" : "  " + extra) + "\n";
        SwingUtilities.invokeLater(() -> {
            log.append(line);
            if (log.getLineCount() > 2000) {
                try {
                    log.replaceRange("", 0, log.getLineEndOffset(500));
                } catch (Exception ignored) {
                }
            }
        });
    }

    // ----------------------------------------------------------------- utils

    private static String newToken() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    private static boolean truthy(String v) {
        return switch (v.toLowerCase(Locale.ROOT)) {
            case "1", "true", "yes", "on" -> true;
            default -> false;
        };
    }

    private static String orDefault(String v, String d) {
        return v == null || v.isBlank() ? d : v;
    }
}
