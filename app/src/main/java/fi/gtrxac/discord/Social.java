package fi.gtrxac.discord;

import java.util.Hashtable;
import java.util.Vector;

import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;

/** Data from the gateway for the friends list and the emoji and sticker picker. */
public class Social {
    public static class Expression {
        public String id;
        public String name;
        public long guildId;
        public boolean animated;
        public int format;  // stickers: 1 PNG, 2 APNG, 3 Lottie, 4 GIF
    }

    private static final Hashtable<String, String> status = new Hashtable<>();
    private static final Hashtable<String, String> custom = new Hashtable<>();
    private static final Hashtable<Long, Vector<Expression>> emojis = new Hashtable<>();
    private static final Hashtable<Long, Vector<Expression>> stickers = new Hashtable<>();
    public static volatile boolean nitro;

    public static String status(long userId) {
        String result = status.get(Long.toString(userId));
        return result != null ? result : "offline";
    }

    /** Custom status text, or null. */
    public static String custom(long userId) {
        return custom.get(Long.toString(userId));
    }

    public static Vector<Expression> emojis(long guildId) {
        return emojis.get(guildId);
    }

    public static Vector<Expression> stickers(long guildId) {
        return stickers.get(guildId);
    }

    public static void onReady(JSONObject data) {
        try {
            status.clear();
            custom.clear();
            emojis.clear();
            stickers.clear();
            JSONObject user = data.getObject("user", null);
            nitro = user != null && user.getInt("premium_type", 0) != 0;
            presences(data.getArray("presences", null));

            JSONArray guilds = data.getArray("guilds", null);
            for (int i = 0; guilds != null && i < guilds.size(); i++) {
                JSONObject guild = guilds.getObject(i);
                long id = Long.parseLong(guild.getString("id"));
                setEmojis(id, guild.getArray("emojis", null));
                setStickers(id, guild.getArray("stickers", null));
            }
        }
        catch (Exception e) {
            android.util.Log.w("Social", "Could not read READY", e);
        }
    }

    public static void setEmojis(long guildId, JSONArray list) {
        if (list != null) emojis.put(guildId, parse(guildId, list));
    }

    public static void setStickers(long guildId, JSONArray list) {
        if (list != null) stickers.put(guildId, parse(guildId, list));
    }

    private static Vector<Expression> parse(long guildId, JSONArray list) {
        Vector<Expression> result = new Vector<>();
        for (int i = 0; i < list.size(); i++) {
            JSONObject json = list.getObject(i);
            if (!json.getBoolean("available", true)) continue;
            Expression e = new Expression();
            e.id = json.getString("id");
            e.name = json.getString("name", "");
            e.guildId = guildId;
            e.animated = json.getBoolean("animated", false);
            e.format = json.getInt("format_type", 1);
            result.add(e);
        }
        return result;
    }

    /** READY_SUPPLEMENTAL has the presences of friends. */
    public static void onReadySupplemental(JSONObject data) {
        try {
            JSONObject merged = data.getObject("merged_presences", null);
            if (merged != null) presences(merged.getArray("friends", null));
        }
        catch (Exception e) {
            android.util.Log.w("Social", "Could not read presences", e);
        }
    }

    private static void presences(JSONArray list) {
        for (int i = 0; list != null && i < list.size(); i++) onPresence(list.getObject(i));
    }

    public static void onPresence(JSONObject presence) {
        try {
            String id = presence.getString("user_id", null);
            if (id == null) id = presence.getObject("user").getString("id");
            status.put(id, presence.getString("status", "offline"));
            JSONArray activities = presence.getArray("activities", null);
            if (activities == null) return;
            custom.remove(id);
            for (int i = 0; i < activities.size(); i++) {
                JSONObject activity = activities.getObject(i);
                if (activity.getInt("type", 0) != 4) continue;
                JSONObject emoji = activity.getObject("emoji", null);
                String text = activity.getString("state", "");
                if (emoji != null && emoji.getString("id", null) == null) {
                    text = emoji.getString("name", "") + " " + text;
                }
                if (text.trim().length() > 0) custom.put(id, text.trim());
            }
        }
        catch (Exception e) {
            android.util.Log.d("Social", "Unknown presence format");
        }
    }
}
