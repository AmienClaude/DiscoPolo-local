package fi.gtrxac.discord;

import android.content.Context;
import android.util.Log;

import java.util.Vector;

import cc.nnproject.json.JSONObject;
import fi.gtrxac.discord.core.model.Channel;
import fi.gtrxac.discord.core.model.ChannelCategory;
import fi.gtrxac.discord.core.model.Guild;
import fi.gtrxac.discord.core.model.GuildMember;

/** Loads the channels of a server. Blocks, call from a background thread. */
class ChannelLoader {
    static Vector load(Context context, Account account, long guildId, boolean refresh)
        throws DiscordException {
        // Subscribe to typing events for this server
        try {
            if (account.gatewayActive() && account.subscribedGuilds.indexOf(guildId) == -1) {
                JSONObject subGuild = new JSONObject();
                subGuild.put("typing", true);
                JSONObject subList = new JSONObject();
                subList.put(Long.toString(guildId), subGuild);
                JSONObject subData = new JSONObject();
                subData.put("subscriptions", subList);
                JSONObject subMsg = new JSONObject();
                subMsg.put("op", 37);
                subMsg.put("d", subData);
                account.gateway.send(subMsg);
                account.subscribedGuilds.addElement(guildId);
            }
        }
        catch (Exception e) {
            Log.w("ChannelLoader", "Could not subscribe to " + guildId, e);
        }

        Vector categories = account.channelCache.get(guildId);
        if (categories == null || refresh) {
            categories = account.getGuildChannels(guildId);
            account.channelCache.set(guildId, categories);
            Settings.save(context);
        }

        try {
            Guild guild = account.getGuild(guildId);
            GuildMember member = null;
            for (int i = 0; guild != null && i < categories.size(); i++) {
                Vector children = ((ChannelCategory) categories.elementAt(i)).children;
                for (int j = 0; j < children.size(); j++) {
                    Channel channel = (Channel) children.elementAt(j);
                    if (channel.myPermissions != -1) continue;
                    if (member == null) member = account.getMyGuildMember(guild);
                    channel.myPermissions = channel.computePermissions(guildId, member);
                }
            }
        }
        catch (Exception e) {
            Log.w("ChannelLoader", "Failed to compute permissions for " + guildId, e);
        }
        return categories;
    }
}
