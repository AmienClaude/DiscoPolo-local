package fi.gtrxac.discord.voice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import fi.gtrxac.discord.R;

/** Keeps the process, CPU and Wi-Fi awake while a call is active. */
public class CallService extends Service {
    private static final String CHANNEL = "ongoing_call";

    private static final String MUTE = "mute";
    private static final String DEAFEN = "deafen";
    private static final String HANG_UP = "hangup";
    private static final int NOTIFICATION = 7002;
    // PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, not named in the API before 21
    private static final int PROXIMITY = 32;

    private static CallService instance;

    private PowerManager.WakeLock wakeLock;
    private PowerManager.WakeLock proximityLock;
    private WifiManager.WifiLock wifiLock;
    private BroadcastReceiver networkReceiver;
    private String network;
    private boolean offline;

    /** Update the notification after the call changed. Main thread only. */
    static void refresh() {
        if (instance != null) instance.show();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "discofi:call");
        wakeLock.acquire();
        if (power.isWakeLockLevelSupported(PROXIMITY)) {
            proximityLock = power.newWakeLock(PROXIMITY, "discofi:proximity");
            proximityLock.setReferenceCounted(false);
        }
        WifiManager wifi =
            (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "discofi:call");
        wifiLock.acquire();
        watchNetwork();
    }

    private String activeNetwork() {
        NetworkInfo info = ((ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE))
            .getActiveNetworkInfo();
        if (info == null || !info.isConnected()) return null;
        return info.getType() + ":" + info.getExtraInfo();
    }

    private void watchNetwork() {
        network = activeNetwork();
        networkReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String current = activeNetwork();
                if (current == null) {
                    offline = true;
                }
                else if (offline || (network != null && !current.equals(network))) {
                    offline = false;
                    network = current;
                    CallManager.onNetworkChanged();
                }
                else {
                    network = current;
                }
            }
        };
        registerReceiver(networkReceiver,
            new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (MUTE.equals(action)) {
            CallManager.setMuted(!CallManager.isMuted() && !CallManager.isDeafened());
        }
        else if (DEAFEN.equals(action)) {
            CallManager.setDeafened(!CallManager.isDeafened());
        }
        else if (HANG_UP.equals(action)) {
            CallManager.end(null);
        }

        // A button may be pressed just as the call ends
        if (CallManager.getState() == CallManager.IDLE) stopSelf();
        else show();
        return START_NOT_STICKY;
    }

    private PendingIntent command(int requestCode, String action) {
        return PendingIntent.getService(this, requestCode,
            new Intent(this, CallService.class).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void show() {
        int state = CallManager.getState();
        if (state == CallManager.IDLE) return;

        Intent open = new Intent(this, CallActivity.class);
        open.putExtra("channelId", CallManager.getChannelId());
        open.putExtra("channelName", CallManager.getName());

        String name = CallManager.getName();
        int status = state == CallManager.RECONNECTING ? R.string.call_reconnecting :
            state == CallManager.CONNECTING ? R.string.call_connecting :
            CallManager.isHeld() ? R.string.call_on_hold : R.string.call_ongoing;
        boolean muted = CallManager.isMuted() || CallManager.isDeafened();

        Notification.Builder builder = new Notification.Builder(this)
            .setSmallIcon(R.drawable.ic_stat_discofi)
            .setContentTitle(getString(status))
            .setContentText(name)
            .setOngoing(true)
            .setPriority(Notification.PRIORITY_HIGH)
            .setContentIntent(PendingIntent.getActivity(this, 2, open,
                PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(0, getString(muted ? R.string.call_unmute : R.string.call_mute),
                command(3, MUTE))
            .addAction(0, getString(CallManager.isDeafened() ?
                R.string.call_undeafen : R.string.call_deafen), command(4, DEAFEN))
            .addAction(0, getString(R.string.call_hang_up), command(5, HANG_UP));
        if (Build.VERSION.SDK_INT >= 26) {
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE))
                .createNotificationChannel(new NotificationChannel(CHANNEL,
                    getString(R.string.call_ongoing), NotificationManager.IMPORTANCE_LOW));
            builder.setChannelId(CHANNEL);
        }
        startForeground(NOTIFICATION, builder.build());

        // Turn the screen off while the phone is held to the ear
        if (proximityLock != null) {
            if (state != CallManager.CONNECTING && !CallManager.isSpeaker()) {
                if (!proximityLock.isHeld()) proximityLock.acquire();
            }
            else if (proximityLock.isHeld()) {
                proximityLock.release();
            }
        }
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        unregisterReceiver(networkReceiver);
        if (proximityLock != null && proximityLock.isHeld()) proximityLock.release();
        if (wakeLock.isHeld()) wakeLock.release();
        if (wifiLock.isHeld()) wifiLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
