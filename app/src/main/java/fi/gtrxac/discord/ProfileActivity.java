package fi.gtrxac.discord;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.bumptech.glide.Glide;

import java.text.DateFormat;
import java.util.Date;
import java.util.Vector;

import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;
import fi.gtrxac.discord.core.model.Guild;
import fi.gtrxac.discord.core.model.Role;
import fi.gtrxac.discord.core.model.User;
import fi.gtrxac.discord.voice.CallActivity;

/** Profile of a user: banner, avatar, bio and the date of joining. */
public class ProfileActivity extends Activity {
    private Account account;
    private Vector roles;  // roles of this user on the server, highest first

    public void onCreate(Bundle state) {
        Theme.load(this);
        super.onCreate(state);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        account = Accounts.getActive();
        final long userId = getIntent().getLongExtra("userId", 0);
        if (account == null || userId == 0) {
            finish();
            return;
        }
        final long guildId = getIntent().getLongExtra("guildId", 0);
        TextView loading = Ui.label(this, "\u0141adowanie\u2026", 16, Ui.muted());
        loading.setPadding(32, 32, 32, 32);
        setContentView(loading);

        new Thread() {
            public void run() {
                try {
                    final JSONObject profile =
                        (JSONObject) account.fetchJSON("/users/" + userId + "/profile");
                    if (guildId != 0) loadRoles(guildId, userId);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (!isFinishing()) fill(profile);
                        }
                    });
                }
                catch (final DiscordException e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (!isFinishing()) e.show(ProfileActivity.this);
                        }
                    });
                }
            }
        }.start();
    }

    /** A failure here only hides the roles, the rest of the profile is still shown. */
    private void loadRoles(long guildId, long userId) {
        try {
            Guild guild = account.getGuild(guildId);
            Vector all = guild != null && guild.roles != null ? guild.roles :
                account.getGuildRoles(guildId);
            JSONObject member = (JSONObject) account.fetchJSON(
                "/guilds/" + guildId + "/members/" + userId);
            roles = Role.parseGuildMemberRoles(all, member.getArray("roles"));
        }
        catch (Exception e) {
            android.util.Log.w("Profile", "Could not load roles", e);
        }
    }

    private void addRoles(LinearLayout column) {
        if (roles == null || roles.size() == 0) return;
        column.addView(Ui.section(this, "Role \u2014 " + roles.size()));
        for (int i = 0; i < roles.size(); i++) {
            Role role = (Role) roles.elementAt(i);
            int color = role.color != 0 ? 0xff000000 | role.color : Ui.muted();
            TextView chip = Ui.label(this, "\u25CF " + role.name, 14, Ui.text());
            android.text.SpannableString text =
                new android.text.SpannableString("\u25CF " + role.name);
            text.setSpan(new android.text.style.ForegroundColorSpan(color), 0, 1, 0);
            chip.setText(text);
            chip.setBackgroundDrawable(Ui.round(Ui.card(), dp(8)));
            chip.setPadding(dp(10), dp(6), dp(10), dp(6));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.setMargins(dp(16), 0, dp(16), dp(6));
            column.addView(chip, p);
        }
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }

    private void fill(JSONObject profile) {
        JSONObject data = profile.getObject("user");
        final User user = new User(data);
        JSONObject extra = profile.getObject("user_profile", new JSONObject());

        LinearLayout column = Ui.column(this);
        JSONArray colors = extra.getArray("theme_colors", null);
        int accent = 0xff000000 | data.getInt("accent_color", 0x5865f2);
        int main = colors != null && colors.size() > 0 ? 0xff000000 | colors.getInt(0) : accent;
        if (colors != null && colors.size() > 1) {
            // Darkened so that white text stays readable
            column.setBackgroundDrawable(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{darken(main), darken(0xff000000 | colors.getInt(1))}));
        }

        FrameLayout top = new FrameLayout(this);
        ImageView banner = new ImageView(this);
        banner.setScaleType(ImageView.ScaleType.CENTER_CROP);
        banner.setBackgroundColor(main);
        String hash = data.getString("banner", null);
        if (hash != null) {
            Glide.with(this).load(account.getCdnUrl() + "/banners/" + user.id + "/" + hash +
                ".png?size=480").into(banner);
        }
        top.addView(banner, new FrameLayout.LayoutParams(-1, dp(120)));
        ImageView avatar = new ImageView(this);
        Ui.avatar(this, avatar, user.getAvatarUrl(account.getCdnUrl(), 128));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(88), dp(88));
        p.topMargin = dp(76);
        p.leftMargin = dp(16);
        top.addView(avatar, p);
        column.addView(top);

        TextView name = Ui.label(this, user.name, 22, Ui.text());
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setPadding(dp(16), dp(10), dp(16), 0);
        column.addView(name);
        String pronouns = extra.getString("pronouns", "");
        TextView handle = Ui.label(this, user.username +
            (pronouns.length() > 0 ? " \u00b7 " + pronouns : ""), 14, Ui.muted());
        handle.setPadding(dp(16), 0, dp(16), dp(8));
        column.addView(handle);

        long self = 0;
        try {
            self = account.getUserID();
        }
        catch (DiscordException e) {
            android.util.Log.w("Profile", "Unknown own ID", e);
        }
        if (user.id != self) {
            LinearLayout buttons = Ui.row(this);
            buttons.setPadding(dp(12), 0, dp(12), 0);
            LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -2, 1);
            half.setMargins(dp(4), 0, dp(4), 0);
            buttons.addView(Ui.button(this, "Wiadomo\u015b\u0107", Ui.BLURPLE,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        openDm(ProfileActivity.this, account, user, false);
                    }
                }), half);
            buttons.addView(Ui.button(this, "Zadzwo\u0144", 0xff4e5058,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        openDm(ProfileActivity.this, account, user, true);
                    }
                }), half);
            column.addView(buttons);
        }

        if (user.id == self) {
            column.addView(Ui.button(this, "Edytuj profil", Ui.BLURPLE,
                new View.OnClickListener() {
                    public void onClick(View v) {
                        startActivity(new Intent(ProfileActivity.this, EditProfileActivity.class));
                        finish();
                    }
                }));
        }
        if (Social.custom(user.id) != null) box(column, "Status", Social.custom(user.id));

        String bio = extra.getString("bio", "");
        if (bio.length() == 0) bio = data.getString("bio", "");
        if (bio.length() > 0) box(column, "Bio", bio);
        addRoles(column);
        // The ID of an account tells when it was created
        box(column, "Cz\u0142onek od", DateFormat.getDateInstance()
            .format(new Date((user.id >> 22) + DiscordUtil.DISCORD_EPOCH)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(column);
        setContentView(scroll);
    }

    private static int darken(int color) {
        return 0xff000000 | ((color >> 1) & 0x7f7f7f);
    }

    private void box(LinearLayout parent, String heading, String value) {
        parent.addView(Ui.section(this, heading));
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextColor(Ui.text());
        text.setBackgroundDrawable(Ui.round(Ui.card(), dp(8)));
        text.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(16), 0, dp(16), 0);
        parent.addView(text, p);
    }

    /** Open the DM with a user, creating it if needed, and optionally call. */
    static void openDm(final Activity from, final Account account, final User user,
        final boolean call) {
        new Thread() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("recipient_id", Long.toString(user.id));
                    JSONObject channel =
                        (JSONObject) account.postJSON("/users/@me/channels", body);
                    final long id = Long.parseLong(channel.getString("id"));
                    from.runOnUiThread(new Runnable() {
                        public void run() {
                            if (from.isFinishing()) return;
                            Intent intent = new Intent(from,
                                call ? CallActivity.class : ChatActivity.class);
                            intent.putExtra("channelId", id);
                            intent.putExtra("channelName", user.name);
                            if (call) intent.putExtra("join", true).putExtra("ring", true);
                            from.startActivity(intent);
                        }
                    });
                }
                catch (final DiscordException e) {
                    from.runOnUiThread(new Runnable() {
                        public void run() {
                            if (!from.isFinishing()) e.show(from);
                        }
                    });
                }
            }
        }.start();
    }
}
