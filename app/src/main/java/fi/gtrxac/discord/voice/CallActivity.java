package fi.gtrxac.discord.voice;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import fi.gtrxac.discord.Theme;
import fi.gtrxac.discord.Ui;

/** Who is in the call, mute, loudspeaker and hang up. */
public class CallActivity extends Activity {
    private final Handler handler = new Handler();
    private TextView status;
    private TextView people;
    private TextView mute;
    private TextView speaker;
    private long channelId;
    private String name;

    private final Runnable update = new Runnable() {
        public void run() {
            status.setText(CallService.channelId == channelId ? CallService.status : "");
            people.setText(CallService.channelId == channelId ? CallService.people : "");
            mute.setText(CallService.muted ? "W\u0142\u0105cz mikrofon" : "Wycisz mikrofon");
            speaker.setText(CallService.speaker ? "G\u0142o\u015bnik: tak" : "G\u0142o\u015bnik: nie");
            handler.postDelayed(this, 400);
        }
    };

    public void onCreate(Bundle state) {
        Theme.load(this);
        super.onCreate(state);
        channelId = getIntent().getLongExtra("channelId", 0);
        name = getIntent().getStringExtra("channelName");
        setTitle(name == null ? "Rozmowa" : name);

        LinearLayout column = Ui.column(this);
        status = Ui.label(this, "", 16, Ui.muted());
        people = Ui.label(this, "", 20, Ui.text());
        int pad = Ui.dp(this, 16);
        status.setPadding(pad, pad, pad, pad);
        people.setPadding(pad, 0, pad, pad);
        column.addView(status);
        column.addView(people, new LinearLayout.LayoutParams(-1, 0, 1));
        mute = Ui.button(this, "", 0xff4e5058, new View.OnClickListener() {
            public void onClick(View v) {
                CallService.muted = !CallService.muted;
            }
        });
        speaker = Ui.button(this, "", 0xff4e5058, new View.OnClickListener() {
            public void onClick(View v) {
                CallService.setSpeaker(CallActivity.this, !CallService.speaker);
            }
        });
        column.addView(mute);
        column.addView(speaker);
        column.addView(Ui.button(this, "Roz\u0142\u0105cz", Ui.RED, new View.OnClickListener() {
            public void onClick(View v) {
                CallService.hangUp(getApplicationContext());
                finish();
            }
        }));
        setContentView(column);

        if (state == null && getIntent().getBooleanExtra("join", false)) join();
    }

    private void join() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        Intent service = new Intent(this, CallService.class)
            .putExtra("channelId", channelId).putExtra("channelName", name);
        startService(service);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) join();
        else finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(update);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(update);
        super.onPause();
    }
}
