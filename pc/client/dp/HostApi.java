package dp;

import static dp.Json.*;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Calls to the host. */
final class HostApi {
    final String base;
    String token;
    String userId;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(10)).build();

    HostApi(String address) {
        String a = address.trim().replaceFirst("^http://", "").replaceAll("/+$", "");
        if (!a.contains(":")) a += ":8420";
        base = "http://" + a;
        URI uri = URI.create(base);
        if (uri.getHost() == null) throw new IllegalArgumentException("Z\u0142y adres hosta");
    }

    Object call(String method, String route, Object body) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/api/v9" + route))
            .timeout(Duration.ofSeconds(30))
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(write(body), StandardCharsets.UTF_8));
        if (token != null) b.header("Authorization", token);
        HttpResponse<String> r = http.send(b.build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        Object result = r.body().isEmpty() ? null : parse(r.body());
        if (r.statusCode() >= 300) {
            throw new IOException(str(map(result).get("message"), "B\u0142\u0105d " + r.statusCode()));
        }
        return result;
    }

    void login(String nick, String password, String hostPassword) throws Exception {
        var r = map(call("POST", "/auth/login",
            obj("login", nick, "password", password, "host_password", hostPassword)));
        token = (String) r.get("token");
        userId = (String) r.get("user_id");
    }

    byte[] download(String url) throws IOException, InterruptedException {
        // only ever talk to our own host
        if (!url.startsWith(base + "/")) throw new IOException("Obcy adres");
        var r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(2)).build(),
            HttpResponse.BodyHandlers.ofByteArray());
        if (r.statusCode() != 200) throw new IOException("Nie mo\u017cna pobra\u0107 pliku");
        return r.body();
    }

    void sendFile(String channel, String name, byte[] data, String text) throws Exception {
        var slot = map(list(map(call("POST", "/channels/" + channel + "/attachments",
            obj("files", List.of(obj("id", "0", "filename", name))))).get("attachments")).get(0));
        var put = http.send(HttpRequest.newBuilder(URI.create((String) slot.get("upload_url")))
            .timeout(Duration.ofMinutes(5))
            .PUT(HttpRequest.BodyPublishers.ofByteArray(data)).build(),
            HttpResponse.BodyHandlers.discarding());
        if (put.statusCode() >= 300) throw new IOException("Nie uda\u0142o si\u0119 wys\u0142a\u0107 pliku (limit 25 MB)");
        call("POST", "/channels/" + channel + "/messages", obj("content", text, "attachments",
            List.of(obj("uploaded_filename", slot.get("upload_filename")))));
    }

    static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    WebSocket socket(String path, Consumer<String> text, Consumer<byte[]> binary, Runnable closed)
        throws Exception {
        return http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
            .buildAsync(URI.create("ws" + base.substring(4) + path), new WebSocket.Listener() {
                private final StringBuilder parts = new StringBuilder();
                private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();

                public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                    parts.append(data);
                    if (last) {
                        String all = parts.toString();
                        parts.setLength(0);
                        text.accept(all);
                    }
                    ws.request(1);
                    return null;
                }

                public CompletionStage<?> onBinary(WebSocket ws, java.nio.ByteBuffer data, boolean last) {
                    byte[] b = new byte[data.remaining()];
                    data.get(b);
                    bytes.write(b, 0, b.length);
                    if (last) {
                        binary.accept(bytes.toByteArray());
                        bytes.reset();
                    }
                    ws.request(1);
                    return null;
                }

                public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
                    closed.run();
                    return null;
                }

                public void onError(WebSocket ws, Throwable error) {
                    closed.run();
                }
            }).get();
    }
}
