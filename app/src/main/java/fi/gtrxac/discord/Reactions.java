package fi.gtrxac.discord;

import android.app.Activity;
import android.content.Context;
import android.widget.BaseAdapter;

import java.net.URLEncoder;

import fi.gtrxac.discord.core.model.Message;
import fi.gtrxac.discord.core.model.Reaction;

class Reactions {
    static void toggle(final Context context, final Account account, final Message message,
        final Reaction reaction, final boolean add, final BaseAdapter adapter) {
        new Thread() {
            public void run() {
                try {
                    account.request(add ? "PUT" : "DELETE", "/channels/" + message.channelId +
                        "/messages/" + message.id + "/reactions/" +
                        URLEncoder.encode(reaction.key(), "UTF-8") + "/@me", null);
                    if (!(context instanceof Activity)) return;
                    ((Activity) context).runOnUiThread(new Runnable() {
                        public void run() {
                            message.react(reaction, add ? 1 : -1, true);
                            adapter.notifyDataSetChanged();
                        }
                    });
                }
                catch (final Exception e) {
                    android.util.Log.w("Reactions", "Could not react", e);
                    if (!(context instanceof Activity)) return;
                    ((Activity) context).runOnUiThread(new Runnable() {
                        public void run() {
                            android.widget.Toast.makeText(context, "Nie uda\u0142o si\u0119 "
                                + "zmieni\u0107 reakcji", android.widget.Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }.start();
    }
}
