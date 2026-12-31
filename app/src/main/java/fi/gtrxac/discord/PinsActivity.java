package fi.gtrxac.discord;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ListView;

import java.util.Vector;

import cc.nnproject.json.JSONArray;
import fi.gtrxac.discord.core.model.Message;

public class PinsActivity extends Activity {
    public void onCreate(Bundle state) {
        Theme.load(this);
        super.onCreate(state);
        setTitle("Przypi\u0119te wiadomo\u015bci");
        final Account account = Accounts.getActive();
        if (account == null) {
            finish();
            return;
        }
        final long guildId = getIntent().getLongExtra("guildId", 0);
        final long channelId = getIntent().getLongExtra("channelId", 0);
        setContentView(Ui.section(this, "\u0141adowanie\u2026"));

        new Thread() {
            public void run() {
                try {
                    JSONArray json = (JSONArray) account.fetchJSON(
                        "/channels/" + channelId + "/pins");
                    final Vector messages = new Vector();
                    for (int i = 0; i < json.size(); i++) {
                        Message message = new Message(json.getObject(i));
                        message.showAuthor = true;
                        messages.addElement(message);
                    }
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (isFinishing()) return;
                            if (messages.size() == 0) {
                                setContentView(Ui.section(PinsActivity.this,
                                    "Brak przypi\u0119tych wiadomo\u015bci"));
                                return;
                            }
                            ListView list = new ListView(PinsActivity.this);
                            list.setDivider(null);
                            list.setAdapter(new MessageListAdapter(PinsActivity.this, messages,
                                account, guildId, null, false));
                            setContentView(list);
                        }
                    });
                }
                catch (final DiscordException e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (!isFinishing()) e.show(PinsActivity.this);
                        }
                    });
                }
            }
        }.start();
    }
}
