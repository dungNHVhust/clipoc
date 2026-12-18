package clipoc;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * A deliberately small HTTP/1.1 server. Burp's bundled JRE is jlinked without
 * jdk.httpserver, so com.sun.net.httpserver is not available to extensions.
 * One request per connection (Connection: close), Content-Length bodies only.
 */
final class MiniHttp {

    static final int MAX_HEADER = 64 * 1024;
    static final int MAX_BODY = 32 * 1024 * 1024;

    record Request(String method, String path, Map<String, String> query,
                   Map<String, String> headers, byte[] body, String remote) {
        String q(String k, String def) {
            String v = query.get(k);
            return v == null || v.isEmpty() ? def : v;
        }
        String header(String k) {
            return headers.get(k.toLowerCase(Locale.ROOT));
        }
    }

    record Response(int status, String contentType, byte[] body) {
        static Response json(int status, String json) {
            return new Response(status, "application/json", json.getBytes(StandardCharsets.UTF_8));
        }
    }

    interface Handler {
        Response handle(Request r) throws Exception;
    }

    private final ServerSocket server;
    private final ExecutorService pool;
    private final Handler handler;
    private final Thread acceptor;
    private volatile boolean running = true;

    MiniHttp(String bind, int port, Handler handler) throws IOException {
        this.handler = handler;
        this.server = new ServerSocket();
        this.server.setReuseAddress(true);
        this.server.bind(new InetSocketAddress(InetAddress.getByName(bind), port), 64);
        this.pool = Executors.newFixedThreadPool(16, r -> {
            Thread t = new Thread(r, "clipoc-worker");
            t.setDaemon(true);
            return t;
        });
        this.acceptor = new Thread(this::acceptLoop, "clipoc-accept");
        this.acceptor.setDaemon(true);
        this.acceptor.start();
    }

    void stop() {
        running = false;
        try {
            server.close();
        } catch (IOException ignored) {
        }
        pool.shutdownNow();
        try {
            pool.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                pool.execute(() -> serve(s));
            } catch (SocketException e) {
                if (!running) return;
            } catch (IOException ignored) {
            }
        }
    }

    private void serve(Socket s) {
        try (s) {
            s.setSoTimeout(30_000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            Response resp;
            try {
                Request req = read(in, s.getInetAddress().getHostAddress());
                resp = handler.handle(req);
            } catch (BadRequest e) {
                resp = Response.json(400, "{\"error\":" + Json.str(e.getMessage()) + "}");
            } catch (Exception e) {
                resp = Response.json(500, "{\"error\":" + Json.str(String.valueOf(e)) + "}");
            }
            write(out, resp);
        } catch (IOException ignored) {
        }
    }

    static final class BadRequest extends Exception {
        BadRequest(String m) {
            super(m);
        }
    }

    private static Request read(InputStream in, String remote) throws IOException, BadRequest {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0; // matches \r\n\r\n
        while (state < 4) {
            int b = in.read();
            if (b < 0) throw new BadRequest("connection closed before headers ended");
            head.write(b);
            if (head.size() > MAX_HEADER) throw new BadRequest("headers too large");
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = b == '\r' ? 1 : 0;
        }
        String[] lines = head.toString(StandardCharsets.ISO_8859_1).split("\r\n");
        String[] rl = lines[0].split(" ");
        if (rl.length < 2) throw new BadRequest("bad request line");
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0) headers.put(lines[i].substring(0, c).trim().toLowerCase(Locale.ROOT),
                    lines[i].substring(c + 1).trim());
        }
        byte[] body = new byte[0];
        String cl = headers.get("content-length");
        if (cl != null) {
            int n;
            try {
                n = Integer.parseInt(cl);
            } catch (NumberFormatException e) {
                throw new BadRequest("bad content-length");
            }
            if (n < 0 || n > MAX_BODY) throw new BadRequest("body too large");
            body = in.readNBytes(n);
            if (body.length != n) throw new BadRequest("short body");
        } else if (headers.containsKey("transfer-encoding")) {
            throw new BadRequest("chunked bodies are not supported; send Content-Length");
        }
        String target = rl[1];
        String path = target;
        Map<String, String> query = new HashMap<>();
        int qi = target.indexOf('?');
        if (qi >= 0) {
            path = target.substring(0, qi);
            for (String kv : target.substring(qi + 1).split("&")) {
                if (kv.isEmpty()) continue;
                int e = kv.indexOf('=');
                String k = e < 0 ? kv : kv.substring(0, e);
                String v = e < 0 ? "" : kv.substring(e + 1);
                query.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
            }
        }
        return new Request(rl[0].toUpperCase(Locale.ROOT), path, query, headers, body, remote);
    }

    private static void write(OutputStream out, Response r) throws IOException {
        String reason = switch (r.status()) {
            case 200 -> "OK";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 502 -> "Bad Gateway";
            default -> "Status";
        };
        String h = "HTTP/1.1 " + r.status() + " " + reason + "\r\n"
                + "Content-Type: " + r.contentType() + "\r\n"
                + "Content-Length: " + r.body().length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        out.write(r.body());
        out.flush();
    }
}
