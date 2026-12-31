package dp;

import static dp.Json.*;

import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * The part of Discord's API which the DiscoPolo apps use, plus a few calls of our own
 * for creating and joining servers.
 */
final class Api {
    static final class Failure extends RuntimeException {
        final int status;
        Failure(int status, String message) { super(message); this.status = status; }
    }

    private static final long VIEW = 1L << 10, REACT = 1L << 6, SEND = 1L << 11, EMBED = 1L << 14,
        ATTACH = 1L << 15, HISTORY = 1L << 16, CONNECT = 1L << 20, SPEAK = 1L << 21,
        MANAGE_MESSAGES = 1L << 13;
    private static final long MEMBER = VIEW | REACT | SEND | EMBED | ATTACH | HISTORY | CONNECT | SPEAK;
    private static final Pattern MENTION = Pattern.compile("<@!?(\\d{1,20})>");

    private final Store store;
    private final String password;

    /** Realtime connections per user. */
    private final Map<String, Set<Ws>> online = new ConcurrentHashMap<>();
    /** Voice: channel ID -> connection -> user ID */
    private final Map<String, Map<Ws, String>> calls = new ConcurrentHashMap<>();
    /** Upload slots: token -> {user, name, size} */
    private final Map<String, Map<String, Object>> uploads = new ConcurrentHashMap<>();
    private int failedLogins;
    private long failedSince;

    Api(Store store, String password) {
        this.store = store;
        this.password = password == null ? "" : password;
    }

    String userOfToken(String token) {
        synchronized (store) { return store.userOfToken(token); }
    }

    int onlineCount() { return online.size(); }

    // ---------------------------------------------------------------- HTTP

    Server.Response handle(Server.Request r) throws Exception {
        String[] p = r.path.substring(1).split("/");

        if (p[0].equals("upload") && p.length == 2 && r.method.equals("PUT")) return upload(p[1], r);
        if (p[0].equals("attachments") && p.length == 3) return attachment(p[1]);
        if (p[0].equals("avatars") && p.length == 3) return avatar(p[2]);
        if (p.length < 3 || !p[0].equals("api")) throw new Failure(404, "Nie ma takiego adresu");

        String[] a = Arrays.copyOfRange(p, 2, p.length);
        String route = r.method + " " + a[0];
        if (route.equals("POST auth") && a.length == 2 && a[1].equals("login")) return login(r);
        if (a[0].equals("experiments")) return Server.Response.json(obj("fingerprint", "discopolo"));
        if (r.user == null) throw new Failure(401, "Zaloguj sie ponownie");

        Map<String, Object> body = r.body.length == 0 || !r.method.matches("POST|PATCH|PUT")
            ? new LinkedHashMap<>() : map(parse(new String(r.body, StandardCharsets.UTF_8)));

        synchronized (store) {
            switch (a[0]) {
                case "users": return users(r, a, body);
                case "guilds": return guilds(r, a, body);
                case "channels": return channels(r, a, body);
                case "discopolo": return own(r, a);
                case "gifs": return Server.Response.json(new ArrayList<>());
                default: throw new Failure(404, "Nie ma takiego adresu");
            }
        }
    }

    private Server.Response login(Server.Request r) throws Exception {
        Map<String, Object> body = map(parse(new String(r.body, StandardCharsets.UTF_8)));
        String login = str(body.get("login"), "").trim();
        String pass = str(body.get("password"), "");
        String hostPass = str(body.get("host_password"), "");
        if (login.length() < 2 || login.length() > 32 || login.contains("\n")) {
            throw new Failure(400, "Nick musi miec od 2 do 32 znakow");
        }
        if (pass.length() < 4 || pass.length() > 100) {
            throw new Failure(400, "Haslo musi miec co najmniej 4 znaki");
        }
        synchronized (this) {
            if (System.currentTimeMillis() - failedSince > 60000) failedLogins = 0;
            if (failedLogins >= 20) throw new Failure(429, "Za duzo blednych prob, poczekaj minute");
        }
        synchronized (store) {
            String id = null;
            for (Map.Entry<String, Object> e : store.table("users").entrySet()) {
                if (str(map(e.getValue()).get("username"), "").equalsIgnoreCase(login)) id = e.getKey();
            }
            if (id == null) {
                // A new nick creates the account
                if (!password.isEmpty() && !MessageDigest.isEqual(
                    password.getBytes(StandardCharsets.UTF_8),
                    hostPass.getBytes(StandardCharsets.UTF_8))) {
                    badLogin();
                    throw new Failure(403, "Bledne haslo hosta");
                }
                if (store.table("users").size() >= 500) throw new Failure(403, "Host jest pelny");
                id = store.newId();
                String salt = store.randomHex(16);
                store.table("users").put(id, obj("username", login, "salt", salt,
                    "hash", Store.hash(pass, salt)));
                if (store.table("guilds").isEmpty()) createGuild("DiscoPolo", id);
                else join(store.table("guilds").keySet().iterator().next(), id);
            }
            else {
                Map<String, Object> u = user(id);
                if (!Store.hash(pass, str(u.get("salt"), "")).equals(u.get("hash"))) {
                    badLogin();
                    throw new Failure(401, "Bledne haslo (albo ktos juz ma ten nick)");
                }
            }
            return Server.Response.json(obj("token", store.newSession(id), "user_id", id));
        }
    }

    private synchronized void badLogin() {
        if (failedLogins++ == 0) failedSince = System.currentTimeMillis();
    }

    // ---------------------------------------------------------------- users

    private Map<String, Object> user(String id) {
        Object u = store.table("users").get(id);
        if (u == null) throw new Failure(404, "Nie ma takiego uzytkownika");
        return map(u);
    }

    private Map<String, Object> publicUser(String id) {
        Map<String, Object> u = user(id);
        return obj("id", id, "username", u.get("username"),
            "global_name", str(u.get("global_name"), str(u.get("username"), "")),
            "avatar", u.get("avatar"));
    }

    private Map<String, Object> member(String guildId, String userId) {
        List<Object> roles = new ArrayList<>();
        return obj("user", publicUser(userId), "user_id", userId, "roles", roles, "nick", null);
    }

    private String status(String userId) { return online.containsKey(userId) ? "online" : "offline"; }

    private Server.Response users(Server.Request r, String[] a, Map<String, Object> body)
        throws Exception {
        String who = a.length > 1 && !a[1].equals("@me") ? a[1] : r.user;
        if (a.length == 2 && r.method.equals("GET")) return Server.Response.json(publicUser(who));
        if (a.length == 2 && r.method.equals("PATCH") && a[1].equals("@me")) {
            Map<String, Object> u = user(r.user);
            if (body.get("global_name") instanceof String) {
                String name = ((String) body.get("global_name")).trim();
                if (name.length() > 32) throw new Failure(400, "Za dluga nazwa");
                if (name.isEmpty()) u.remove("global_name");
                else u.put("global_name", name);
            }
            if (body.get("avatar") instanceof String) u.put("avatar", saveAvatar((String) body.get("avatar")));
            store.changed();
            return Server.Response.json(publicUser(r.user));
        }
        if (a.length < 3) throw new Failure(404, "Nie ma takiego adresu");
        if (a[2].equals("profile")) {
            Map<String, Object> u = user(who);
            if (r.method.equals("PATCH")) {
                if (!who.equals(r.user)) throw new Failure(403, "To nie Twoj profil");
                for (String key : new String[]{"bio", "pronouns"}) {
                    if (body.get(key) instanceof String) {
                        String v = (String) body.get(key);
                        u.put(key, v.substring(0, Math.min(v.length(), 190)));
                    }
                }
                store.changed();
            }
            return Server.Response.json(obj("user", publicUser(who), "user_profile",
                obj("bio", str(u.get("bio"), ""), "pronouns", str(u.get("pronouns"), ""))));
        }
        switch (a[2]) {
            case "guilds":
                if (a.length == 5 && a[4].equals("member")) {
                    guildFor(a[3], r.user);
                    return Server.Response.json(member(a[3], r.user));
                }
                return Server.Response.json(myGuilds(r.user));
            case "settings": return Server.Response.json(obj("guild_folders", new ArrayList<>()));
            case "mentions": return Server.Response.json(new ArrayList<>());
            case "relationships": {
                if (!r.method.equals("GET")) return Server.Response.empty();
                return Server.Response.json(friends(r.user));
            }
            case "channels":
                if (r.method.equals("POST")) {
                    String other = str(body.get("recipient_id"), null);
                    if (other == null && !list(body.get("recipients")).isEmpty()) {
                        other = String.valueOf(list(body.get("recipients")).get(0));
                    }
                    user(other);
                    return Server.Response.json(dmJson(openDm(r.user, other), r.user));
                }
                return Server.Response.json(myDms(r.user));
            default: throw new Failure(404, "Nie ma takiego adresu");
        }
    }

    /** Everybody on this host is shown in the friends list. */
    private List<Object> friends(String me) {
        List<Object> result = new ArrayList<>();
        for (String id : store.table("users").keySet()) {
            if (!id.equals(me)) result.add(obj("id", id, "type", 1, "user", publicUser(id)));
        }
        return result;
    }

    private String saveAvatar(String dataUri) throws Exception {
        int comma = dataUri.indexOf(',');
        if (!dataUri.startsWith("data:image/") || comma < 0 || dataUri.length() > 6_000_000) {
            throw new Failure(400, "Zly obrazek");
        }
        byte[] data = Base64.getDecoder().decode(dataUri.substring(comma + 1));
        int[] size = imageSize(data);
        if (size == null || size[0] > 2048 || size[1] > 2048) throw new Failure(400, "Zly obrazek");
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
        if (image == null) throw new Failure(400, "Zly obrazek");
        BufferedImage out = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
            java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, 0, 0, 256, 256, null);
        g.dispose();
        String hash = store.randomHex(16);
        ImageIO.write(out, "png", store.dir.resolve("avatars").resolve(hash + ".png").toFile());
        return hash;
    }

    private Server.Response avatar(String name) throws IOException {
        if (!name.matches("[0-9a-f]{32}\\.png")) throw new Failure(404, "Brak");
        Path file = store.dir.resolve("avatars").resolve(name);
        if (!Files.exists(file)) throw new Failure(404, "Brak");
        Server.Response r = new Server.Response();
        r.type = "image/png";
        r.body = Files.readAllBytes(file);
        return r;
    }

    // ---------------------------------------------------------------- guilds

    private Map<String, Object> guildFor(String guildId, String userId) {
        Map<String, Object> g = map(store.table("guilds").get(guildId));
        if (!list(g.get("members")).contains(userId)) throw new Failure(403, "Nie jestes na tym serwerze");
        return g;
    }

    private String createGuild(String name, String owner) {
        String id = store.newId();
        List<Object> members = new ArrayList<>();
        members.add(owner);
        store.table("guilds").put(id, obj("name", name, "owner", owner, "members", members,
            "channels", new ArrayList<>()));
        createChannel(id, "ogolny", 0);
        createChannel(id, "Rozmowy", 2);
        return id;
    }

    private String createChannel(String guildId, String name, int type) {
        String id = store.newId();
        store.table("channels").put(id, obj("type", type, "name", name, "guild_id", guildId));
        list(map(store.table("guilds").get(guildId)).get("channels")).add(id);
        return id;
    }

    private void join(String guildId, String userId) {
        Map<String, Object> g = map(store.table("guilds").get(guildId));
        if (g.isEmpty()) throw new Failure(404, "Nie ma takiego serwera");
        if (!list(g.get("members")).contains(userId)) {
            list(g.get("members")).add(userId);
            store.changed();
        }
    }

    private List<Object> roles(String guildId, String userId) {
        List<Object> roles = new ArrayList<>();
        // Only one role; the owner additionally may delete other people's messages
        boolean owner = userId.equals(map(store.table("guilds").get(guildId)).get("owner"));
        roles.add(obj("id", guildId, "name", "@everyone", "color", 0, "position", 0,
            "permissions", Long.toString(owner ? MEMBER | MANAGE_MESSAGES : MEMBER)));
        return roles;
    }

    private List<Object> guildChannels(String guildId) {
        List<Object> result = new ArrayList<>();
        int position = 0;
        for (Object id : list(map(store.table("guilds").get(guildId)).get("channels"))) {
            Map<String, Object> c = map(store.table("channels").get(id));
            result.add(obj("id", id, "type", c.get("type"), "name", c.get("name"), "guild_id", guildId,
                "position", position++, "last_message_id", lastMessage((String) id)));
        }
        return result;
    }

    private List<Object> myGuilds(String userId) {
        List<Object> result = new ArrayList<>();
        for (Map.Entry<String, Object> e : store.table("guilds").entrySet()) {
            Map<String, Object> g = map(e.getValue());
            if (list(g.get("members")).contains(userId)) {
                result.add(obj("id", e.getKey(), "name", g.get("name"), "icon", null,
                    "permissions", Long.toString(MEMBER)));
            }
        }
        return result;
    }

    private Server.Response guilds(Server.Request r, String[] a, Map<String, Object> body) {
        if (a.length == 1 && r.method.equals("POST")) {
            String name = cleanName(body.get("name"), 60);
            if (store.table("guilds").size() >= 200) throw new Failure(403, "Za duzo serwerow");
            String id = createGuild(name, r.user);
            return Server.Response.json(obj("id", id, "name", name));
        }
        if (a.length < 3) throw new Failure(404, "Nie ma takiego adresu");
        Map<String, Object> g = guildFor(a[1], r.user);
        switch (a[2]) {
            case "channels":
                if (r.method.equals("POST")) {
                    if (list(g.get("channels")).size() >= 100) throw new Failure(403, "Za duzo kanalow");
                    int type = Long.valueOf(2).equals(body.get("type")) ? 2 : 0;
                    String id = createChannel(a[1], cleanName(body.get("name"), 40), type);
                    return Server.Response.json(obj("id", id));
                }
                return Server.Response.json(guildChannels(a[1]));
            case "roles": return Server.Response.json(roles(a[1], r.user));
            case "members":
                if (a.length == 4 && list(g.get("members")).contains(a[3])) {
                    return Server.Response.json(member(a[1], a[3]));
                }
                throw new Failure(404, "Nie ma takiej osoby");
            case "emojis":
            case "stickers": return Server.Response.json(new ArrayList<>());
            default: throw new Failure(404, "Nie ma takiego adresu");
        }
    }

    private static String cleanName(Object value, int max) {
        String name = str(value, "").replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty() || name.length() > max) throw new Failure(400, "Zla nazwa");
        return name;
    }

    /** Calls which do not exist in Discord: list and join servers of this host. */
    private Server.Response own(Server.Request r, String[] a) {
        if (a.length == 2 && a[1].equals("guilds")) {
            List<Object> result = new ArrayList<>();
            for (Map.Entry<String, Object> e : store.table("guilds").entrySet()) {
                Map<String, Object> g = map(e.getValue());
                result.add(obj("id", e.getKey(), "name", g.get("name"),
                    "members", list(g.get("members")).size(),
                    "joined", list(g.get("members")).contains(r.user)));
            }
            return Server.Response.json(result);
        }
        if (a.length == 4 && a[1].equals("guilds") && a[3].equals("join") && r.method.equals("POST")) {
            join(a[2], r.user);
            return Server.Response.empty();
        }
        throw new Failure(404, "Nie ma takiego adresu");
    }

    // ---------------------------------------------------------------- DMs and channels

    private String openDm(String a, String b) {
        for (Map.Entry<String, Object> e : store.table("channels").entrySet()) {
            Map<String, Object> c = map(e.getValue());
            List<Object> rec = list(c.get("recipients"));
            if (rec.contains(a) && rec.contains(b) && (!a.equals(b) || new HashSet<>(rec).size() == 1)) {
                return e.getKey();
            }
        }
        String id = store.newId();
        store.table("channels").put(id, obj("type", 1,
            "recipients", new ArrayList<Object>(Arrays.asList(a, b))));
        return id;
    }

    private Map<String, Object> dmJson(String channelId, String me) {
        List<Object> others = new ArrayList<>();
        for (Object id : list(map(store.table("channels").get(channelId)).get("recipients"))) {
            if (!id.equals(me) && others.isEmpty()) others.add(publicUser((String) id));
        }
        if (others.isEmpty()) others.add(publicUser(me));
        return obj("id", channelId, "type", 1, "recipients", others,
            "last_message_id", lastMessage(channelId));
    }

    private List<Object> myDms(String me) {
        List<Object> result = new ArrayList<>();
        for (Map.Entry<String, Object> e : store.table("channels").entrySet()) {
            if (list(map(e.getValue()).get("recipients")).contains(me)) result.add(dmJson(e.getKey(), me));
        }
        return result;
    }

    /** The channel, if this user may see it. */
    private Map<String, Object> channelFor(String channelId, String userId) {
        Map<String, Object> c = map(store.table("channels").get(channelId));
        if (c.isEmpty()) throw new Failure(404, "Nie ma takiego kanalu");
        if (c.get("guild_id") != null) guildFor((String) c.get("guild_id"), userId);
        else if (!list(c.get("recipients")).contains(userId)) throw new Failure(403, "Brak dostepu");
        return c;
    }

    private Collection<Object> audience(Map<String, Object> channel) {
        if (channel.get("guild_id") == null) return new HashSet<>(list(channel.get("recipients")));
        return list(map(store.table("guilds").get(channel.get("guild_id"))).get("members"));
    }

    private List<Object> messages(String channelId) {
        return list(store.table("messages").computeIfAbsent(channelId, k -> new ArrayList<>()));
    }

    private String lastMessage(String channelId) {
        List<Object> all = list(store.table("messages").get(channelId));
        return all.isEmpty() ? null : (String) map(all.get(all.size() - 1)).get("id");
    }

    private Map<String, Object> findMessage(String channelId, String messageId) {
        for (Object o : list(store.table("messages").get(channelId))) {
            if (map(o).get("id").equals(messageId)) return map(o);
        }
        return null;
    }

    private Server.Response channels(Server.Request r, String[] a, Map<String, Object> body)
        throws Exception {
        if (a.length < 2) throw new Failure(404, "Nie ma takiego adresu");
        String channelId = a[1];
        Map<String, Object> channel = channelFor(channelId, r.user);
        if (a.length == 2) {
            return Server.Response.json(channel.get("guild_id") == null ? dmJson(channelId, r.user)
                : obj("id", channelId, "type", channel.get("type"), "name", channel.get("name")));
        }
        String base = "http://" + r.headers.getOrDefault("host", "localhost");

        switch (a[2]) {
            case "typing": {
                Map<String, Object> d = obj("channel_id", channelId, "user_id", r.user);
                if (channel.get("guild_id") != null) d.put("guild_id", channel.get("guild_id"));
                d.put("member", member((String) channel.get("guild_id"), r.user));
                emit(channel, "TYPING_START", d);
                return Server.Response.empty();
            }
            case "attachments": {
                List<Object> slots = new ArrayList<>();
                for (Object f : list(body.get("files"))) {
                    if (uploads.size() > 100) uploads.clear();
                    String token = store.randomHex(24);
                    uploads.put(token, obj("user", r.user,
                        "name", safeName(str(map(f).get("filename"), "plik"))));
                    slots.add(obj("upload_url", base + "/upload/" + token, "upload_filename", token,
                        "id", map(f).get("id")));
                }
                return Server.Response.json(obj("attachments", slots));
            }
            case "pins": {
                List<Object> all = messages(channelId);
                if (a.length == 4) {
                    Map<String, Object> m = findMessage(channelId, a[3]);
                    if (m == null) throw new Failure(404, "Nie ma wiadomosci");
                    m.put("pinned", r.method.equals("PUT"));
                    store.changed();
                    return Server.Response.empty();
                }
                List<Object> pinned = new ArrayList<>();
                for (Object o : all) {
                    if (Boolean.TRUE.equals(map(o).get("pinned"))) {
                        pinned.add(render(channelId, map(o), r.user, base, true));
                    }
                }
                return Server.Response.json(pinned);
            }
            case "messages": return messageRoute(r, a, body, channelId, channel, base);
            default: throw new Failure(404, "Nie ma takiego adresu");
        }
    }

    private Server.Response messageRoute(Server.Request r, String[] a, Map<String, Object> body,
        String channelId, Map<String, Object> channel, String base) throws Exception {
        if (a.length == 3 && r.method.equals("GET")) {
            List<Object> all = messages(channelId);
            int limit = Math.max(1, Math.min(100, Integer.parseInt(r.query.getOrDefault("limit", "50"))));
            int from, to;
            if (r.query.containsKey("after")) {
                from = indexAfter(all, Long.parseLong(r.query.get("after")));
                to = Math.min(all.size(), from + limit);
            }
            else if (r.query.containsKey("around")) {
                int mid = indexAfter(all, Long.parseLong(r.query.get("around")) - 1);
                from = Math.max(0, mid - limit / 2);
                to = Math.min(all.size(), from + limit);
            }
            else {
                to = r.query.containsKey("before")
                    ? indexAfter(all, Long.parseLong(r.query.get("before")) - 1) : all.size();
                from = Math.max(0, to - limit);
            }
            List<Object> result = new ArrayList<>();
            for (int i = to - 1; i >= from; i--) {
                result.add(render(channelId, map(all.get(i)), r.user, base, true));
            }
            return Server.Response.json(result);
        }
        if (a.length == 3 && r.method.equals("POST")) {
            return Server.Response.json(send(r, body, channelId, channel, base));
        }
        if (a.length < 4) throw new Failure(404, "Nie ma takiego adresu");
        Map<String, Object> m = findMessage(channelId, a[3]);
        if (a.length == 5 && a[4].equals("ack")) return Server.Response.empty();
        if (m == null) throw new Failure(404, "Nie ma wiadomosci");

        if (a.length == 4 && r.method.equals("PATCH")) {
            if (!r.user.equals(m.get("author_id"))) throw new Failure(403, "To nie Twoja wiadomosc");
            m.put("content", content(body));
            m.put("edited", Instant.now().toString());
            store.changed();
            broadcast(channel, "MESSAGE_UPDATE", channelId, m, base);
            return Server.Response.json(render(channelId, m, r.user, base, true));
        }
        if (a.length == 4 && r.method.equals("DELETE")) {
            boolean owner = channel.get("guild_id") != null && r.user.equals(
                map(store.table("guilds").get(channel.get("guild_id"))).get("owner"));
            if (!owner && !r.user.equals(m.get("author_id"))) {
                throw new Failure(403, "Nie mozesz usunac tej wiadomosci");
            }
            messages(channelId).remove(m);
            for (Object f : list(m.get("attachments"))) {
                Files.deleteIfExists(store.dir.resolve("files").resolve((String) map(f).get("id")));
            }
            store.changed();
            emit(channel, "MESSAGE_DELETE", obj("id", a[3], "channel_id", channelId));
            return Server.Response.empty();
        }
        if (a.length == 7 && a[4].equals("reactions")) {
            String emoji = URLDecoder.decode(a[5], "UTF-8");
            if (emoji.length() > 40) throw new Failure(400, "Zla reakcja");
            Map<String, Object> reactions = map(m.get("reactions"));
            if (!m.containsKey("reactions")) m.put("reactions", reactions);
            boolean add = r.method.equals("PUT");
            if (add && reactions.size() >= 20 && !reactions.containsKey(emoji)) {
                throw new Failure(400, "Za duzo reakcji");
            }
            List<Object> who = list(reactions.computeIfAbsent(emoji, k -> new ArrayList<>()));
            boolean had = who.contains(r.user);
            if (add && !had) who.add(r.user);
            if (!add) who.remove(r.user);
            if (who.isEmpty()) reactions.remove(emoji);
            if (add != had) {
                store.changed();
                emit(channel, add ? "MESSAGE_REACTION_ADD" : "MESSAGE_REACTION_REMOVE",
                    obj("channel_id", channelId, "message_id", a[3], "user_id", r.user,
                        "emoji", obj("id", null, "name", emoji)));
            }
            return Server.Response.empty();
        }
        throw new Failure(404, "Nie ma takiego adresu");
    }

    /** Index of the first message newer than id. */
    private static int indexAfter(List<Object> all, long id) {
        int i = all.size();
        while (i > 0 && Long.parseLong((String) map(all.get(i - 1)).get("id")) > id) i--;
        return i;
    }

    private static String content(Map<String, Object> body) {
        String content = str(body.get("content"), "");
        if (content.length() > 4000) throw new Failure(400, "Za dluga wiadomosc");
        return content;
    }

    private Map<String, Object> send(Server.Request r, Map<String, Object> body, String channelId,
        Map<String, Object> channel, String base) throws Exception {
        String content = content(body);
        List<Object> attachments = new ArrayList<>();
        for (Object o : list(body.get("attachments"))) {
            String token = str(map(o).get("uploaded_filename"), "");
            Map<String, Object> slot = uploads.get(token);
            if (slot == null || !r.user.equals(slot.get("user")) || slot.get("done") == null) {
                throw new Failure(400, "Plik nie zostal wyslany");
            }
            uploads.remove(token);
            Map<String, Object> file = obj("id", token, "filename", slot.get("name"),
                "size", slot.get("size"), "content_type", type((String) slot.get("name")));
            int[] size = imageSize(Files.readAllBytes(store.dir.resolve("files").resolve(token)));
            if (size != null) {
                file.put("width", size[0]);
                file.put("height", size[1]);
            }
            attachments.add(file);
        }
        if (content.trim().isEmpty() && attachments.isEmpty()) throw new Failure(400, "Pusta wiadomosc");

        Map<String, Object> m = obj("id", store.newId(), "author_id", r.user, "content", content);
        if (!attachments.isEmpty()) m.put("attachments", attachments);
        String replyTo = str(map(body.get("message_reference")).get("message_id"), null);
        if (replyTo != null) m.put("reply_to", replyTo);
        messages(channelId).add(m);
        store.changed();
        broadcast(channel, "MESSAGE_CREATE", channelId, m, base);
        return render(channelId, m, r.user, base, true);
    }

    private void broadcast(Map<String, Object> channel, String event, String channelId,
        Map<String, Object> m, String base) {
        // Each connection has its own base address (LAN or internet) for attachment links
        for (Object user : audience(channel)) {
            for (Ws ws : online.getOrDefault((String) user, Collections.emptySet())) {
                Map<String, Object> d = render(channelId, m, (String) user,
                    hosts.getOrDefault(ws, base), true);
                dispatch(ws, event, d);
            }
        }
    }

    private Map<String, Object> render(String channelId, Map<String, Object> m, String viewer,
        String base, boolean withReply) {
        String author = (String) m.get("author_id");
        Map<String, Object> result = obj("id", m.get("id"), "channel_id", channelId,
            "author", publicUser(author), "content", m.get("content"), "type", 0,
            "edited_timestamp", m.get("edited"), "pinned", Boolean.TRUE.equals(m.get("pinned")),
            "embeds", new ArrayList<>(), "mention_roles", new ArrayList<>());
        Object guild = map(store.table("channels").get(channelId)).get("guild_id");
        if (guild != null) result.put("guild_id", guild);

        List<Object> mentions = new ArrayList<>();
        Matcher match = MENTION.matcher((String) m.get("content"));
        while (match.find() && mentions.size() < 20) {
            if (store.table("users").containsKey(match.group(1))) mentions.add(publicUser(match.group(1)));
        }
        result.put("mentions", mentions);
        result.put("mention_everyone", ((String) m.get("content")).contains("@everyone"));

        List<Object> attachments = new ArrayList<>();
        for (Object o : list(m.get("attachments"))) {
            Map<String, Object> file = new LinkedHashMap<>(map(o));
            String url = base + "/attachments/" + file.get("id") + "/" + encode((String) file.get("filename"));
            file.put("url", url);
            file.put("proxy_url", url);
            attachments.add(file);
        }
        result.put("attachments", attachments);

        List<Object> reactions = new ArrayList<>();
        for (Map.Entry<String, Object> e : map(m.get("reactions")).entrySet()) {
            reactions.add(obj("emoji", obj("id", null, "name", e.getKey()),
                "count", list(e.getValue()).size(), "me", list(e.getValue()).contains(viewer)));
        }
        result.put("reactions", reactions);

        if (withReply && m.get("reply_to") != null) {
            Map<String, Object> other = findMessage(channelId, (String) m.get("reply_to"));
            if (other != null) {
                result.put("referenced_message", render(channelId, other, viewer, base, false));
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- files

    private static String safeName(String name) {
        name = name.replaceAll("[^\\p{L}\\p{N}._ -]", "_");
        if (name.length() > 80) name = name.substring(name.length() - 80);
        return name.isEmpty() || name.startsWith(".") ? "plik" + name : name;
    }

    private static String encode(String s) {
        try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); }
        catch (UnsupportedEncodingException e) { throw new IllegalStateException(e); }
    }

    private static String type(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".mp4")) return "video/mp4";
        return "application/octet-stream";
    }

    private static int[] imageSize(byte[] data) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                return new int[]{reader.getWidth(0), reader.getHeight(0)};
            }
            finally {
                reader.dispose();
            }
        }
        catch (Exception e) {
            return null;
        }
    }

    private Server.Response upload(String token, Server.Request r) throws IOException {
        Map<String, Object> slot = uploads.get(token);
        if (slot == null || slot.get("done") != null) throw new Failure(404, "Zly adres wysylania");
        long total = 0;
        try (java.util.stream.Stream<Path> files = Files.list(store.dir.resolve("files"))) {
            total = files.mapToLong(f -> f.toFile().length()).sum();
        }
        if (total + r.body.length > 5L * 1024 * 1024 * 1024) throw new Failure(507, "Brak miejsca na hoscie");
        Files.write(store.dir.resolve("files").resolve(token), r.body);
        slot.put("size", r.body.length);
        slot.put("done", true);
        return Server.Response.json(obj());
    }

    private Server.Response attachment(String id) throws IOException {
        if (!id.matches("[0-9a-f]{48}")) throw new Failure(404, "Brak");
        Path file = store.dir.resolve("files").resolve(id);
        if (!Files.exists(file)) throw new Failure(404, "Brak");
        Server.Response r = new Server.Response();
        r.body = Files.readAllBytes(file);
        int[] size = imageSize(r.body);
        r.type = size != null ? "image/png" : "application/octet-stream";
        if (size == null) r.disposition = "attachment";
        return r;
    }

    // ---------------------------------------------------------------- realtime

    private final Map<Ws, String> hosts = new ConcurrentHashMap<>();
    private final Map<Ws, Integer> sequence = new ConcurrentHashMap<>();

    private void dispatch(Ws ws, String event, Object data) {
        int seq = sequence.merge(ws, 1, Integer::sum);
        ws.send(Ws.TEXT, write(obj("t", event, "s", seq, "op", 0, "d", data))
            .getBytes(StandardCharsets.UTF_8));
    }

    private void emit(Map<String, Object> channel, String event, Object data) {
        for (Object user : audience(channel)) {
            for (Ws ws : online.getOrDefault((String) user, Collections.emptySet())) {
                dispatch(ws, event, data);
            }
        }
    }

    void gateway(Ws ws, String host) throws IOException {
        String user = null;
        if (host != null) hosts.put(ws, "http://" + host);
        ws.send(Ws.TEXT, write(obj("t", null, "s", null, "op", 10,
            "d", obj("heartbeat_interval", 30000))).getBytes(StandardCharsets.UTF_8));
        try {
            for (Ws.Message msg; (msg = ws.read(65536)) != null; ) {
                Map<String, Object> m = map(parse(new String(msg.data, StandardCharsets.UTF_8)));
                long op = m.get("op") instanceof Long ? (Long) m.get("op") : -99;
                Map<String, Object> d = map(m.get("d"));
                if (op == 2 && user == null) {
                    synchronized (store) {
                        user = store.userOfToken(str(d.get("token"), null));
                        if (user == null) return;
                        online.computeIfAbsent(user, k -> ConcurrentHashMap.newKeySet()).add(ws);
                        dispatch(ws, "READY", ready(user));
                    }
                }
                else if (op == 1) {
                    ws.send(Ws.TEXT, "{\"t\":null,\"s\":null,\"op\":11}".getBytes());
                }
                else if (op == 37 && user != null) {
                    synchronized (store) {
                        for (Map.Entry<String, Object> e : map(d.get("subscriptions")).entrySet()) {
                            List<Object> asked = new ArrayList<>(map(map(e.getValue()).get("channels")).values());
                            if (asked.isEmpty() || list(asked.get(0)).isEmpty()) continue;
                            guildFor(e.getKey(), user);
                            dispatch(ws, "GUILD_MEMBER_LIST_UPDATE", memberList(e.getKey()));
                        }
                    }
                }
            }
        }
        catch (IllegalArgumentException | Failure ignored) {
        }
        finally {
            sequence.remove(ws);
            hosts.remove(ws);
            if (user != null) {
                Set<Ws> set = online.get(user);
                if (set != null) {
                    set.remove(ws);
                    if (set.isEmpty()) online.remove(user);
                }
            }
        }
    }

    private Map<String, Object> memberList(String guildId) {
        List<Object> items = new ArrayList<>();
        List<Object> members = list(map(store.table("guilds").get(guildId)).get("members"));
        for (String state : new String[]{"online", "offline"}) {
            List<Object> group = new ArrayList<>();
            for (Object id : members) {
                if (!status((String) id).equals(state)) continue;
                Map<String, Object> m = member(guildId, (String) id);
                m.put("presence", obj("user_id", id, "status", state));
                group.add(obj("member", m));
            }
            if (group.isEmpty()) continue;
            items.add(obj("group", obj("id", state, "count", group.size())));
            items.addAll(group.subList(0, Math.min(group.size(), 100)));
        }
        return obj("guild_id", guildId, "ops",
            new ArrayList<>(Collections.singletonList(obj("op", "SYNC", "items", items))));
    }

    private Map<String, Object> ready(String userId) {
        List<Object> guilds = new ArrayList<>();
        List<Object> merged = new ArrayList<>();
        for (Object o : myGuilds(userId)) {
            Map<String, Object> g = map(o);
            String id = (String) g.get("id");
            g.put("channels", guildChannels(id));
            g.put("roles", roles(id, userId));
            g.put("emojis", new ArrayList<>());
            g.put("stickers", new ArrayList<>());
            guilds.add(g);
            merged.add(new ArrayList<>(Collections.singletonList(member(id, userId))));
        }
        List<Object> presences = new ArrayList<>();
        for (String id : online.keySet()) presences.add(obj("user_id", id, "status", "online"));
        return obj("user", publicUser(userId), "guilds", guilds, "merged_members", merged,
            "private_channels", myDms(userId), "relationships", friends(userId),
            "presences", presences, "read_state", obj("entries", new ArrayList<>()));
    }

    // ---------------------------------------------------------------- voice

    /** Everything a participant sends is passed on to the others, prefixed with their ID. */
    void voice(Ws ws, Server.Request r) throws IOException {
        String channelId = r.query.getOrDefault("channel", "");
        String user;
        Map<Ws, String> room;
        synchronized (store) {
            user = store.userOfToken(r.query.get("token"));
            if (user == null) return;
            Map<String, Object> channel;
            try { channel = channelFor(channelId, user); }
            catch (Failure e) { return; }
            room = calls.computeIfAbsent(channelId, k -> new ConcurrentHashMap<>());
            if (room.size() >= 25) return;
            // Somebody starting a private call: leave a message so the other side notices
            if (room.isEmpty() && channel.get("guild_id") == null) {
                Map<String, Object> m = obj("id", store.newId(), "author_id", user,
                    "content", "\uD83D\uDCDE Dzwoni\u0119 do Ciebie \u2014 kliknij s\u0142uchawk\u0119, aby do\u0142\u0105czy\u0107");
                messages(channelId).add(m);
                broadcast(channel, "MESSAGE_CREATE", channelId, m,
                    "http://" + r.headers.getOrDefault("host", "localhost"));
            }
            room.put(ws, user);
        }
        participants(room);
        long id = Long.parseLong(user);
        try {
            for (Ws.Message msg; (msg = ws.read(4096)) != null; ) {
                if (msg.type != Ws.BINARY || msg.data.length == 0) continue;
                // Membership can not change during a call, so no further checks are needed
                byte[] out = new byte[msg.data.length + 8];
                for (int i = 0; i < 8; i++) out[i] = (byte) (id >>> (56 - 8 * i));
                System.arraycopy(msg.data, 0, out, 8, msg.data.length);
                for (Ws other : room.keySet()) {
                    if (other != ws) other.sendLossy(out);
                }
            }
        }
        finally {
            room.remove(ws);
            participants(room);
        }
    }

    private void participants(Map<Ws, String> room) {
        List<Object> users = new ArrayList<>();
        synchronized (store) {
            for (String id : new LinkedHashSet<>(room.values())) users.add(publicUser(id));
        }
        byte[] data = write(obj("users", users)).getBytes(StandardCharsets.UTF_8);
        for (Ws ws : room.keySet()) ws.send(Ws.TEXT, data);
    }
}
