package fi.gtrxac.discord;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.util.Base64;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

import cc.nnproject.json.JSONObject;

/** Change the display name, pronouns, bio and avatar. */
public class EditProfileActivity extends Activity {
    private Account account;
    private EditText name;
    private EditText pronouns;
    private EditText bio;
    private TextView avatarButton;
    private String avatar;  // data URI of a newly picked picture
    private String oldName = "", oldPronouns = "", oldBio = "";

    public void onCreate(Bundle state) {
        Theme.load(this);
        super.onCreate(state);
        setTitle("Edytuj profil");
        account = Accounts.getActive();
        if (account == null) {
            finish();
            return;
        }
        setContentView(Ui.section(this, "\u0141adowanie\u2026"));

        new Thread() {
            public void run() {
                try {
                    final JSONObject profile = (JSONObject) account.fetchJSON(
                        "/users/" + account.getUserID() + "/profile");
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (!isFinishing()) build(profile);
                        }
                    });
                }
                catch (DiscordException e) {
                    fail(e);
                }
            }
        }.start();
    }

    private void build(JSONObject profile) {
        oldName = profile.getObject("user").getString("global_name", "");
        JSONObject extra = profile.getObject("user_profile", new JSONObject());
        oldPronouns = extra.getString("pronouns", "");
        oldBio = extra.getString("bio", "");

        LinearLayout column = Ui.column(this);
        name = field(column, "Wy\u015bwietlana nazwa", oldName, 32);
        pronouns = field(column, "Zaimki", oldPronouns, 40);
        bio = field(column, "O mnie", oldBio, 190);
        bio.setSingleLine(false);
        bio.setMinLines(3);
        avatarButton = Ui.button(this, "Zmie\u0144 awatar", 0xff4e5058, new View.OnClickListener() {
            public void onClick(View v) {
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*");
                startActivityForResult(Intent.createChooser(pick, "Awatar"), 1);
            }
        });
        column.addView(avatarButton);
        column.addView(Ui.button(this, "Zapisz", Ui.BLURPLE, new View.OnClickListener() {
            public void onClick(View v) {
                save();
            }
        }));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);
    }

    private EditText field(LinearLayout parent, String label, String value, int max) {
        parent.addView(Ui.section(this, label));
        EditText field = new EditText(this);
        field.setText(value);
        field.setSingleLine(true);
        field.setFilters(new android.text.InputFilter[]{
            new android.text.InputFilter.LengthFilter(max)});
        parent.addView(field);
        return field;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            InputStream in = getContentResolver().openInputStream(data.getData());
            BitmapFactory.decodeStream(in, null, options);
            in.close();
            options.inJustDecodeBounds = false;
            options.inSampleSize =
                Math.max(1, Math.min(options.outWidth, options.outHeight) / 512);
            in = getContentResolver().openInputStream(data.getData());
            Bitmap full = BitmapFactory.decodeStream(in, null, options);
            in.close();

            int side = Math.min(full.getWidth(), full.getHeight());
            Bitmap square = Bitmap.createBitmap(full, (full.getWidth() - side) / 2,
                (full.getHeight() - side) / 2, side, side);
            Bitmap small = Bitmap.createScaledBitmap(square, 512, 512, true);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.PNG, 100, bytes);
            avatar = "data:image/png;base64," +
                Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
            avatarButton.setText("Wybrano nowy awatar");
        }
        catch (Exception e) {
            Toast.makeText(this, "Nie mo\u017cna otworzy\u0107 obrazu", Toast.LENGTH_SHORT).show();
        }
    }

    private void save() {
        final String newName = name.getText().toString().trim();
        final String newPronouns = pronouns.getText().toString().trim();
        final String newBio = bio.getText().toString();

        new Thread() {
            public void run() {
                try {
                    // Only what has changed, to make as few requests as possible
                    JSONObject user = new JSONObject();
                    if (!newName.equals(oldName)) user.put("global_name", newName);
                    if (avatar != null) user.put("avatar", avatar);
                    if (user.size() > 0) account.request("PATCH", "/users/@me", user);

                    JSONObject profile = new JSONObject();
                    if (!newPronouns.equals(oldPronouns)) profile.put("pronouns", newPronouns);
                    if (!newBio.equals(oldBio)) profile.put("bio", newBio);
                    if (profile.size() > 0) {
                        account.request("PATCH", "/users/@me/profile", profile);
                    }
                    runOnUiThread(new Runnable() {
                        public void run() {
                            Toast.makeText(EditProfileActivity.this, "Zapisano",
                                Toast.LENGTH_SHORT).show();
                            finish();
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
        runOnUiThread(new Runnable() {
            public void run() {
                if (!isFinishing()) e.show(EditProfileActivity.this);
            }
        });
    }
}
