package fi.gtrxac.discord;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.bumptech.glide.Glide;

import java.util.HashMap;
import java.util.Map;
import java.util.Vector;

import cc.nnproject.json.JSONArray;

/** Emoji, GIF and sticker picker under the message field. */
class ExpressionPanel {
    interface Listener {
        void onEmoji(String text);

        void onSticker(String id);

        void onGif();
    }

    // Ranges of common emoji: faces, gestures, hearts, animals, food, objects
    private static final int[][] UNICODE = {{0x1F600, 0x1F64F}, {0x1F910, 0x1F92F},
        {0x1F440, 0x1F450}, {0x1F493, 0x1F49F}, {0x1F400, 0x1F43C}, {0x1F345, 0x1F37F},
        {0x1F380, 0x1F393}, {0x1F4A0, 0x1F4AF}};

    private final LinearLayout view;
    private final Context context;
    private final Account account;
    private final long guildId;
    private final Listener listener;
    private final Map<String, String> custom = new HashMap<String, String>();
    private boolean stickers;

    ExpressionPanel(LinearLayout view, Account account, long guildId, Listener listener) {
        this.view = view;
        this.context = view.getContext();
        this.account = account;
        this.guildId = guildId;
        this.listener = listener;
    }

    boolean isOpen() {
        return view.getVisibility() == View.VISIBLE;
    }

    void close() {
        view.setVisibility(View.GONE);
    }

    void open() {
        view.setVisibility(View.VISIBLE);
        fill();
        fetchCurrentGuild();
    }

    /** Turn the :name: of picked server emoji into the form which Discord expects. */
    String encode(String text) {
        for (Map.Entry<String, String> e : custom.entrySet()) {
            text = text.replace(e.getKey(), e.getValue());
        }
        return text;
    }

    /** Without a gateway the lists of the current server have to be requested. */
    private void fetchCurrentGuild() {
        if (guildId == 0 || Social.emojis(guildId) != null) return;
        new Thread() {
            public void run() {
                try {
                    Social.setEmojis(guildId,
                        (JSONArray) account.fetchJSON("/guilds/" + guildId + "/emojis"));
                    Social.setStickers(guildId,
                        (JSONArray) account.fetchJSON("/guilds/" + guildId + "/stickers"));
                    view.post(new Runnable() {
                        public void run() {
                            if (isOpen()) fill();
                        }
                    });
                }
                catch (Exception e) {
                    android.util.Log.w("Expressions", "Could not load", e);
                }
            }
        }.start();
    }

    /** Own server first. The others can only be used with Nitro. */
    private Vector<Social.Expression> available() {
        Vector<Social.Expression> result = new Vector<>();
        add(result, guildId);
        if (Social.nitro) {
            try {
                Vector guilds = account.getGuilds(false);
                for (int i = 0; i < guilds.size(); i++) {
                    long id = ((fi.gtrxac.discord.core.model.Guild) guilds.elementAt(i)).id;
                    if (id != guildId) add(result, id);
                }
            }
            catch (DiscordException e) {
                android.util.Log.w("Expressions", "No server list", e);
            }
        }
        return result;
    }

    private void add(Vector<Social.Expression> result, long guild) {
        if (guild == 0) return;
        Vector<Social.Expression> list = stickers ? Social.stickers(guild) : Social.emojis(guild);
        if (list == null) return;
        for (Social.Expression e : list) {
            // Animated emoji need Nitro, Lottie stickers cannot be drawn
            if (stickers ? e.format != 3 : Social.nitro || !e.animated) result.add(e);
        }
    }

    private void fill() {
        view.removeAllViews();

        LinearLayout tabs = Ui.row(context);
        tab(tabs, "Emoji", !stickers, new View.OnClickListener() {
            public void onClick(View v) {
                stickers = false;
                fill();
            }
        });
        tab(tabs, "GIF-y", false, new View.OnClickListener() {
            public void onClick(View v) {
                close();
                listener.onGif();
            }
        });
        tab(tabs, "Naklejki", stickers, new View.OnClickListener() {
            public void onClick(View v) {
                stickers = true;
                fill();
            }
        });
        view.addView(tabs);

        final Vector<Object> cells = new Vector<>();
        cells.addAll(available());
        if (!stickers) {
            for (int[] range : UNICODE) {
                for (int c = range[0]; c <= range[1]; c++) {
                    cells.add(new String(Character.toChars(c)));
                }
            }
        }
        if (cells.size() == 0) {
            view.addView(Ui.section(context, guildId == 0 && !Social.nitro ?
                "Naklejki poza serwerem wymagaj\u0105 Nitro" : "Brak naklejek"));
            return;
        }

        final int size = Ui.dp(context, stickers ? 80 : 42);
        GridView grid = new GridView(context);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(size);
        grid.setAdapter(new BaseAdapter() {
            public int getCount() {
                return cells.size();
            }

            public Object getItem(int position) {
                return cells.get(position);
            }

            public long getItemId(int position) {
                return position;
            }

            public int getViewTypeCount() {
                return 2;
            }

            public int getItemViewType(int position) {
                return cells.get(position) instanceof String ? 0 : 1;
            }

            public View getView(int position, View old, ViewGroup parent) {
                Object cell = cells.get(position);
                if (cell instanceof String) {
                    TextView text = old != null ? (TextView) old : new TextView(context);
                    text.setText((String) cell);
                    text.setTextSize(24);
                    text.setTextColor(Ui.text());
                    text.setGravity(Gravity.CENTER);
                    text.setLayoutParams(new android.widget.AbsListView.LayoutParams(size, size));
                    return text;
                }
                Social.Expression e = (Social.Expression) cell;
                ImageView image = old != null ? (ImageView) old : new ImageView(context);
                image.setLayoutParams(new android.widget.AbsListView.LayoutParams(size, size));
                int pad = Ui.dp(context, 4);
                image.setPadding(pad, pad, pad, pad);
                image.setContentDescription(e.name);
                Glide.with(context).load(stickers ?
                    "https://media.discordapp.net/stickers/" + e.id +
                        (e.format == 4 ? ".gif?size=160" : ".png?size=160") :
                    account.getCdnUrl() + "/emojis/" + e.id + ".png?size=48").into(image);
                return image;
            }
        });
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View v, int position, long id) {
                Object cell = cells.get(position);
                if (cell instanceof String) {
                    listener.onEmoji((String) cell);
                    return;
                }
                Social.Expression e = (Social.Expression) cell;
                if (stickers) {
                    close();
                    listener.onSticker(e.id);
                }
                else {
                    String shown = ":" + e.name + ":";
                    custom.put(shown, (e.animated ? "<a:" : "<:") + e.name + ":" + e.id + ">");
                    listener.onEmoji(shown);
                }
            }
        });
        view.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void tab(LinearLayout tabs, String name, boolean selected,
        View.OnClickListener listener) {
        TextView button = Ui.button(context, name, selected ? Ui.BLURPLE : 0xff4e5058, listener);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.setMargins(Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4));
        tabs.addView(button, p);
    }
}
