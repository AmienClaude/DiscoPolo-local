package fi.gtrxac.discord.core.model;

import cc.nnproject.json.JSONObject;

public class Reaction {
    public String name;
    public String id;  // null for Unicode emoji
    public int count;
    public boolean me;

    public Reaction(JSONObject emoji) {
        name = emoji.getString("name", "?");
        id = emoji.getString("id", null);
    }

    /** The form in which the API wants the emoji. */
    public String key() {
        return id == null ? name : name + ":" + id;
    }
}
