package fi.gtrxac.discord.voice;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.Chronometer;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import fi.gtrxac.discord.R;
import fi.gtrxac.discord.Theme;

/** Screen of an outgoing, incoming or ongoing call. */
public class CallActivity extends Activity {
    private TextView status;
    private Button answer;
    private Button mute;
    private Button speaker;
    private Button deafen;
    private Chronometer duration;
    private Button hangUp;
    private boolean incoming;
    private long channelId;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        Theme.load(this);
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED |
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_VOICE_CALL);

        channelId = getIntent().getLongExtra("channelId", 0);
        incoming = getIntent().getBooleanExtra("incoming", false);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setPadding(32, 32, 32, 32);

        String name = getIntent().getStringExtra("channelName");
        TextView title = text(layout, 24);
        title.setText(name != null ? name : getString(R.string.call_title));
        status = text(layout, 18);
        duration = new Chronometer(this);
        duration.setTextSize(18);
        duration.setGravity(Gravity.CENTER);
        duration.setPadding(0, 0, 0, 24);
        layout.addView(duration);

        answer = button(layout, R.string.call_answer, new View.OnClickListener() {
            public void onClick(View v) {
                // Stop observing while there is neither a ringing nor a joined call
                CallManager.setObserver(null);
                CallManager.cancelIncoming();
                incoming = false;
                join(false);
                observe();
            }
        });
        mute = button(layout, R.string.call_mute, new View.OnClickListener() {
            public void onClick(View v) {
                CallManager.setMuted(!CallManager.isMuted() && !CallManager.isDeafened());
                update();
            }
        });
        deafen = button(layout, R.string.call_deafen, new View.OnClickListener() {
            public void onClick(View v) {
                CallManager.setDeafened(!CallManager.isDeafened());
                update();
            }
        });
        speaker = button(layout, R.string.call_speaker, new View.OnClickListener() {
            public void onClick(View v) {
                CallManager.setSpeaker(!CallManager.isSpeaker());
                update();
            }
        });
        hangUp = button(layout, R.string.call_hang_up, new View.OnClickListener() {
            public void onClick(View v) {
                if (incoming) {
                    incoming = false;
                    CallManager.decline(channelId);
                }
                else {
                    CallManager.end(null);
                }
                finish();
            }
        });
        setContentView(layout);

        // Join right away when the user pressed the call button, not when
        // coming back to an ongoing call
        if (!incoming && savedInstanceState == null &&
            getIntent().getBooleanExtra("join", false)) {
            join(getIntent().getBooleanExtra("ring", false));
        }
    }

    private TextView text(LinearLayout parent, int size) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, 0, 0, 24);
        parent.addView(view);
        return view;
    }

    private Button button(LinearLayout parent, int label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(listener);
        parent.addView(button, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return button;
    }

    private boolean pendingRing;

    private void join(boolean ring) {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            pendingRing = ring;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        String error = CallManager.start(getIntent().getLongExtra("guildId", 0), channelId,
            getIntent().getStringExtra("channelName"), ring);
        if (error != null) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        update();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            join(pendingRing);
        }
        else {
            finish();
        }
    }

    private void update() {
        int state = CallManager.getState();
        boolean active = state != CallManager.IDLE && CallManager.getChannelId() == channelId;

        status.setText(incoming ? R.string.call_incoming :
            state == CallManager.RECONNECTING ? R.string.call_reconnecting :
            state != CallManager.CONNECTED ? R.string.call_connecting :
            CallManager.isHeld() ? R.string.call_on_hold : R.string.call_connected);

        long since = CallManager.getConnectedSince();
        if (!incoming && active && since != 0) {
            duration.setBase(since);
            duration.start();
            duration.setVisibility(View.VISIBLE);
        }
        else {
            duration.stop();
            duration.setVisibility(View.GONE);
        }
        answer.setVisibility(incoming ? View.VISIBLE : View.GONE);
        mute.setVisibility(active ? View.VISIBLE : View.GONE);
        speaker.setVisibility(active ? View.VISIBLE : View.GONE);
        deafen.setVisibility(active ? View.VISIBLE : View.GONE);
        mute.setText(CallManager.isMuted() || CallManager.isDeafened() ?
            R.string.call_unmute : R.string.call_mute);
        deafen.setText(CallManager.isDeafened() ?
            R.string.call_undeafen : R.string.call_deafen);
        speaker.setText(CallManager.isSpeaker() ? R.string.call_earpiece : R.string.call_speaker);
        hangUp.setText(incoming ? R.string.call_decline : R.string.call_hang_up);
    }

    private void observe() {
        CallManager.setObserver(new Runnable() {
            public void run() {
                boolean stillRinging = CallManager.getIncomingChannelId() == channelId;
                if (incoming ? !stillRinging : CallManager.getState() == CallManager.IDLE) {
                    finish();
                }
                else {
                    update();
                }
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        // e.g. a second call comes in while this screen is open
        super.onNewIntent(intent);
        setIntent(intent);
        recreate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        observe();
        boolean waitingForPermission = Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED;
        if (!incoming && !waitingForPermission && CallManager.getState() == CallManager.IDLE) {
            finish();
        }
        else {
            update();
        }
    }

    @Override
    protected void onPause() {
        CallManager.setObserver(null);
        super.onPause();
    }
}
