package fi.gtrxac.discord;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.Vector;

import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;
import fi.gtrxac.discord.core.model.Guild;
import fi.gtrxac.discord.core.model.Role;
import fi.gtrxac.discord.core.model.User;

/** Members of a server channel (first 100) or of a group DM. */
public class MembersActivity extends Activity implements Live.Listener {
    private Account account;
    private long guildId;
    private long channelId;
    private LinearLayout column;
    private Vector roles;

    public void onCreate(Bundle state) {
        Theme.load(this);
        super.onCreate(state);
        setTitle("Cz\u0142onkowie");
        account = Accounts.getActive();
        if (account == null) {
            finish();
            return;
        }
        guildId = getIntent().getLongExtra("guildId", 0);
        channelId = getIntent().getLongExtra("channelId", 0);
        column = Ui.column(this);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);
        column.addView(Ui.section(this, "\u0141adowanie\u2026"));

        new Thread() {
            public void run() {
                try {
                    if (guildId == 0) loadGroup();
                    else subscribe();
                }
                catch (final Exception e) {
                    Log.w("Members", "Could not load members", e);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            message("Nie uda\u0142o si\u0119 wczyta\u0107 cz\u0142onk\u00f3w");
                        }
                    });
                }
            }
        }.start();
    }

    private void message(String text) {
        column.removeAllViews();
        column.addView(Ui.section(this, text));
    }

    private void loadGroup() throws DiscordException {
        JSONObject channel = (JSONObject) account.fetchJSON("/channels/" + channelId);
        final JSONArray recipients = channel.getArray("recipients");
        runOnUiThread(new Runnable() {
            public void run() {
                column.removeAllViews();
                column.addView(Ui.section(MembersActivity.this,
                    "Cz\u0142onkowie \u2014 " + (recipients.size() + 1)));
                for (int i = 0; i < recipients.size(); i++) {
                    User user = new User(recipients.getObject(i));
                    add(user, user.name, Social.status(user.id), Social.custom(user.id));
                }
                try {
                    add(account.getUserID(), account.username, null, "To Ty", null);
                }
                catch (DiscordException e) {
                    Log.w("Members", "Unknown own ID", e);
                }
            }
        });
    }

    /** Server member lists only come through the gateway. */
    private void subscribe() throws Exception {
        if (!account.gatewayActive()) {
            throw new IllegalStateException("Member list needs the gateway");
        }
        Guild guild = account.getGuild(guildId);
        roles = guild != null && guild.roles != null ? guild.roles :
            account.getGuildRoles(guildId);
        // An empty range first makes the server send the list again
        send(new JSONArray());
        JSONArray range = new JSONArray();
        range.add(0);
        range.add(99);
        JSONArray ranges = new JSONArray();
        ranges.add(range);
        send(ranges);
    }

    private void send(JSONArray ranges) {
        JSONObject channels = new JSONObject();
        channels.put(Long.toString(channelId), ranges);
        JSONObject guild = new JSONObject();
        guild.put("typing", true);
        guild.put("channels", channels);
        JSONObject subscriptions = new JSONObject();
        subscriptions.put(Long.toString(guildId), guild);
        JSONObject data = new JSONObject();
        data.put("subscriptions", subscriptions);
        JSONObject message = new JSONObject();
        message.put("op", 37);
        message.put("d", data);
        account.gateway.send(message);
    }

    public void onEvent(String type, final JSONObject data) {
        if (!Long.toString(guildId).equals(data.getString("guild_id", null))) return;
        runOnUiThread(new Runnable() {
            public void run() {
                JSONArray ops = data.getArray("ops", null);
                for (int i = 0; ops != null && i < ops.size(); i++) {
                    JSONObject op = ops.getObject(i);
                    if (!"SYNC".equals(op.getString("op", ""))) continue;
                    column.removeAllViews();
                    JSONArray items = op.getArray("items");
                    for (int j = 0; j < items.size(); j++) addItem(items.getObject(j));
                }
            }
        });
    }

    private void addItem(JSONObject item) {
        try {
            if (item.has("group")) {
                JSONObject group = item.getObject("group");
                String id = group.getString("id");
                String name = id.equals("online") ? "Dost\u0119pni" :
                    id.equals("offline") ? "Niedost\u0119pni" : id;
                for (int i = 0; roles != null && i < roles.size(); i++) {
                    Role role = (Role) roles.elementAt(i);
                    if (Long.toString(role.id).equals(id)) name = role.name;
                }
                column.addView(Ui.section(this, name + " \u2014 " + group.getInt("count", 0)));
                return;
            }
            JSONObject member = item.getObject("member");
            User user = new User(member.getObject("user"));
            String nick = member.getString("nick", null);
            JSONObject presence = member.getObject("presence", null);
            if (presence != null) Social.onPresence(presence);
            add(user, nick != null ? nick : user.name, Social.status(user.id),
                Social.custom(user.id));
            colorLast(member.getArray("roles", null));
        }
        catch (Exception e) {
            Log.w("Members", "Unreadable list item", e);
        }
    }

    /** Color the name just added like the highest colored role of the member. */
    private void colorLast(JSONArray memberRoles) {
        if (roles == null || memberRoles == null) return;
        for (Object item : Role.parseGuildMemberRoles(roles, memberRoles)) {
            Role role = (Role) item;
            if (role.color == 0) continue;
            LinearLayout row = (LinearLayout) column.getChildAt(column.getChildCount() - 1);
            // The row is the picture followed by the texts, name first
            android.widget.TextView name =
                (android.widget.TextView) ((LinearLayout) row.getChildAt(1)).getChildAt(0);
            name.setTextColor(0xff000000 | role.color);
            return;
        }
    }

    private void add(User user, String name, String status, String detail) {
        add(user.id, name, user.getAvatarUrl(account.getCdnUrl(), 64), detail, status);
    }

    private void add(final long id, String name, String avatar, String detail, String status) {
        LinearLayout row = Ui.person(this, avatar, name, detail, status);
        row.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(MembersActivity.this, ProfileActivity.class)
                    .putExtra("userId", id).putExtra("guildId", guildId));
            }
        });
        column.addView(row);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Live.members = this;
    }

    @Override
    protected void onPause() {
        Live.members = null;
        super.onPause();
    }
}
