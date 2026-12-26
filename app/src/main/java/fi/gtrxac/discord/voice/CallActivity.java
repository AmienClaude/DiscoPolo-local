package fi.gtrxac.discord.voice;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.Chronometer;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.ImageView;

import fi.gtrxac.discord.R;
import fi.gtrxac.discord.Theme;

/** Screen of an outgoing, incoming or ongoing call. */
public class CallActivity extends Activity {
    private static final int MICROPHONE_REQUEST = 1;
    private static final int CAMERA_REQUEST = 2;
    private static final int SCREEN_REQUEST = 3;

    private ImageButton camera;
    private ImageButton flip;
    private ImageButton screen;
    private TextView status;
    private ImageButton answer;
    private ImageButton mute;
    private ImageButton speaker;
    private ImageButton deafen;
    private Chronometer duration;
    private ImageButton hangUp;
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

        requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(0xff3c4636);

        String name = getIntent().getStringExtra("channelName");
        if (name == null) name = getString(R.string.call_title);
        TextView title = text(layout, 20);
        title.setText("\u2190  " + name);
        title.setGravity(Gravity.LEFT);
        title.setPadding(dp(16), dp(16), dp(16), dp(16));
        title.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                finish();
            }
        });

        LinearLayout middle = new LinearLayout(this);
        middle.setOrientation(LinearLayout.VERTICAL);
        middle.setGravity(Gravity.CENTER);
        layout.addView(middle, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        TextView avatar = new TextView(this);
        avatar.setText(name.length() > 0 ?
            name.substring(0, name.offsetByCodePoints(0, 1)) : "");
        avatar.setTextSize(36);
        avatar.setTextColor(0xffffffff);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackgroundResource(R.drawable.avatar_circle);
        middle.addView(avatar, new LinearLayout.LayoutParams(dp(96), dp(96)));

        status = text(middle, 16);
        status.setPadding(0, dp(16), 0, dp(4));
        duration = new Chronometer(this);
        duration.setTextSize(16);
        duration.setTextColor(0xffffffff);
        duration.setGravity(Gravity.CENTER);
        middle.addView(duration);

        LinearLayout bar = new LinearLayout(this);
        bar.setBackgroundResource(R.drawable.sheet_background);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(4), dp(20), dp(4), dp(20));
        layout.addView(bar);

        camera = button(bar, R.string.call_camera_on, R.drawable.call_camera, new View.OnClickListener() {
            public void onClick(View v) {
                toggleCamera();
            }
        });
        flip = button(bar, R.string.call_camera_switch, R.drawable.call_flip, new View.OnClickListener() {
            public void onClick(View v) {
                CallManager.switchCamera();
                update();
            }
        });
        mute = button(bar, R.string.call_mute, R.drawable.call_mic, new View.OnClickListener() {
            public void onClick(View v) {
                CallManager.setMuted(!CallManager.isMuted() && !CallManager.isDeafened());
                update();
            }
        });
        screen = button(bar, R.string.call_screen_on, R.drawable.call_screen, new View.OnClickListener() {
            public void onClick(View v) {
                toggleScreen();
            }
        });
        speaker = button(bar, R.string.call_speaker, R.drawable.call_speaker, new View.OnClickListener() {
            public void onClick(View v) {
                CallManager.setSpeaker(!CallManager.isSpeaker());
                update();
            }
        });
        deafen = button(bar, R.string.call_deafen, R.drawable.call_deafen, new View.OnClickListener() {
            public void onClick(View v) {
                CallManager.setDeafened(!CallManager.isDeafened());
                update();
            }
        });
        answer = button(bar, R.string.call_answer, R.drawable.call_answer, new View.OnClickListener() {
            public void onClick(View v) {
                // Stop observing while there is neither a ringing nor a joined call
                CallManager.setObserver(null);
                CallManager.cancelIncoming();
                incoming = false;
                join(false);
                observe();
            }
        });
        hangUp = button(bar, R.string.call_hang_up, R.drawable.call_hang_up, new View.OnClickListener() {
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

    private void toggleCamera() {
        if (!CallManager.isCameraOn() && Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
            return;
        }
        CallManager.setCamera(!CallManager.isCameraOn());
        update();
    }

    private void toggleScreen() {
        if (CallManager.isSharingScreen()) {
            CallManager.stopScreen();
            update();
            return;
        }
        MediaProjectionManager manager =
            (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(manager.createScreenCaptureIntent(), SCREEN_REQUEST);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != SCREEN_REQUEST || result != RESULT_OK || data == null) return;
        MediaProjectionManager manager =
            (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        MediaProjection projection = manager.getMediaProjection(result, data);
        if (projection != null) CallManager.startScreen(projection);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView text(LinearLayout parent, int size) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setTextColor(0xffffffff);
        view.setGravity(Gravity.CENTER);
        parent.addView(view);
        return view;
    }

    private ImageButton button(LinearLayout parent, int label, int icon,
        View.OnClickListener listener) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setBackgroundColor(0);
        button.setPadding(dp(2), 0, dp(2), 0);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setContentDescription(getString(label));
        button.setOnClickListener(listener);
        // Shrinks evenly on narrow screens
        parent.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
        return button;
    }

    private boolean pendingRing;

    private void join(boolean ring) {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            pendingRing = ring;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MICROPHONE_REQUEST);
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
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (code == CAMERA_REQUEST) {
            // Without the permission the call simply goes on without video
            if (granted) CallManager.setCamera(true);
        }
        else if (granted) {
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
        boolean video = Build.VERSION.SDK_INT >= 21 && active && state == CallManager.CONNECTED;
        camera.setVisibility(video ? View.VISIBLE : View.GONE);
        flip.setVisibility(video && CallManager.isCameraOn() ? View.VISIBLE : View.GONE);
        screen.setVisibility(video ? View.VISIBLE : View.GONE);
        boolean muted = CallManager.isMuted() || CallManager.isDeafened();
        state(camera, CallManager.isCameraOn(), R.drawable.call_camera_active,
            R.drawable.call_camera, CallManager.isCameraOn() ?
            R.string.call_camera_off : R.string.call_camera_on);
        state(screen, CallManager.isSharingScreen(), R.drawable.call_screen_active,
            R.drawable.call_screen, CallManager.isSharingScreen() ?
            R.string.call_screen_off : R.string.call_screen_on);
        state(mute, muted, R.drawable.call_mic_off, R.drawable.call_mic,
            muted ? R.string.call_unmute : R.string.call_mute);
        state(deafen, CallManager.isDeafened(), R.drawable.call_deafen_active,
            R.drawable.call_deafen, CallManager.isDeafened() ?
            R.string.call_undeafen : R.string.call_deafen);
        state(speaker, CallManager.isSpeaker(), R.drawable.call_speaker_active,
            R.drawable.call_speaker, CallManager.isSpeaker() ?
            R.string.call_earpiece : R.string.call_speaker);
        hangUp.setContentDescription(getString(incoming ?
            R.string.call_decline : R.string.call_hang_up));
    }

    private void state(ImageButton button, boolean on, int onIcon, int offIcon, int label) {
        button.setImageResource(on ? onIcon : offIcon);
        button.setContentDescription(getString(label));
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
