package dp;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/** One TCP port for everything: REST, files, realtime events and voice. */
final class Server {
    private static final int MAX_JSON = 8 * 1024 * 1024;
    static final int MAX_UPLOAD = 25 * 1024 * 1024;

    final Store store;
    final Api api;
    private ServerSocket socket;
    private final ExecutorService pool = new ThreadPoolExecutor(0, 300, 60, TimeUnit.SECONDS,
        new SynchronousQueue<>());
    private final ScheduledExecutorService saver = Executors.newSingleThreadScheduledExecutor();
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();

    Server(Path dir, String password) throws IOException {
        store = new Store(dir);
        api = new Api(store, password);
    }

    static final class Request {
        String method, path;
        Map<String, String> query = new HashMap<>();
        Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];
        String user;
    }

    static final class Response {
        int status = 200;
        String type = "application/json; charset=utf-8";
        byte[] body = new byte[0];
        String disposition;

        static Response json(Object o) {
            Response r = new Response();
            r.body = Json.write(o).getBytes(StandardCharsets.UTF_8);
            return r;
        }

        static Response empty() {
            Response r = new Response();
            r.status = 204;
            return r;
        }

        static Response error(int status, String message) {
            Response r = json(Json.obj("message", message));
            r.status = status;
            return r;
        }
    }

    int start(int port) throws IOException {
        socket = new ServerSocket(port);
        Thread accept = new Thread(() -> {
            while (!socket.isClosed()) {
                try {
                    Socket client = socket.accept();
                    try {
                        pool.execute(() -> handle(client));
                    }
                    catch (RejectedExecutionException e) {
                        client.close();
                    }
                }
                catch (IOException e) {
                    if (!socket.isClosed()) e.printStackTrace();
                }
            }
        });
        accept.start();
        saver.scheduleWithFixedDelay(this::save, 2, 2, TimeUnit.SECONDS);
        return socket.getLocalPort();
    }

    private void save() {
        try { store.save(); }
        catch (Exception e) { System.err.println("Nie mozna zapisac danych: " + e); }
    }

    void stop() {
        try { socket.close(); }
        catch (IOException ignored) { }
        for (Socket s : open) {
            try { s.close(); }
            catch (IOException ignored) { }
        }
        saver.shutdownNow();
        pool.shutdownNow();
        save();
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != '\n') {
            if (c < 0 || b.size() > 8192) throw new EOFException();
            if (c != '\r') b.write(c);
        }
        return b.toString("UTF-8");
    }

    private void handle(Socket client) {
        open.add(client);
        try (Socket s = client) {
            s.setSoTimeout(30000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String[] first = line(in).split(" ");
            if (first.length < 3) return;
            Request r = new Request();
            r.method = first[0];
            String target = first[1];
            int q = target.indexOf('?');
            r.path = q < 0 ? target : target.substring(0, q);
            if (q >= 0) {
                for (String pair : target.substring(q + 1).split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) {
                        r.query.put(pair.substring(0, eq),
                            URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                    }
                }
            }
            for (String h; !(h = line(in)).isEmpty(); ) {
                if (r.headers.size() > 60) return;
                int colon = h.indexOf(':');
                if (colon > 0) {
                    r.headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        h.substring(colon + 1).trim());
                }
            }
            r.user = api.userOfToken(r.headers.get("authorization"));

            if ("websocket".equalsIgnoreCase(r.headers.get("upgrade"))) {
                out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n" +
                    "Connection: Upgrade\r\nSec-WebSocket-Accept: " +
                    accept(r.headers.get("sec-websocket-key")) + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                s.setSoTimeout(90000);
                Ws ws = new Ws(s, in, out);
                try {
                    if (r.path.equals("/voice")) api.voice(ws, r);
                    else api.gateway(ws, r.headers.get("host"));
                }
                finally {
                    ws.close();
                }
                return;
            }

            Response response;
            try {
                long length = Long.parseLong(r.headers.getOrDefault("content-length", "0"));
                boolean upload = r.path.startsWith("/upload/");
                // Strangers may only send small bodies (login)
                long max = upload ? MAX_UPLOAD : r.user != null ? MAX_JSON : 4096;
                if (length < 0 || length > max) {
                    response = Response.error(413, "Plik lub wiadomosc jest za duza");
                }
                else {
                    if ("100-continue".equalsIgnoreCase(r.headers.get("expect"))) {
                        out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    }
                    r.body = new byte[(int) length];
                    new DataInputStream(in).readFully(r.body);
                    response = api.handle(r);
                }
            }
            catch (IOException e) {
                throw e;
            }
            catch (Api.Failure e) {
                response = Response.error(e.status, e.getMessage());
            }
            catch (IllegalArgumentException e) {
                response = Response.error(400, "Bledne zapytanie");
            }
            catch (Exception e) {
                e.printStackTrace();
                response = Response.error(500, "Blad hosta");
            }

            StringBuilder head = new StringBuilder("HTTP/1.1 " + response.status + " X\r\n");
            head.append("Content-Type: ").append(response.type).append("\r\n");
            head.append("Content-Length: ").append(response.body.length).append("\r\n");
            head.append("X-Content-Type-Options: nosniff\r\n");
            if (response.disposition != null) {
                head.append("Content-Disposition: ").append(response.disposition).append("\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
            out.write(response.body);
            out.flush();
        }
        catch (IOException ignored) {
            // the client went away
        }
        finally {
            open.remove(client);
        }
    }

    private static String accept(String key) {
        try {
            return Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                    .getBytes(StandardCharsets.US_ASCII)));
        }
        catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
