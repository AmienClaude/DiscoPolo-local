package fi.gtrxac.discord.core.model;

import cc.nnproject.json.*;

/**
 * Created by Leap on 3.9.2026.
 */

public class ChannelThread extends Channel {
    public long parentID;
    public long ownerID;
    public boolean archived;
    public boolean locked;

    public ChannelThread(JSONObject data) {
        super(data);

        String parentIdStr = data.getString("parent_id");
        if (parentIdStr != null) {
            parentID = Long.parseLong(parentIdStr);
        }

        String ownerIdStr = data.getString("owner_id");
        if (ownerIdStr != null) {
            ownerID = Long.parseLong(ownerIdStr);
        }

        JSONObject threadMetadata = data.getObject("thread_metadata", null);
        if (threadMetadata != null) {
            archived = threadMetadata.getBoolean("archived", false);
            locked = threadMetadata.getBoolean("locked", false);
        }
    }

    public boolean isMessageable() {
        return true;
    }

    protected String getNamePrefix() {
        return "";
    }
}
