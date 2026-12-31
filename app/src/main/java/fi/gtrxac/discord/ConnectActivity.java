package fi.gtrxac.discord;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import cc.nnproject.json.JSONObject;

/** Type in the host's address and a nick; a new nick creates the account. */
public class ConnectActivity extends Activity {
    private static final String DEFAULT_PORT = "8420";

    public void onCreate(Bundle state) {
        Theme.load(this);
        super.onCreate(state);
        setTitle("Po\u0142\u0105cz z hostem");
        final SharedPreferences saved = getSharedPreferences("connect", MODE_PRIVATE);

        LinearLayout column = Ui.column(this);
        final EditText address = field(column, "IP hosta (np. 192.168.1.10)",
            saved.getString("address", ""), InputType.TYPE_TEXT_VARIATION_URI);
        final EditText nick = field(column, "Tw\u00f3j nick", saved.getString("nick", ""), 0);
        final EditText password = field(column, "Twoje has\u0142o (min. 4 znaki)", "",
            InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText hostPassword = field(column, "Has\u0142o hosta (je\u015bli jest)", "",
            InputType.TYPE_TEXT_VARIATION_PASSWORD);
        column.addView(Ui.button(this, "Po\u0142\u0105cz", Ui.BLURPLE, new View.OnClickListener() {
            public void onClick(View v) {
                String url = normalize(address.getText().toString());
                String name = nick.getText().toString().trim();
                if (url == null) {
                    address.setError("Podaj IP hosta");
                    return;
                }
                saved.edit().putString("address", address.getText().toString().trim())
                    .putString("nick", name).commit();
                connect(url, name, password.getText().toString(),
                    hostPassword.getText().toString());
            }
        }));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);
    }

    private EditText field(LinearLayout parent, String label, String value, int variation) {
        parent.addView(Ui.section(this, label));
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        field.setText(value);
        parent.addView(field);
        return field;
    }

    /** "1.2.3.4", "1.2.3.4:9000" or "http://name:port" to http://host:port */
    static String normalize(String text) {
        text = text.trim();
        if (text.startsWith("http://")) text = text.substring(7);
        while (text.endsWith("/")) text = text.substring(0, text.length() - 1);
        if (text.length() == 0 || text.indexOf('/') >= 0 || text.indexOf(' ') >= 0) return null;
        if (text.indexOf(':') < 0) text = text + ":" + DEFAULT_PORT;
        return "http://" + text;
    }

    private void connect(final String url, final String nick, final String password,
        final String hostPassword) {
        final Account account = new Account();
        account.apiUrl = url;
        account.gatewayUrl = "ws://" + url.substring(7);
        account.cdnUrl = url;
        final ProgressDialog dialog = ProgressDialog.show(this, "", "\u0141\u0105czenie\u2026", true);

        new Thread() {
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("login", nick);
                    body.put("password", password);
                    body.put("host_password", hostPassword);
                    JSONObject response = (JSONObject) account.postJSON("/auth/login", body);
                    account.token = response.getString("token");
                    account.fetchUserProfile();
                    runOnUiThread(new Runnable() {
                        public void run() {
                            dialog.dismiss();
                            // Logging in again replaces the saved entry
                            for (int i = Accounts.list.size() - 1; i >= 0; i--) {
                                Account old = Accounts.list.elementAt(i);
                                if (url.equals(old.apiUrl) && old.userId() == account.userId) {
                                    Accounts.list.removeElementAt(i);
                                }
                            }
                            Accounts.list.addElement(account);
                            Settings.save(ConnectActivity.this);
                            startActivity(new Intent(ConnectActivity.this, AccountListActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
                            finish();
                        }
                    });
                }
                catch (final DiscordException e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            dialog.dismiss();
                            if (!isFinishing()) {
                                Toast.makeText(ConnectActivity.this,
                                    "Nie uda\u0142o si\u0119 po\u0142\u0105czy\u0107", Toast.LENGTH_SHORT).show();
                                e.show(ConnectActivity.this);
                            }
                        }
                    });
                }
            }
        }.start();
    }
}
