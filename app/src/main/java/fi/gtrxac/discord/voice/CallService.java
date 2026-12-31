package fi.gtrxac.discord.voice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.util.Vector;

import cc.nnproject.json.JSON;
import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;
import fi.gtrxac.discord.Account;
import fi.gtrxac.discord.Accounts;
import fi.gtrxac.discord.R;

/** The call itself. A foreground service, so that it goes on while other apps are used. */
public class CallService extends Service {
    private static final String TAG = "Call";
    private static final String CHANNEL = "call";
    private static final int NOTIFICATION = 7;

    /** Read by the call screen. */
    static volatile long channelId;
    static volatile String status = "";
    static volatile String people = "";
    static volatile boolean muted;
    static volatile boolean speaker = true;
    private static volatile Call current;

    public IBinder onBind(Intent intent) {
        return null;
    }

    static void setSpeaker(Context c, boolean on) {
        speaker = on;
        ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).setSpeakerphoneOn(on);
    }

    static boolean active() {
        return current != null;
    }

    public int onStartCommand(Intent intent, int flags, int startId) {
        long channel = intent == null ? 0 : intent.getLongExtra("channelId", 0);
        Account account = Accounts.getActive();
        if (channel == 0 || account == null) {
            hangUp(this);
            return START_NOT_STICKY;
        }
        if (current != null && channel == channelId) return START_NOT_STICKY;
        if (current != null) current.close();

        channelId = channel;
        status = "\u0141\u0105czenie\u2026";
        people = "";
        muted = false;
        showNotification(intent.getStringExtra("channelName"));
        current = new Call(account.getApiUrl(), account.token, channel);
        current.start();
        return START_NOT_STICKY;
    }

    static void hangUp(Service or) {
        Call call = current;
        current = null;
        if (call != null) call.close();
        status = "Rozmowa zako\u0144czona";
        people = "";
        or.stopSelf();
    }

    static void hangUp(Context c) {
        Call call = current;
        current = null;
        if (call != null) call.close();
        status = "Rozmowa zako\u0144czona";
        people = "";
        c.stopService(new Intent(c, CallService.class));
    }

    public void onDestroy() {
        Call call = current;
        current = null;
        if (call != null) call.close();
        super.onDestroy();
    }

    private void showNotification(String name) {
        Intent open = new Intent(this, CallActivity.class).putExtra("channelId", channelId)
            .putExtra("channelName", name);
        Notification.Builder builder = new Notification.Builder(this)
            .setSmallIcon(R.drawable.ic_stat_discofi)
            .setContentTitle("Trwa rozmowa")
            .setContentText(name)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 2, open,
                PendingIntent.FLAG_UPDATE_CURRENT));
        if (Build.VERSION.SDK_INT >= 26) {
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE))
                .createNotificationChannel(new NotificationChannel(CHANNEL, "Rozmowy",
                    NotificationManager.IMPORTANCE_LOW));
            builder.setChannelId(CHANNEL);
        }
        startForeground(NOTIFICATION, builder.build());
    }

    private class Call extends Thread {
        private final String apiUrl;
        private final String token;
        private final long channel;
        private volatile boolean closed;
        private Socket socket;
        private VoiceSocket ws;

        Call(String apiUrl, String token, long channel) {
            this.apiUrl = apiUrl;
            this.token = token;
            this.channel = channel;
        }

        void close() {
            closed = true;
            final Socket s = socket;
            if (s != null) {
                try {
                    s.close();
                }
                catch (Exception e) {
                    Log.d(TAG, "Close: " + e);
                }
            }
        }

        public void run() {
            AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            PowerManager.WakeLock cpu = ((PowerManager) getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "discopolo:call");
            WifiManager.WifiLock wifi = ((WifiManager) getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE))
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "discopolo:call");
            AudioTrack track = null;
            Thread microphone = null;
            try {
                cpu.acquire();
                wifi.acquire();
                URI uri = new URI(apiUrl);
                int port = uri.getPort() < 0 ? 80 : uri.getPort();
                socket = new Socket();
                socket.connect(new InetSocketAddress(uri.getHost(), port), 10000);
                socket.setTcpNoDelay(true);
                ws = new VoiceSocket(socket, uri.getHost() + ":" + port, "/voice?channel=" +
                    channel + "&token=" + URLEncoder.encode(token, "UTF-8"), null);
                if (closed) return;

                audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
                audio.setSpeakerphoneOn(speaker);
                int size = Math.max(Adpcm.FRAME * 8, AudioTrack.getMinBufferSize(Adpcm.RATE,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT));
                track = new AudioTrack(AudioManager.STREAM_VOICE_CALL, Adpcm.RATE,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, size,
                    AudioTrack.MODE_STREAM);
                track.play();
                final Mixer mixer = new Mixer(Adpcm.RATE);
                startPlayback(track, mixer);
                microphone = startMicrophone();
                status = "Po\u0142\u0105czono";

                while (!closed) {
                    VoiceSocket.Message message = ws.receive();
                    if (message.type == VoiceSocket.TEXT) {
                        JSONArray users = JSON.getObject(new String(message.data, "UTF-8"))
                            .getArray("users");
                        StringBuffer names = new StringBuffer();
                        for (int i = 0; i < users.size(); i++) {
                            JSONObject user = users.getObject(i);
                            names.append("\u25CF ").append(user.getString("global_name", "?"))
                                .append('\n');
                        }
                        people = names.toString();
                    }
                    else if (message.data.length > 12) {
                        long user = 0;
                        for (int i = 0; i < 8; i++) user = (user << 8) | (message.data[i] & 255);
                        short[] pcm = Adpcm.decode(message.data, 8);
                        if (pcm != null) mixer.push(user, pcm);
                    }
                }
            }
            catch (Exception e) {
                if (!closed) Log.e(TAG, "Call failed", e);
            }
            finally {
                boolean ownEnd = !closed;
                close();
                if (microphone != null) {
                    try {
                        microphone.join(1000);
                    }
                    catch (InterruptedException ignored) {
                    }
                }
                if (track != null) track.release();
                if (cpu.isHeld()) cpu.release();
                if (wifi.isHeld()) wifi.release();
                if (current == this || current == null) audio.setMode(AudioManager.MODE_NORMAL);
                if (ownEnd && current == this) {
                    hangUp(CallService.this);
                    status = "Po\u0142\u0105czenie przerwane";
                }
            }
        }

        private void startPlayback(final AudioTrack track, final Mixer mixer) {
            new Thread() {
                public void run() {
                    short[] out = new short[Adpcm.FRAME];
                    try {
                        // write() blocks, which paces this loop
                        while (!closed) {
                            mixer.pull(out);
                            track.write(out, 0, out.length);
                        }
                    }
                    catch (IllegalStateException e) {
                        Log.d(TAG, "Playback stopped: " + e);
                    }
                }
            }.start();
        }

        private Thread startMicrophone() {
            Thread thread = new Thread() {
                public void run() {
                    int size = Math.max(Adpcm.FRAME * 8, AudioRecord.getMinBufferSize(Adpcm.RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT));
                    AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        Adpcm.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
                    AcousticEchoCanceler echo = null;
                    try {
                        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                            status = "Mikrofon niedost\u0119pny \u2014 tylko s\u0142uchasz";
                            return;
                        }
                        if (AcousticEchoCanceler.isAvailable()) {
                            echo = AcousticEchoCanceler.create(record.getAudioSessionId());
                            if (echo != null) echo.setEnabled(true);
                        }
                        record.startRecording();
                        Adpcm encoder = new Adpcm();
                        short[] pcm = new short[Adpcm.FRAME];
                        int filled = 0;
                        while (!closed) {
                            int read = record.read(pcm, filled, pcm.length - filled);
                            if (read <= 0) break;
                            filled += read;
                            if (filled < pcm.length) continue;
                            filled = 0;
                            if (!muted) ws.send(VoiceSocket.BINARY, encoder.encode(pcm));
                            // Keep the connection alive while muted
                            else ws.send(VoiceSocket.BINARY, new byte[1]);
                        }
                    }
                    catch (Exception e) {
                        if (!closed) Log.e(TAG, "Microphone failed", e);
                    }
                    finally {
                        if (echo != null) echo.release();
                        record.release();
                    }
                }
            };
            thread.start();
            return thread;
        }
    }
}
