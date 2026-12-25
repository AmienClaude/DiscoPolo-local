package fi.gtrxac.discord.core.model;

import java.util.Vector;

import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;

/**
 * Created by gtrx on 30.8.2026.
 */

public class Guild {
    public long id;
    public String name;
    public Vector channels;
    public Vector roles;
    public long permissions;
    public String iconHash;

    public Guild(JSONObject data) {
        id = Long.parseLong(data.getString("id"));

        if (data.has("name")) {
            name = data.getString("name");
        }
        else if (data.has("properties")) {
            name = data.getObject("properties").getString("name");
        }
        else {
            name = "(unknown)";
        }

        if (data.has("channels")) {
            channels = Channel.parseChannels(data.getArray("channels"));
        }

        if (data.has("roles")) {
            roles = Role.parseRoles(data.getArray("roles"));
        }

        if (data.has("permissions")) {
            permissions = Long.parseLong(data.getString("permissions", "0"));
        }

        iconHash = data.getString("icon", null);
    }

    public Guild(JSONArray saveData) {
        id = saveData.getLong(0);
        name = saveData.getString(1);
        iconHash = saveData.getString(2, null);
        permissions = saveData.getLong(3, 0);
    }

    public String getIconUrl(String cdnUrl, int size) {
        if (iconHash == null || cdnUrl == null) return null;

        return cdnUrl + "/icons/" + id + "/" + iconHash + ".png?size=" + size;
    }

    /**
     * Base permissions for a member: guild-level permissions (from
     * /users/@me/guilds) when available, otherwise computed from @everyone
     * and the member's roles.
     */
    public long getBasePermissions(Vector memberRoles) {
        if (permissions != 0) return permissions;

        long perms = 0;
        if (roles != null) {
            for (int i = 0; i < roles.size(); i++) {
                Role role = (Role) roles.elementAt(i);
                if (role.id == id) {
                    perms = role.permissions;
                    break;
                }
            }
        }

        if (memberRoles != null) {
            for (int i = 0; i < memberRoles.size(); i++) {
                Role role = (Role) memberRoles.elementAt(i);
                if (role == null) continue;
                perms |= role.permissions;
            }
        }

        return perms;
    }

    public JSONArray toJSON() {
        JSONArray result = new JSONArray();
        result.add(id);
        result.add(name);
        result.add(iconHash);
        result.add(permissions);
        return result;
    }
}
