package fi.gtrxac.discord;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Vector;

import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;
import fi.gtrxac.discord.core.model.Channel;
import fi.gtrxac.discord.core.model.ChannelCategory;
import fi.gtrxac.discord.core.model.DMChannel;
import fi.gtrxac.discord.core.model.Guild;
import fi.gtrxac.discord.core.model.Message;
import fi.gtrxac.discord.core.model.User;

/**
 * Main screen in the style of the old Discord app: server rail and channels, with a bottom bar
 * for friends, search, mentions and the user's own page.
 */
public class MainActivity extends Activity implements GatewayListener {
    private static final String TAG = "MainActivity";
    private static final int HOME = 0, FRIENDS = 1, SEARCH = 2, MENTIONS = 3, YOU = 4;
    private static final int[] ICONS = {R.drawable.nav_home, R.drawable.nav_friends,
        R.drawable.nav_search, R.drawable.nav_mentions, R.drawable.nav_you};

    private Account account;
    private int tab = HOME;
    private long guildId;  // 0 = direct messages
    private FrameLayout content;
    private TextView title;
    private ProgressBar progress;
    private final ImageView[] navigation = new ImageView[ICONS.length];

    private Vector<Guild> guilds = new Vector<>();
    private Vector<DMChannel> dms = new Vector<>();
    private ListView rail;
    private ListView list;
    private final Vector<Item> items = new Vector<>();
    private JSONArray relationships;
    private int friendFilter;

    /** One row of the channel list, DM list or search results. */
    private static class Item {
        String header;
        Channel channel;
        DMChannel dm;
        Guild guild;
        long guildId;
    }

    public void onCreate(Bundle state) {
        Settings.load(this);
        Theme.load(this);
        super.onCreate(state);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        account = Accounts.getActive();
        if (account == null) {
            goToLoginScreen();
            return;
        }
        if (!account.gatewayActive()) account.startGateway();
        if (state != null) {
            tab = state.getInt("tab");
            guildId = state.getLong("guild");
        }

        LinearLayout root = Ui.column(this);

        LinearLayout header = Ui.row(this);
        header.setBackgroundColor(Settings.lightTheme ? 0xffffffff : 0xff000000);
        title = Ui.label(this, "", 18, Ui.text());
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setPadding(dp(16), dp(14), dp(8), dp(14));
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        progress.setVisibility(View.GONE);
        header.addView(progress);
        TextView more = Ui.label(this, "\u22ee", 22, Ui.text());
        more.setPadding(dp(18), dp(10), dp(18), dp(10));
        more.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                showMenu();
            }
        });
        header.addView(more);
        root.addView(header);

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bar = Ui.row(this);
        bar.setBackgroundColor(Ui.bar());
        for (int i = 0; i < ICONS.length; i++) {
            final int target = i;
            navigation[i] = new ImageView(this);
            navigation[i].setImageResource(ICONS[i]);
            navigation[i].setPadding(0, dp(13), 0, dp(13));
            if (Settings.lightTheme) navigation[i].setColorFilter(0xff313338);
            navigation[i].setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    show(target);
                }
            });
            bar.addView(navigation[i], new LinearLayout.LayoutParams(0, dp(52), 1));
        }
        root.addView(bar);
        setContentView(root);

        show(tab);
        loadServers(false);
        openNotificationChannel(getIntent());
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", tab);
        state.putLong("guild", guildId);
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }

    private void show(int target) {
        tab = target;
        for (int i = 0; i < navigation.length; i++) {
            navigation[i].setAlpha(i == tab ? 255 : 110);
        }
        content.removeAllViews();
        rail = list = null;
        items.clear();

        if (tab == HOME) showHome();
        else if (tab == FRIENDS) showFriends();
        else if (tab == SEARCH) showSearch();
        else if (tab == MENTIONS) showMentions();
        else showYou();
    }

    // Home: server rail and channels

    private void showHome() {
        LinearLayout row = new LinearLayout(this);

        rail = new ListView(this);
        rail.setDivider(null);
        rail.setVerticalScrollBarEnabled(false);
        rail.setBackgroundColor(Ui.rail());
        rail.setAdapter(new RailAdapter());
        rail.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                guildId = position == 0 ? 0 : guilds.elementAt(position - 1).id;
                ((BaseAdapter) rail.getAdapter()).notifyDataSetChanged();
                showChannels(false);
            }
        });
        row.addView(rail, new LinearLayout.LayoutParams(dp(68), -1));

        list = itemList();
        row.addView(list, new LinearLayout.LayoutParams(0, -1, 1));
        content.addView(row);
        showChannels(false);
    }

    private ListView itemList() {
        ListView view = new ListView(this);
        view.setDivider(null);
        view.setAdapter(new ItemAdapter());
        view.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View row, int position, long id) {
                open(items.elementAt(position));
            }
        });
        view.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            public boolean onItemLongClick(AdapterView<?> parent, View row, int position, long id) {
                DMChannel dm = items.elementAt(position).dm;
                if (dm == null || dm.isGroup) return false;
                openProfile(dm.iconID);
                return true;
            }
        });
        return view;
    }

    private void open(Item item) {
        if (item.header != null) return;

        if (item.guild != null) {
            guildId = item.guild.id;
            show(HOME);
            return;
        }
        Channel channel = item.dm != null ? item.dm : item.channel;
        if (!channel.isMessageable()) {
            toast("Ten typ kana\u0142u nie jest jeszcze obs\u0142ugiwany");
            return;
        }
        if (item.dm != null) account.unreadManager.markRead(item.dm);
        else account.unreadManager.markRead(channel);
        Settings.save(this);
        openChat(item.guildId, channel.id, channel.getNameForTitle());
    }

    private void openChat(long guild, long channel, String name) {
        Intent intent = new Intent(this, ChatActivity.class);
        intent.putExtra("guildId", guild);
        intent.putExtra("channelId", channel);
        intent.putExtra("channelName", name);
        startActivity(intent);
    }

    private void openProfile(long userId) {
        startActivity(new Intent(this, ProfileActivity.class).putExtra("userId", userId));
    }

    private void showChannels(final boolean refresh) {
        if (tab != HOME) return;
        items.clear();
        refreshList();

        if (guildId == 0) {
            title.setText("Prywatne wiadomo\u015bci");
            for (int i = 0; i < dms.size(); i++) {
                Item item = new Item();
                item.dm = dms.elementAt(i);
                items.add(item);
            }
            refreshList();
            return;
        }

        try {
            Guild guild = account.getGuild(guildId);
            title.setText(guild != null ? guild.name : "");
        }
        catch (DiscordException e) {
            Log.w(TAG, "No guild " + guildId, e);
        }

        final long wanted = guildId;
        progress.setVisibility(View.VISIBLE);
        new Thread() {
            public void run() {
                try {
                    final Vector categories =
                        ChannelLoader.load(MainActivity.this, account, wanted, refresh);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (tab != HOME || guildId != wanted) return;
                            progress.setVisibility(View.GONE);
                            items.clear();
                            addChannels(categories, wanted, null);
                            refreshList();
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    /** Add viewable channels, all of them or those matching a search. */
    private void addChannels(Vector categories, long guild, String query) {
        for (int i = 0; i < categories.size(); i++) {
            ChannelCategory category = (ChannelCategory) categories.elementAt(i);
            boolean headed = query != null || category.name == null;

            for (int j = 0; j < category.children.size(); j++) {
                Channel channel = (Channel) category.children.elementAt(j);
                if (!channel.canView()) continue;
                if (query != null && !matches(channel.getNameForList(), query)) continue;

                if (!headed) {
                    Item header = new Item();
                    header.header = category.name;
                    items.add(header);
                    headed = true;
                }
                Item item = new Item();
                item.channel = channel;
                item.guildId = guild;
                items.add(item);
            }
        }
    }

    private void refreshList() {
        if (list != null) ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
    }

    private class RailAdapter extends BaseAdapter {
        public int getCount() {
            return guilds.size() + 1;
        }

        public Object getItem(int position) {
            return null;
        }

        public long getItemId(int position) {
            return position;
        }

        public View getView(int position, View old, ViewGroup parent) {
            Guild guild = position == 0 ? null : guilds.elementAt(position - 1);
            boolean selected = guild == null ? guildId == 0 : guildId == guild.id;

            FrameLayout cell = new FrameLayout(MainActivity.this);
            cell.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(58)));
            FrameLayout icon = new FrameLayout(MainActivity.this);
            cell.addView(icon, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));

            int mentions = 0;
            boolean unread = false;
            if (guild == null) {
                ImageView home = new ImageView(MainActivity.this);
                home.setImageResource(R.drawable.nav_home);
                home.setPadding(dp(12), dp(12), dp(12), dp(12));
                home.setBackgroundDrawable(
                    Ui.round(selected ? Ui.BLURPLE : 0xff313338, dp(selected ? 16 : 24)));
                icon.addView(home);
                for (int i = 0; i < dms.size(); i++) {
                    mentions += account.unreadManager.getMentionCount(dms.elementAt(i).id);
                }
            }
            else {
                String url = guild.getIconUrl(account.getCdnUrl(),
                    Settings.clientConfig.getGuildIconDownloadSize());
                if (url == null) {
                    String initial = guild.name.length() == 0 ? "" :
                        guild.name.substring(0, guild.name.offsetByCodePoints(0, 1));
                    TextView letter = Ui.label(MainActivity.this, initial, 18, 0xffffffff);
                    letter.setGravity(Gravity.CENTER);
                    letter.setBackgroundDrawable(
                        Ui.round(selected ? Ui.BLURPLE : 0xff313338, dp(selected ? 16 : 24)));
                    icon.addView(letter, -1, -1);
                }
                else {
                    ImageView image = new ImageView(MainActivity.this);
                    Ui.avatar(MainActivity.this, image, url);
                    icon.addView(image, -1, -1);
                }
                mentions = account.unreadManager.getMentionCount(guild);
                unread = account.unreadManager.hasUnreads(guild);
            }

            // White marker on the left edge: tall when selected, a dot when unread
            if (selected || unread) {
                View pill = new View(MainActivity.this);
                pill.setBackgroundDrawable(Ui.round(Ui.text(), dp(4)));
                FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(8),
                    dp(selected ? 40 : 8), Gravity.LEFT | Gravity.CENTER_VERTICAL);
                p.leftMargin = -dp(4);
                cell.addView(pill, p);
            }
            if (mentions > 0) {
                TextView badge = badge(mentions);
                FrameLayout.LayoutParams p =
                    new FrameLayout.LayoutParams(-2, dp(18), Gravity.RIGHT | Gravity.BOTTOM);
                p.rightMargin = dp(6);
                p.bottomMargin = dp(4);
                cell.addView(badge, p);
            }
            return cell;
        }
    }

    private TextView badge(int count) {
        TextView view = Ui.label(this, Integer.toString(count), 11, 0xffffffff);
        view.setGravity(Gravity.CENTER);
        view.setMinWidth(dp(18));
        view.setMinHeight(dp(18));
        view.setPadding(dp(5), 0, dp(5), 0);
        view.setBackgroundDrawable(Ui.round(Ui.RED, dp(9)));
        return view;
    }

    private class ItemAdapter extends BaseAdapter {
        public int getCount() {
            return items.size();
        }

        public Object getItem(int position) {
            return items.elementAt(position);
        }

        public long getItemId(int position) {
            return position;
        }

        public boolean areAllItemsEnabled() {
            return false;
        }

        public boolean isEnabled(int position) {
            return items.elementAt(position).header == null;
        }

        public View getView(int position, View old, ViewGroup parent) {
            Item item = items.elementAt(position);
            if (item.header != null) return Ui.section(MainActivity.this, item.header);

            LinearLayout row;
            int mentions = 0;
            boolean unread = false;
            if (item.dm != null) {
                row = Ui.person(MainActivity.this, item.dm.getIconUrl(account.getCdnUrl(),
                        Settings.clientConfig.getDmIconDownloadSize()), item.dm.getNameForList(),
                    item.dm.isGroup ? null : Social.custom(item.dm.iconID),
                    item.dm.isGroup ? null : Social.status(item.dm.iconID));
                mentions = account.unreadManager.getMentionCount(item.dm.id);
                unread = account.unreadManager.hasUnreads(item.dm);
            }
            else {
                row = Ui.row(MainActivity.this);
                row.setPadding(dp(14), dp(10), dp(8), dp(10));
                String name = item.guild != null ? item.guild.name : item.channel.getNameForList();
                if (item.channel != null) {
                    mentions = account.unreadManager.getMentionCount(item.channel.id);
                    unread = account.unreadManager.hasUnreads(item.channel);
                }
                TextView text = Ui.label(MainActivity.this, name, 16,
                    unread ? Ui.text() : Ui.muted());
                if (unread) text.setTypeface(null, android.graphics.Typeface.BOLD);
                row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            }
            if (mentions > 0) row.addView(badge(mentions));
            return row;
        }
    }

    // Friends

    private void showFriends() {
        title.setText("Znajomi");
        LinearLayout column = Ui.column(this);
        LinearLayout filters = Ui.row(this);
        String[] names = {"Dost\u0119pni", "Wszyscy", "Oczekuj\u0105ce"};
        for (int i = 0; i < names.length; i++) {
            final int filter = i;
            TextView button = Ui.button(this, names[i],
                i == friendFilter ? Ui.BLURPLE : 0xff4e5058, new View.OnClickListener() {
                    public void onClick(View v) {
                        friendFilter = filter;
                        show(FRIENDS);
                    }
                });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
            p.setMargins(dp(4), dp(8), dp(4), dp(4));
            filters.addView(button, p);
        }
        column.addView(filters);

        LinearLayout people = Ui.column(this);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(people);
        column.addView(scroll);
        content.addView(column);

        if (relationships == null) loadFriends();
        else fillFriends(people);
    }

    private void loadFriends() {
        progress.setVisibility(View.VISIBLE);
        new Thread() {
            public void run() {
                try {
                    final JSONArray result =
                        (JSONArray) account.fetchJSON("/users/@me/relationships");
                    runOnUiThread(new Runnable() {
                        public void run() {
                            progress.setVisibility(View.GONE);
                            relationships = result;
                            if (tab == FRIENDS) show(FRIENDS);
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    private void fillFriends(LinearLayout people) {
        int shown = 0;
        for (int i = 0; i < relationships.size(); i++) {
            JSONObject relation = relationships.getObject(i);
            // 1 = friend, 3 = incoming request, 4 = outgoing request
            int type = relation.getInt("type", 0);
            if (friendFilter == 2 ? type != 3 && type != 4 : type != 1) continue;

            final User user = new User(relation.getObject("user"));
            String status = Social.status(user.id);
            if (friendFilter == 0 && status.equals("offline")) continue;
            shown++;

            String detail = type == 1 && Social.custom(user.id) != null ? Social.custom(user.id) :
                type == 3 ? "Przychodz\u0105ce zaproszenie" :
                type == 4 ? "Wychodz\u0105ce zaproszenie" :
                status.equals("online") ? "Dost\u0119pny" :
                status.equals("idle") ? "Zaraz wracam" :
                status.equals("dnd") ? "Nie przeszkadza\u0107" : "Niedost\u0119pny";
            LinearLayout row = Ui.person(this,
                user.getAvatarUrl(account.getCdnUrl(), 64), user.name, detail,
                type == 1 ? status : null);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    openProfile(user.id);
                }
            });

            if (type == 3) {
                row.addView(action("\u2713", Ui.GREEN, new View.OnClickListener() {
                    public void onClick(View v) {
                        relationship("PUT", user.id);
                    }
                }));
            }
            if (type == 1) {
                row.addView(action("\u2706", 0, new View.OnClickListener() {
                    public void onClick(View v) {
                        ProfileActivity.openDm(MainActivity.this, account, user, true);
                    }
                }));
                row.addView(action("\u2709", 0, new View.OnClickListener() {
                    public void onClick(View v) {
                        ProfileActivity.openDm(MainActivity.this, account, user, false);
                    }
                }));
            }
            else {
                row.addView(action("\u2715", Ui.RED, new View.OnClickListener() {
                    public void onClick(View v) {
                        confirm("Usun\u0105\u0107 zaproszenie (" + user.name + ")?",
                            new Runnable() {
                                public void run() {
                                    relationship("DELETE", user.id);
                                }
                            });
                    }
                }));
            }
            people.addView(row);
        }
        if (shown == 0) people.addView(Ui.section(this, "Nikogo tu nie ma"));
    }

    private TextView action(String symbol, int color, View.OnClickListener listener) {
        TextView view = Ui.label(this, symbol, 20, color != 0 ? color : Ui.text());
        view.setPadding(dp(10), dp(6), dp(10), dp(6));
        view.setOnClickListener(listener);
        return view;
    }

    private void relationship(final String method, final long userId) {
        new Thread() {
            public void run() {
                try {
                    account.request(method, "/users/@me/relationships/" + userId,
                        method.equals("PUT") ? new JSONObject() : null);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            relationships = null;
                            if (tab == FRIENDS) show(FRIENDS);
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    // Search

    private void showSearch() {
        title.setText("Szukaj");
        LinearLayout column = Ui.column(this);
        EditText input = new EditText(this);
        input.setHint("Gdzie chcesz si\u0119 dzisiaj wybra\u0107?");
        input.setSingleLine(true);
        column.addView(input);
        list = itemList();
        column.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(column);

        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            public void afterTextChanged(Editable s) {
                search(s.toString().trim().toLowerCase());
            }
        });
        search("");
    }

    private static boolean matches(String name, String query) {
        return name != null && name.toLowerCase().indexOf(query) != -1;
    }

    private void search(String query) {
        items.clear();
        for (int i = 0; i < dms.size(); i++) {
            if (!matches(dms.elementAt(i).getNameForList(), query)) continue;
            Item item = new Item();
            item.dm = dms.elementAt(i);
            items.add(item);
        }
        for (int i = 0; query.length() > 0 && i < guilds.size(); i++) {
            Guild guild = guilds.elementAt(i);
            if (matches(guild.name, query)) {
                Item item = new Item();
                item.guild = guild;
                items.add(item);
            }
            // Channels of servers which have been opened before
            Vector categories = account.channelCache.get(guild.id);
            if (categories != null) addChannels(categories, guild.id, query);
        }
        refreshList();
    }

    // Mentions

    private void showMentions() {
        title.setText("Ostatnie wzmianki");
        progress.setVisibility(View.VISIBLE);
        new Thread() {
            public void run() {
                try {
                    final Vector inbox = account.getInbox(false);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            progress.setVisibility(View.GONE);
                            if (tab == MENTIONS) fillMentions(inbox);
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    private void fillMentions(final Vector inbox) {
        content.removeAllViews();
        if (inbox.size() == 0) {
            content.addView(Ui.section(this, getString(R.string.inbox_empty)));
            return;
        }
        for (int i = 0; i < inbox.size(); i++) ((Message) inbox.elementAt(i)).showAuthor = true;

        ListView view = new ListView(this);
        view.setDivider(null);
        view.setAdapter(new MessageListAdapter(this, inbox, account, 0, null, false));
        view.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View row, int position, long id) {
                Message message = (Message) inbox.elementAt(position);
                Channel channel = account.channelCache.getChannelByID(0, message.channelId);
                if (channel == null) {
                    toast("Najpierw otw\u00f3rz ten serwer");
                    return;
                }
                startActivity(new Intent(MainActivity.this, ChatActivity.class)
                    .putExtra("guildId", account.channelCache.getGuildIDByChannel(channel))
                    .putExtra("channelId", channel.id)
                    .putExtra("channelName", channel.getNameForTitle())
                    .putExtra("messageId", message.id));
            }
        });
        content.addView(view);
    }

    // User page

    private void showYou() {
        title.setText("Ustawienia u\u017cytkownika");
        LinearLayout column = Ui.column(this);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        content.addView(scroll);

        String name = account.username;
        LinearLayout card = Ui.person(this, null, name != null ? name : "", "M\u00f3j profil", null);
        card.setBackgroundColor(Ui.card());
        card.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    openProfile(account.getUserID());
                }
                catch (DiscordException e) {
                    e.show(MainActivity.this);
                }
            }
        });
        column.addView(card);

        column.addView(Ui.section(this, "Ustawienia u\u017cytkownika"));
        entry(column, "Ustaw status", new Runnable() {
            public void run() {
                chooseStatus();
            }
        });
        entry(column, "Ustaw w\u0142asny status", new Runnable() {
            public void run() {
                chooseCustomStatus();
            }
        });
        entry(column, "Edytuj profil", new Runnable() {
            public void run() {
                startActivity(new Intent(MainActivity.this, EditProfileActivity.class));
            }
        });
        entry(column, "Moje konto", new Runnable() {
            public void run() {
                showAccount();
            }
        });
        entry(column, "Prze\u0142\u0105cz konto", new Runnable() {
            public void run() {
                startActivity(new Intent(MainActivity.this, AccountListActivity.class));
                finish();
            }
        });
        column.addView(Ui.section(this, "Ustawienia aplikacji"));
        entry(column, getString(R.string.settings), new Runnable() {
            public void run() {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        entry(column, getString(R.string.logout), new Runnable() {
            public void run() {
                confirm(getString(R.string.logout) + "?", new Runnable() {
                    public void run() {
                        goToLoginScreen();
                    }
                });
            }
        });
    }

    private void entry(LinearLayout parent, String name, final Runnable action) {
        TextView view = Ui.label(this, name, 16, Ui.text());
        view.setPadding(dp(16), dp(15), dp(16), dp(15));
        view.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                action.run();
            }
        });
        parent.addView(view);
    }

    private void chooseStatus() {
        final String[] values = {"online", "idle", "dnd", "invisible"};
        String[] names = {"Dost\u0119pny", "Zaraz wracam", "Nie przeszkadza\u0107", "Niewidoczny"};
        new AlertDialog.Builder(this).setItems(names, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface dialog, final int which) {
                new Thread() {
                    public void run() {
                        try {
                            JSONObject body = new JSONObject();
                            body.put("status", values[which]);
                            account.request("PATCH", "/users/@me/settings", body);
                        }
                        catch (DiscordException e) {
                            fail(e);
                        }
                    }
                }.start();
            }
        }).show();
    }

    private void chooseCustomStatus() {
        final EditText input = new EditText(this);
        input.setHint("Co u Ciebie?");
        input.setSingleLine(true);
        new AlertDialog.Builder(this).setTitle("W\u0142asny status").setView(input)
            .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) {
                    customStatus(input.getText().toString().trim());
                }
            })
            .setNeutralButton("Wyczy\u015b\u0107", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) {
                    customStatus("");
                }
            }).show();
    }

    private void customStatus(final String text) {
        new Thread() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    if (text.length() == 0) {
                        body.put("custom_status", (String) null);
                    }
                    else {
                        JSONObject status = new JSONObject();
                        status.put("text", text);
                        body.put("custom_status", status);
                    }
                    account.request("PATCH", "/users/@me/settings", body);
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    private void showAccount() {
        progress.setVisibility(View.VISIBLE);
        new Thread() {
            public void run() {
                try {
                    final JSONObject me = (JSONObject) account.fetchJSON("/users/@me");
                    runOnUiThread(new Runnable() {
                        public void run() {
                            progress.setVisibility(View.GONE);
                            if (isFinishing()) return;
                            new AlertDialog.Builder(MainActivity.this).setTitle("Moje konto")
                                .setMessage("Nazwa u\u017cytkownika: " +
                                    me.getString("username", "-") + "\nE-mail: " +
                                    me.getString("email", "-") + "\nTelefon: " +
                                    me.getString("phone", "-"))
                                .setPositiveButton(R.string.action_close, null).show();
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    // Loading and events

    private void loadServers(final boolean refresh) {
        progress.setVisibility(View.VISIBLE);
        new Thread() {
            public void run() {
                try {
                    final Vector<Guild> newGuilds = account.getGuilds(refresh);
                    final Vector<DMChannel> newDms = account.getDmChannels(refresh);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            progress.setVisibility(View.GONE);
                            guilds = newGuilds;
                            dms = newDms;
                            Settings.save(MainActivity.this);
                            if (tab == HOME || tab == SEARCH) show(tab);
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    private void fail(final DiscordException e) {
        Log.e(TAG, "Request failed", e);
        runOnUiThread(new Runnable() {
            public void run() {
                progress.setVisibility(View.GONE);
                if (!isFinishing()) e.show(MainActivity.this);
            }
        });
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void confirm(String question, final Runnable action) {
        new AlertDialog.Builder(this).setMessage(question)
            .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) {
                    action.run();
                }
            }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void showMenu() {
        final Vector<String> names = new Vector<>();
        names.add(getString(R.string.action_refresh));
        names.add(getString(R.string.settings));
        names.add("Utw\u00f3rz serwer");
        names.add("Do\u0142\u0105cz do serwera");
        if (tab == HOME && guildId != 0) {
            names.add("Nowy kana\u0142 tekstowy");
            names.add("Nowy kana\u0142 g\u0142osowy");
        }
        new AlertDialog.Builder(this).setItems(names.toArray(new String[0]),
            new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) {
                    if (which == 0) refreshAll();
                    else if (which == 1) {
                        startActivity(new Intent(MainActivity.this, SettingsActivity.class));
                    }
                    else if (which == 2) askName("Nazwa serwera", "/guilds", 0);
                    else if (which == 3) chooseServer();
                    else askName("Nazwa kana\u0142u", "/guilds/" + guildId + "/channels",
                        which == 4 ? 0 : 2);
                }
            }).show();
    }

    private void refreshAll() {
        if (tab == FRIENDS) {
            relationships = null;
            show(FRIENDS);
        }
        else if (tab == MENTIONS) show(MENTIONS);
        else {
            loadServers(true);
            showChannels(true);
        }
    }

    private void askName(String title, final String route, final int type) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        new AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) {
                    JSONObject body = new JSONObject();
                    body.put("name", input.getText().toString().trim());
                    body.put("type", type);
                    change(route, body);
                }
            }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseServer() {
        new Thread() {
            public void run() {
                try {
                    final JSONArray all = (JSONArray) account.fetchJSON("/discopolo/guilds");
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (isFinishing()) return;
                            String[] names = new String[all.size()];
                            for (int i = 0; i < names.length; i++) {
                                JSONObject guild = all.getObject(i);
                                names[i] = guild.getString("name", "?") +
                                    (guild.getBoolean("joined", false) ? " \u2713" : "");
                            }
                            new AlertDialog.Builder(MainActivity.this).setTitle("Serwery na ho\u015bcie")
                                .setItems(names, new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface dialog, int which) {
                                        change("/discopolo/guilds/" +
                                            all.getObject(which).getString("id") + "/join", null);
                                    }
                                }).show();
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    /** Send a change to the host, then reload and reconnect so that new channels appear. */
    private void change(final String route, final JSONObject body) {
        new Thread() {
            public void run() {
                try {
                    account.request("POST", route, body);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            refreshAll();
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    @Override
    public boolean onKeyDown(int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_BACK && tab != HOME) {
            show(HOME);
            return true;
        }
        if (key == KeyEvent.KEYCODE_MENU) {
            showMenu();
            return true;
        }
        return super.onKeyDown(key, event);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openNotificationChannel(intent);
    }

    private void openNotificationChannel(Intent intent) {
        if (intent == null || !intent.getBooleanExtra("fromNotification", false)) return;
        // Avoid opening the channel again if this activity is recreated
        intent.removeExtra("fromNotification");

        long channelId = intent.getLongExtra("channelId", 0);
        if (channelId == 0) return;
        long messageId = intent.getLongExtra("messageId", 0);
        if (messageId != 0) account.unreadManager.markRead(channelId, messageId);
        Notifications.clear(channelId);

        Intent chat = new Intent(this, ChatActivity.class);
        chat.putExtra("guildId", intent.getLongExtra("guildId", 0));
        chat.putExtra("channelId", channelId);
        chat.putExtra("channelName", intent.getStringExtra("channelName"));
        if (messageId != 0) chat.putExtra("messageId", messageId);
        startActivity(chat);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (account == null) return;
        GatewayThread.addListener(this);
        if (Theme.checkAppearanceChanged(this)) return;
        refreshUnread();
    }

    @Override
    protected void onPause() {
        GatewayThread.removeListener(this);
        super.onPause();
    }

    private void goToLoginScreen() {
        Account active = Accounts.getActive();
        if (active != null && active.gateway != null) active.gateway.stop = true;
        Notifications.clearAll();
        startActivity(new Intent(this, AccountListActivity.class));
        finish();
    }

    private void refreshUnread() {
        if (rail != null) ((BaseAdapter) rail.getAdapter()).notifyDataSetChanged();
        refreshList();
    }

    private void postRefresh() {
        runOnUiThread(new Runnable() {
            public void run() {
                refreshUnread();
            }
        });
    }

    public void onGatewayConnected() {
    }

    public void onGatewayDisconnected(String reason) {
    }

    public void onGatewayReady(JSONObject data) {
        postRefresh();
    }

    public void onMessageCreate(JSONObject message) {
        postRefresh();
    }

    public void onMessageUpdate(JSONObject message) {
    }

    public void onMessageDelete(JSONObject message) {
    }

    public void onMessageAck(JSONObject data) {
        postRefresh();
    }

    public void onTypingStart(JSONObject data) {
    }

    public void onGuildMembersChunk(JSONObject data) {
    }

    public void onPresenceUpdate(JSONObject data) {
        postRefresh();
    }

    public void onChannelUnread(JSONObject data) {
        postRefresh();
    }

    public void onPassiveUpdateV1(JSONObject data) {
        postRefresh();
    }

    public void onPassiveUpdateV2(JSONObject data) {
        postRefresh();
    }
}
