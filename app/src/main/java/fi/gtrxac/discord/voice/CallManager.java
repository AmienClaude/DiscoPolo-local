package fi.gtrxac.discord.voice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjection;
import android.util.DisplayMetrics;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;

import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;
import fi.gtrxac.bluewap.http.HTTP;
import fi.gtrxac.bluewap.http.TLSSocketFactory;
import fi.gtrxac.discord.Account;
import fi.gtrxac.discord.Accounts;
import fi.gtrxac.discord.GatewayThread;
import fi.gtrxac.discord.Notifications;
import fi.gtrxac.discord.R;

/**
 * The single active call. State is only touched on the main thread; gateway
 * events are posted there.
 */
public class CallManager {
    private static final String TAG = "Call";
    private static final int INCOMING_NOTIFICATION = 7001;
    private static final String INCOMING_CHANNEL = "calls";

    public static final int IDLE = 0;
    public static final int CONNECTING = 1;
    public static final int CONNECTED = 2;
    public static final int RECONNECTING = 3;

    private static final Handler main = new Handler(Looper.getMainLooper());
    // Network writes, in order
    private static final ExecutorService network = Executors.newSingleThreadExecutor();

    private static int state = IDLE;
    private static Account account;
    private static long guildId;
    private static long channelId;
    private static String name;
    private static boolean ring;
    private static String sessionId;
    private static String endpoint;
    private static String token;
    private static VoiceConnection connection;
    private static VoiceAudio audio;
    private static boolean muted;
    private static boolean speaker;
    private static boolean deafened;
    // Something else, usually a phone call, has the audio for now
    private static boolean held;
    private static long connectedSince;
    // Joining or rejoining gives up at this time
    private static long deadline;
    private static boolean rejoining;
    private static boolean joinSent;
    private static Runnable observer;
    private static long incomingChannel;
    private static VideoCapture camera;
    private static boolean frontCamera = true;
    private static MediaProjection projection;
    private static VoiceConnection screenConnection;
    private static VideoCapture screen;
    private static String screenServerId;

    /** Ask to join until the voice connection is up. */
    private static final Runnable joinStep = new Runnable() {
        public void run() {
            if (state != CONNECTING && state != RECONNECTING) return;
            if (SystemClock.elapsedRealtime() > deadline) {
                end(text(rejoining ? R.string.call_lost : R.string.call_timeout));
                return;
            }
            // The voice connection is being set up, it reports its own failures
            if (connection != null) {
                main.postDelayed(this, 5000);
                return;
            }
            GatewayThread gateway = account.gateway;
            if (gateway == null || !gateway.isReady()) {
                boolean dead = !account.gatewayActive();
                if (dead) account.startGateway();
                main.postDelayed(this, dead ? 5000 : 1000);
                return;
            }
            // Asked before and heard nothing at all: the gateway is likely dead
            if (joinSent && sessionId == null && endpoint == null) {
                joinSent = false;
                restartGateway();
                main.postDelayed(this, 1000);
                return;
            }
            sessionId = endpoint = token = null;
            // Leaving first makes the server send a new voice session
            if (rejoining) sendVoiceState(account, guildId, 0);
            sendVoiceState(account, guildId, channelId);
            joinSent = true;
            main.postDelayed(this, 12000);
        }
    };

    private static final Runnable kickCheck = new Runnable() {
        public void run() {
            if (state == IDLE) return;
            GatewayThread gateway = account.gateway;
            if (gateway != null && gateway.isReady()) end(text(R.string.call_disconnected));
            else rejoin();
        }
    };

    private static final AudioManager.OnAudioFocusChangeListener focus =
        new AudioManager.OnAudioFocusChangeListener() {
            public void onAudioFocusChange(int change) {
                // Lasting loss (e.g. a video starts) leaves the call running
                if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) setHeld(true);
                else if (change == AudioManager.AUDIOFOCUS_GAIN) setHeld(false);
            }
        };

    public static int getState() {
        return state;
    }

    public static long getChannelId() {
        return channelId;
    }

    public static String getName() {
        return name;
    }

    public static boolean isMuted() {
        return muted;
    }

    public static boolean isSpeaker() {
        return speaker;
    }

    public static boolean isDeafened() {
        return deafened;
    }

    public static boolean isHeld() {
        return held;
    }

    /** SystemClock.elapsedRealtime() of the first connection, or 0. */
    public static long getConnectedSince() {
        return connectedSince;
    }

    public static void setObserver(Runnable r) {
        observer = r;
    }

    private static Context context() {
        return Notifications.context;
    }

    private static String text(int id) {
        return context().getString(id);
    }

    private static void changed() {
        if (state != IDLE) CallService.refresh();
        if (observer != null) observer.run();
    }

    /** Join a DM call or a voice channel. Returns an error message, or null. */
    public static String start(long guild, long channel, String title, boolean ringOthers) {
        if (state != IDLE) {
            if (channel == channelId) return null;
            end(null);
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT || !VoiceNative.load()) {
            return text(R.string.call_unsupported);
        }
        Account active = Accounts.getActive();
        if (active == null || !active.gatewayActive()) return text(R.string.call_no_gateway);

        account = active;
        guildId = guild;
        channelId = channel;
        name = title;
        ring = ringOthers;
        sessionId = endpoint = token = null;
        muted = speaker = deafened = held = false;
        rejoining = joinSent = false;
        frontCamera = true;
        connectedSince = 0;
        state = CONNECTING;
        deadline = SystemClock.elapsedRealtime() + 30000;

        context().startService(new Intent(context(), CallService.class));
        main.post(joinStep);
        return null;
    }

    /** Join the channel again after losing the connection. */
    private static void rejoin() {
        if (state == IDLE) return;
        main.removeCallbacks(joinStep);
        main.removeCallbacks(kickCheck);
        disconnect();
        state = RECONNECTING;
        // Failed attempts do not extend the time limit
        if (!rejoining) deadline = SystemClock.elapsedRealtime() + 90000;
        rejoining = true;
        joinSent = false;
        sessionId = endpoint = token = null;
        main.postDelayed(joinStep, 1000);
        changed();
    }

    private static void restartGateway() {
        final GatewayThread old = account.gateway;
        account.startGateway();
        if (old != null) {
            network.execute(new Runnable() {
                public void run() {
                    old.abandon();
                }
            });
        }
    }

    /** The phone switched networks, so both connections have to be made anew. */
    public static void onNetworkChanged() {
        if (state == IDLE) return;
        restartGateway();
        rejoin();
    }

    public static void onGatewayReady(final Account source) {
        main.post(new Runnable() {
            public void run() {
                if (state == IDLE || source != account) return;
                if (sessionId != null) {
                    // A new gateway session does not carry over our voice state
                    rejoin();
                }
                else {
                    joinSent = false;
                    main.removeCallbacks(joinStep);
                    joinStep.run();
                }
            }
        });
    }

    private static void sendVoiceState(final Account target, final long guild, final long channel) {
        final boolean mute = muted || deafened || held;
        final boolean deaf = deafened;
        final boolean video = camera != null;
        network.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject d = new JSONObject();
                    d.put("guild_id", guild != 0 ? Long.toString(guild) : (String) null);
                    d.put("channel_id", channel != 0 ? Long.toString(channel) : (String) null);
                    d.put("self_mute", mute);
                    d.put("self_deaf", deaf);
                    d.put("self_video", video);
                    JSONObject message = new JSONObject();
                    message.put("op", 4);
                    message.put("d", d);
                    GatewayThread gateway = target.gateway;
                    if (gateway != null && gateway.isReady()) gateway.send(message);
                }
                catch (Exception e) {
                    Log.e(TAG, "Failed to update voice state", e);
                }
            }
        });
    }

    public static void onVoiceStateUpdate(final Account source, final JSONObject d) {
        main.post(new Runnable() {
            public void run() {
                if (state == IDLE || source != account) return;
                if (!Long.toString(source.userId).equals(d.getString("user_id", null))) return;

                String channel = d.getString("channel_id", null);
                String session = d.getString("session_id", null);
                if (Long.toString(channelId).equals(channel)) {
                    sessionId = session;
                    connectIfReady();
                }
                else if (sessionId != null && sessionId.equals(session)) {
                    end(text(R.string.call_disconnected));
                }
            }
        });
    }

    public static void onVoiceServerUpdate(final Account source, final JSONObject d) {
        main.post(new Runnable() {
            public void run() {
                if (state == IDLE || source != account) return;
                String guild = d.getString("guild_id", null);
                String channel = d.getString("channel_id", null);
                boolean ours = guildId != 0 ? Long.toString(guildId).equals(guild) :
                    guild == null && (channel == null || Long.toString(channelId).equals(channel));
                if (!ours) return;

                endpoint = d.getString("endpoint", null);
                token = d.getString("token", null);
                // The call moved to another voice server
                if (connection != null) disconnect();
                connectIfReady();
            }
        });
    }

    private static void connectIfReady() {
        if (connection != null || sessionId == null || endpoint == null || token == null) return;
        try {
            final int rate = VoiceAudio.sampleRate();
            final VoiceConnection[] created = new VoiceConnection[1];
            created[0] = new VoiceConnection(rate, endpoint,
                Long.toString(guildId != 0 ? guildId : channelId), channelId,
                Long.toString(account.userId), sessionId, token, new TlsSockets(),
                new VoiceConnection.Listener() {
                    public void onVoiceConnected() {
                        main.post(new Runnable() {
                            public void run() {
                                if (connection == created[0]) connected(rate);
                            }
                        });
                    }

                    public void onVoiceReconnecting() {
                        setReconnecting(created[0], true);
                    }

                    public void onVoiceResumed() {
                        setReconnecting(created[0], false);
                    }

                    public void onVoiceClosed(final String reason, final int action) {
                        main.post(new Runnable() {
                            public void run() {
                                if (connection != created[0]) return;
                                if (action == VoiceConnection.REJOIN) rejoin();
                                else if (action == VoiceConnection.KICKED) {
                                    // Wait in case the call is only moving servers
                                    main.postDelayed(kickCheck, 3000);
                                }
                                else end(reason);
                            }
                        });
                    }
                });
            main.removeCallbacks(kickCheck);
            connection = created[0];
            connection.setMuted(muted || deafened || held);
            connection.start();
        }
        catch (Exception e) {
            Log.e(TAG, "Failed to start voice connection", e);
            end(e.getMessage());
        }
    }

    private static void setReconnecting(final VoiceConnection source, final boolean value) {
        main.post(new Runnable() {
            public void run() {
                if (connection != source || state == CONNECTING) return;
                state = value ? RECONNECTING : CONNECTED;
                changed();
            }
        });
    }

    private static void connected(int rate) {
        main.removeCallbacks(joinStep);
        state = CONNECTED;
        rejoining = false;
        if (connectedSince == 0) {
            connectedSince = SystemClock.elapsedRealtime();
            ((AudioManager) context().getSystemService(Context.AUDIO_SERVICE)).requestAudioFocus(
                focus, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN);
        }
        audio = new VoiceAudio(context(), rate, connection);
        audio.setHeld(held);
        audio.setSilent(deafened || held);
        audio.start(speaker);
        if (ring) {
            ring = false;
            callRequest("/channels/" + channelId + "/call/ring");
        }
        changed();
    }

    private static void callRequest(final String route) {
        final Account target = account != null ? account : Accounts.getActive();
        network.execute(new Runnable() {
            public void run() {
                try {
                    HTTP h = target.createApiRequest("POST", route);
                    h.setHeader("Content-Type", "application/json");
                    h.setData("{\"recipients\":null}");
                    Log.d(TAG, route + " -> HTTP " + h.getResponseCode());
                    h.close();
                }
                catch (Exception e) {
                    Log.w(TAG, "Request failed: " + route, e);
                }
            }
        });
    }

    public static void setMuted(boolean value) {
        muted = value;
        // As in Discord, turning the microphone on also turns the sound back on
        if (!value) deafened = false;
        applyAudioState();
    }

    public static void setDeafened(boolean value) {
        deafened = value;
        applyAudioState();
    }

    private static void setHeld(boolean value) {
        if (held == value) return;
        held = value;
        applyAudioState();
    }

    private static void applyAudioState() {
        if (state == IDLE) return;
        if (connection != null) connection.setMuted(muted || deafened || held);
        if (audio != null) {
            audio.setHeld(held);
            audio.setSilent(deafened || held);
        }
        sendVoiceState(account, guildId, channelId);
        changed();
    }

    public static void setSpeaker(boolean value) {
        speaker = value;
        if (audio != null) audio.setSpeaker(value);
        changed();
    }

    public static boolean isCameraOn() {
        return camera != null;
    }

    public static boolean isSharingScreen() {
        return projection != null;
    }

    public static void setCamera(boolean on) {
        if (!on) {
            if (camera == null) return;
            stopCamera();
            sendVoiceState(account, guildId, channelId);
            changed();
            return;
        }
        if (camera != null || state != CONNECTED || Build.VERSION.SDK_INT < 21) return;
        final VoiceConnection target = connection;
        try {
            final VideoCapture[] created = new VideoCapture[1];
            created[0] = new VideoCapture(640, 480, 24, 1000000, new VideoCapture.Sink() {
                public void onFrame(byte[] data, long timeUs) {
                    target.sendVideo(data, timeUs);
                }

                public void onFailed(final String reason) {
                    main.post(new Runnable() {
                        public void run() {
                            if (camera != created[0]) return;
                            setCamera(false);
                            toast(reason);
                        }
                    });
                }
            });
            camera = created[0];
            camera.startCamera(context(), frontCamera);
            announce(target, camera, true);
            sendVoiceState(account, guildId, channelId);
        }
        catch (Exception e) {
            Log.e(TAG, "Failed to start camera", e);
            stopCamera();
            toast(e.getMessage());
        }
        changed();
    }

    /** Change between the front and back camera while video is on. */
    public static void switchCamera() {
        if (camera == null) return;
        frontCamera = !frontCamera;
        stopCamera();
        setCamera(true);
    }

    private static void announce(final VoiceConnection target, final VideoCapture video,
        final boolean on) {
        network.execute(new Runnable() {
            public void run() {
                try {
                    target.setVideo(on, video.width, video.height, video.fps, video.bitrate);
                }
                catch (IOException e) {
                    Log.w(TAG, "Failed to announce video", e);
                }
            }
        });
    }

    private static void stopCamera() {
        if (camera == null) return;
        camera.stop();
        if (connection != null) announce(connection, camera, false);
        camera = null;
    }

    private static String streamKey() {
        String base = guildId != 0 ? "guild:" + guildId + ":" + channelId : "call:" + channelId;
        return base + ":" + account.userId;
    }

    /** Takes over the projection the user has just allowed. */
    public static void startScreen(MediaProjection source) {
        if (state != CONNECTED || projection != null) {
            source.stop();
            return;
        }
        projection = source;
        screenServerId = null;
        JSONObject d = new JSONObject();
        d.put("type", guildId != 0 ? "guild" : "call");
        d.put("guild_id", guildId != 0 ? Long.toString(guildId) : (String) null);
        d.put("channel_id", Long.toString(channelId));
        d.put("preferred_region", (String) null);
        sendGateway(18, d);
        changed();
    }

    public static void stopScreen() {
        if (projection == null) return;
        MediaProjection source = projection;
        projection = null;
        if (screen != null) screen.stop();
        else source.stop();
        screen = null;
        final VoiceConnection old = screenConnection;
        screenConnection = null;
        if (old != null) {
            network.execute(new Runnable() {
                public void run() {
                    old.close();
                }
            });
        }
        JSONObject d = new JSONObject();
        d.put("stream_key", streamKey());
        sendGateway(19, d);
        changed();
    }

    private static void sendGateway(final int op, final JSONObject d) {
        final Account target = account;
        network.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject message = new JSONObject();
                    message.put("op", op);
                    message.put("d", d);
                    GatewayThread gateway = target.gateway;
                    if (gateway != null && gateway.isReady()) gateway.send(message);
                }
                catch (Exception e) {
                    Log.e(TAG, "Failed to send gateway op " + op, e);
                }
            }
        });
    }

    /** STREAM_CREATE, STREAM_SERVER_UPDATE and STREAM_DELETE. */
    public static void onStream(final Account source, final String event, final JSONObject d) {
        main.post(new Runnable() {
            public void run() {
                if (projection == null || source != account) return;
                if (!streamKey().equals(d.getString("stream_key", null))) return;

                if (event.equals("STREAM_CREATE")) {
                    screenServerId = d.getString("rtc_server_id", null);
                }
                else if (event.equals("STREAM_DELETE")) {
                    stopScreen();
                }
                else {
                    connectScreen(d.getString("endpoint", null), d.getString("token", null));
                }
            }
        });
    }

    private static void connectScreen(String host, String secret) {
        if (screenServerId == null || sessionId == null || host == null || secret == null ||
            screenConnection != null) return;
        try {
            final VoiceConnection[] created = new VoiceConnection[1];
            // The encryption group of a stream is the server ID minus one
            created[0] = new VoiceConnection(VoiceAudio.sampleRate(), host, screenServerId,
                Long.parseLong(screenServerId) - 1, Long.toString(account.userId), sessionId,
                secret, new TlsSockets(), new VoiceConnection.Listener() {
                    public void onVoiceConnected() {
                        main.post(new Runnable() {
                            public void run() {
                                if (screenConnection == created[0]) captureScreen();
                            }
                        });
                    }

                    public void onVoiceReconnecting() {
                    }

                    public void onVoiceResumed() {
                    }

                    public void onVoiceClosed(final String reason, int action) {
                        main.post(new Runnable() {
                            public void run() {
                                if (screenConnection != created[0]) return;
                                stopScreen();
                                toast(reason);
                            }
                        });
                    }
                });
            created[0].setScreenShare();
            screenConnection = created[0];
            screenConnection.start();
        }
        catch (Exception e) {
            Log.e(TAG, "Failed to start screen share", e);
            stopScreen();
            toast(e.getMessage());
        }
    }

    private static void captureScreen() {
        if (screen != null || projection == null) return;
        final VoiceConnection target = screenConnection;
        DisplayMetrics metrics = context().getResources().getDisplayMetrics();
        // Longer side at most 1280, both sides divisible by 16 for the encoder
        float scale = Math.min(1f,
            1280f / Math.max(metrics.widthPixels, metrics.heightPixels));
        int width = (int) (metrics.widthPixels * scale) / 16 * 16;
        int height = (int) (metrics.heightPixels * scale) / 16 * 16;
        try {
            final VideoCapture[] created = new VideoCapture[1];
            created[0] = new VideoCapture(width, height, 24, 2500000, new VideoCapture.Sink() {
                public void onFrame(byte[] data, long timeUs) {
                    target.sendVideo(data, timeUs);
                }

                public void onFailed(final String reason) {
                    main.post(new Runnable() {
                        public void run() {
                            if (screen != created[0]) return;
                            stopScreen();
                            toast(reason);
                        }
                    });
                }
            });
            screen = created[0];
            screen.startScreen(projection, metrics.densityDpi);
            announce(target, screen, true);
        }
        catch (Exception e) {
            Log.e(TAG, "Failed to capture the screen", e);
            stopScreen();
            toast(e.getMessage());
        }
    }

    private static void toast(String message) {
        if (message != null) Toast.makeText(context(), message, Toast.LENGTH_LONG).show();
    }

    private static void disconnect() {
        // Video does not survive leaving or rejoining the call
        stopCamera();
        stopScreen();
        if (audio != null) audio.stop();
        audio = null;
        final VoiceConnection old = connection;
        connection = null;
        if (old != null) {
            network.execute(new Runnable() {
                public void run() {
                    old.close();
                }
            });
        }
    }

    /** Leave the call, optionally telling the user why. */
    public static void end(String reason) {
        if (state == IDLE) return;
        main.removeCallbacks(joinStep);
        main.removeCallbacks(kickCheck);
        disconnect();
        ((AudioManager) context().getSystemService(Context.AUDIO_SERVICE))
            .abandonAudioFocus(focus);
        sendVoiceState(account, guildId, 0);
        state = IDLE;
        channelId = 0;
        context().stopService(new Intent(context(), CallService.class));
        if (reason != null) Toast.makeText(context(), reason, Toast.LENGTH_LONG).show();
        changed();
    }

    /** CALL_CREATE and CALL_UPDATE: show or remove the incoming call. */
    public static void onCall(final Account source, final JSONObject d) {
        main.post(new Runnable() {
            public void run() {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) return;
                long channel = Long.parseLong(d.getString("channel_id"));
                JSONArray ringing = d.getArray("ringing", null);
                if (ringing == null) return;

                boolean forMe = false;
                for (int i = 0; i < ringing.size(); i++) {
                    if (Long.toString(source.userId).equals(ringing.getString(i))) forMe = true;
                }
                if (forMe && !(state != IDLE && channel == channelId)) showIncoming(channel);
                else if (channel == incomingChannel) cancelIncoming();
            }
        });
    }

    public static void onCallDelete(final JSONObject d) {
        main.post(new Runnable() {
            public void run() {
                if (Long.parseLong(d.getString("channel_id")) == incomingChannel) cancelIncoming();
            }
        });
    }

    private static final Runnable ringTimeout = new Runnable() {
        public void run() {
            cancelIncoming();
        }
    };

    private static void showIncoming(long channel) {
        if (incomingChannel == channel) return;
        incomingChannel = channel;

        Intent intent = new Intent(context(), CallActivity.class);
        intent.putExtra("channelId", channel);
        intent.putExtra("incoming", true);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent open = PendingIntent.getActivity(context(), 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT);

        NotificationManager manager =
            (NotificationManager) context().getSystemService(Context.NOTIFICATION_SERVICE);
        Notification.Builder builder = new Notification.Builder(context())
            .setSmallIcon(R.drawable.ic_stat_discofi)
            .setContentTitle(text(R.string.call_incoming))
            .setContentText(text(R.string.call_tap_to_answer))
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setPriority(Notification.PRIORITY_MAX)
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE));
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel calls = new NotificationChannel(INCOMING_CHANNEL,
                text(R.string.call_incoming), NotificationManager.IMPORTANCE_HIGH);
            manager.createNotificationChannel(calls);
            builder.setChannelId(INCOMING_CHANNEL);
        }
        Notification notification = builder.build();
        notification.flags |= Notification.FLAG_INSISTENT | Notification.FLAG_AUTO_CANCEL;
        manager.notify(INCOMING_NOTIFICATION, notification);
        main.postDelayed(ringTimeout, 30000);
    }

    public static void cancelIncoming() {
        incomingChannel = 0;
        main.removeCallbacks(ringTimeout);
        ((NotificationManager) context().getSystemService(Context.NOTIFICATION_SERVICE))
            .cancel(INCOMING_NOTIFICATION);
        changed();
    }

    public static long getIncomingChannelId() {
        return incomingChannel;
    }

    public static void decline(long channel) {
        cancelIncoming();
        callRequest("/channels/" + channel + "/call/stop-ringing");
    }

    /** TLS 1.2 socket with certificate and host name verification. */
    private static class TlsSockets implements VoiceConnection.SocketProvider {
        public Socket connect(String host, int port) throws IOException {
            try {
                Socket plain = new Socket();
                plain.connect(new InetSocketAddress(host, port), 10000);
                SSLSocket socket = (SSLSocket) new TLSSocketFactory()
                    .createSocket(plain, host, port, true);
                socket.setSoTimeout(30000);
                // Sends SNI on Android 4.4, where there is no public API for it
                try {
                    socket.getClass().getMethod("setHostname", String.class).invoke(socket, host);
                }
                catch (Exception e) {
                    Log.d(TAG, "Could not set SNI host name: " + e);
                }
                socket.startHandshake();
                if (!HttpsURLConnection.getDefaultHostnameVerifier()
                    .verify(host, socket.getSession())) {
                    throw new IOException("Certificate does not match " + host);
                }
                return socket;
            }
            catch (IOException e) {
                throw e;
            }
            catch (Exception e) {
                throw new IOException(e.toString());
            }
        }
    }
}
