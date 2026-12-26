package fi.gtrxac.discord.voice;

import android.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.Map;

import cc.nnproject.json.JSON;
import cc.nnproject.json.JSONArray;
import cc.nnproject.json.JSONObject;

/**
 * One connection to a Discord voice server: control WebSocket plus UDP audio.
 */
public class VoiceConnection implements DaveHandler.Sender {
    private static final String TAG = "Voice";
    private static final String MODE = "aead_aes256_gcm_rtpsize";

    /** What the owner can do after the connection ended on its own. */
    public static final int END = 0;
    /** Removed from the call, unless a new voice server is announced shortly. */
    public static final int KICKED = 1;
    /** Join the channel again for a new session. */
    public static final int REJOIN = 2;

    private static final int[] RETRY_DELAYS = {500, 1000, 2000, 4000, 8000};

    public interface Listener {
        /** Keys and transport are ready for the first time. */
        void onVoiceConnected();

        /** The control connection dropped and is being resumed. */
        void onVoiceReconnecting();

        void onVoiceResumed();

        /** The connection ended for a reason other than close(). */
        void onVoiceClosed(String reason, int action);
    }

    public interface SocketProvider {
        Socket connect(String host, int port) throws IOException;
    }

    private final String host;
    private final int port;
    private final String serverId;
    private final String userId;
    private final String sessionId;
    private final String token;
    private final SocketProvider sockets;
    private final Listener listener;
    public final Mixer mixer;

    private final Object lock = new Object();
    private long handle;
    private DaveHandler dave;
    private final Map<Long, String> ssrcUsers = new HashMap<Long, String>();

    private volatile VoiceSocket ws;
    private volatile DatagramSocket udp;
    private volatile boolean closed;
    private volatile boolean muted;
    private volatile long lastSend;
    private volatile int lastSequence = -1;
    private int ssrc;
    private int silenceFrames;
    private int videoSsrc;
    private int rtxSsrc;
    /** Set for the separate connection which carries a screen share. */
    private volatile boolean screenShare;
    private volatile boolean established;
    private volatile int unanswered;
    private int retries;
    private boolean connectedNotified;

    public VoiceConnection(int sampleRate, String endpoint, String serverId, long channelId,
        String userId, String sessionId, String token, SocketProvider sockets,
        Listener listener) throws IOException {
        int colon = endpoint.lastIndexOf(':');
        host = colon < 0 ? endpoint : endpoint.substring(0, colon);
        port = colon < 0 ? 443 : Integer.parseInt(endpoint.substring(colon + 1));
        this.serverId = serverId;
        this.userId = userId;
        this.sessionId = sessionId;
        this.token = token;
        this.sockets = sockets;
        this.listener = listener;
        mixer = new Mixer(sampleRate);

        if (!VoiceNative.load()) throw new IOException("Voice library is missing for this device");
        handle = VoiceNative.create(sampleRate, userId, channelId);
        if (handle == 0) throw new IOException("Could not initialize voice library");
        dave = new DaveHandler(handle, this);
    }

    public void setScreenShare() {
        screenShare = true;
    }

    private static boolean videoSupported() {
        return android.os.Build.VERSION.SDK_INT >= 21;
    }

    public void start() {
        new Thread("voice-control") {
            public void run() {
                String reason = "Connection lost";
                int action = REJOIN;
                try {
                    runControl();
                }
                catch (VoiceSocket.ClosedException e) {
                    reason = describeClose(e.code);
                    action = closeAction(e.code);
                }
                catch (IOException e) {
                    if (!closed) Log.e(TAG, "Voice connection failed", e);
                    reason = e.getMessage() != null ? e.getMessage() : e.toString();
                }
                catch (Exception e) {
                    if (!closed) Log.e(TAG, "Voice connection failed", e);
                    reason = e.getMessage() != null ? e.getMessage() : e.toString();
                    action = END;
                }
                boolean unexpected = !closed;
                close();
                if (unexpected) listener.onVoiceClosed(reason, action);
            }
        }.start();
    }

    private static String describeClose(int code) {
        if (code == 4014) return "Disconnected from the call";
        if (code == 4017) return "The server requires encryption this app could not provide";
        return "Voice server closed the connection (" + code + ")";
    }

    private static int closeAction(int code) {
        if (code == 4014) return KICKED;
        // Unsupported protocol or encryption, rate limit, call ended
        if (code == 4012 || code == 4016 || code == 4017 || code == 4021 || code == 4022) {
            return END;
        }
        return REJOIN;
    }

    /** Close codes after which the same session can be continued. */
    private static boolean resumable(int code) {
        return code < 4000 || code == 4015;
    }

    /** Runs the control connection, resuming it when it drops. */
    private void runControl() throws Exception {
        while (!closed) {
            IOException failure;
            try {
                runSocket();
                return;
            }
            catch (VoiceSocket.ClosedException e) {
                if (!resumable(e.code)) throw e;
                failure = e;
            }
            catch (IOException e) {
                failure = e;
            }
            // Before the session is set up there is nothing to resume
            if (closed || !established || retries == RETRY_DELAYS.length) throw failure;

            Log.w(TAG, "Voice connection dropped, resuming: " + failure);
            VoiceSocket old = ws;
            ws = null;
            if (old != null) old.close();
            if (retries == 0) listener.onVoiceReconnecting();
            Thread.sleep(RETRY_DELAYS[retries++]);
        }
    }

    private void runSocket() throws Exception {
        VoiceSocket socket = new VoiceSocket(sockets.connect(host, port), host, "/?v=8");
        if (closed) {
            socket.close();
            return;
        }
        unanswered = 0;

        JSONObject hello = new JSONObject();
        hello.put("server_id", serverId);
        hello.put("session_id", sessionId);
        hello.put("token", token);
        if (established) {
            hello.put("seq_ack", lastSequence);
        }
        else {
            hello.put("user_id", userId);
            hello.put("max_dave_protocol_version", VoiceNative.maxProtocolVersion());
            if (videoSupported()) {
                JSONObject stream = new JSONObject();
                stream.put("type", screenShare ? "screen" : "video");
                stream.put("rid", "100");
                stream.put("quality", 100);
                JSONArray streams = new JSONArray();
                streams.add(stream);
                hello.put("video", true);
                hello.put("streams", streams);
            }
        }
        // Published only now so that nothing is sent ahead of identify or resume
        socket.send(VoiceSocket.TEXT, envelope(established ? 7 : 0, hello));
        ws = socket;

        while (!closed) {
            VoiceSocket.Message message = socket.receive();
            synchronized (lock) {
                if (closed) return;
                if (message.type == VoiceSocket.BINARY) handleBinary(message.data);
                else handleJson(JSON.getObject(new String(message.data, "UTF-8")));
            }
        }
    }

    private void handleBinary(byte[] data) throws IOException {
        if (data.length < 3) return;
        lastSequence = ((data[0] & 0xff) << 8) | (data[1] & 0xff);
        int op = data[2] & 0xff;
        Log.d(TAG, "Voice binary op " + op);

        if (op == 25) {
            dave.externalSender(slice(data, 3));
        }
        else if (op == 27) {
            dave.proposals(slice(data, 3));
        }
        else if ((op == 29 || op == 30) && data.length >= 5) {
            int transition = ((data[3] & 0xff) << 8) | (data[4] & 0xff);
            if (op == 29) dave.commit(transition, slice(data, 5));
            else dave.welcome(transition, slice(data, 5));
        }
    }

    private static byte[] slice(byte[] data, int from) {
        byte[] result = new byte[data.length - from];
        System.arraycopy(data, from, result, 0, result.length);
        return result;
    }

    private void handleJson(JSONObject message) throws Exception {
        int op = message.getInt("op", -1);
        int seq = message.getInt("seq", -1);
        if (seq >= 0) lastSequence = seq;
        Log.d(TAG, "Voice op " + op);

        if (op == 8) {
            startHeartbeat(message.getObject("d").getInt("heartbeat_interval"));
        }
        else if (op == 2) {
            onReady(message.getObject("d"));
        }
        else if (op == 6) {
            unanswered = 0;
        }
        else if (op == 9) {
            retries = 0;
            listener.onVoiceResumed();
        }
        else if (op == 4) {
            onSessionDescription(message.getObject("d"));
        }
        else if (op == 5) {
            JSONObject d = message.getObject("d");
            ssrcUsers.put(Long.parseLong(d.getString("ssrc")), d.getString("user_id"));
        }
        else if (op == 11) {
            JSONArray ids = message.getObject("d").getArray("user_ids");
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.getString(i);
                if (!id.equals(userId)) dave.addUser(id);
            }
        }
        else if (op == 13) {
            String id = message.getObject("d").getString("user_id");
            dave.removeUser(id);
            ssrcUsers.values().removeAll(java.util.Collections.singleton(id));
        }
        else if (op == 21) {
            JSONObject d = message.getObject("d");
            dave.prepareTransition(d.getInt("transition_id"), d.getInt("protocol_version"));
        }
        else if (op == 22) {
            dave.executeTransition(message.getObject("d").getInt("transition_id"));
        }
        else if (op == 24) {
            JSONObject d = message.getObject("d");
            dave.prepareEpoch(Long.parseLong(d.getString("epoch")), d.getInt("protocol_version"));
        }
    }

    private void onReady(JSONObject d) throws Exception {
        ssrc = (int) Long.parseLong(d.getString("ssrc"));

        JSONArray streams = d.getArray("streams", null);
        if (streams != null && streams.size() > 0) {
            JSONObject stream = streams.getObject(0);
            videoSsrc = (int) stream.getLong("ssrc");
            rtxSsrc = (int) stream.getLong("rtx_ssrc");
        }

        boolean supported = false;
        JSONArray modes = d.getArray("modes");
        for (int i = 0; i < modes.size(); i++) {
            if (MODE.equals(modes.getString(i))) supported = true;
        }
        if (!supported) throw new IOException("Voice server does not offer " + MODE);

        DatagramSocket socket = new DatagramSocket();
        socket.connect(InetAddress.getByName(d.getString("ip")), d.getInt("port"));
        udp = socket;

        // IP discovery: ask the server which address our packets come from
        byte[] request = new byte[74];
        request[1] = 1;
        request[3] = 70;
        request[4] = (byte) (ssrc >>> 24);
        request[5] = (byte) (ssrc >>> 16);
        request[6] = (byte) (ssrc >>> 8);
        request[7] = (byte) ssrc;

        DatagramPacket response = new DatagramPacket(new byte[74], 74);
        socket.setSoTimeout(2000);
        boolean answered = false;
        for (int attempt = 0; attempt < 5 && !answered && !closed; attempt++) {
            socket.send(new DatagramPacket(request, request.length));
            try {
                socket.receive(response);
                answered = response.getLength() == 74 && response.getData()[1] == 2;
            }
            catch (SocketTimeoutException e) {
                Log.d(TAG, "IP discovery timed out, retrying");
            }
        }
        if (!answered) throw new IOException("No answer over UDP (blocked by the network?)");
        socket.setSoTimeout(0);

        byte[] data = response.getData();
        int end = 8;
        while (end < 72 && data[end] != 0) end++;

        JSONObject address = new JSONObject();
        address.put("address", new String(data, 8, end - 8, "US-ASCII"));
        address.put("port", ((data[72] & 0xff) << 8) | (data[73] & 0xff));
        address.put("mode", MODE);

        JSONObject select = new JSONObject();
        select.put("protocol", "udp");
        select.put("data", address);
        if (videoSupported()) {
            JSONArray codecs = new JSONArray();
            JSONObject opus = codec("opus", "audio", 120);
            codecs.add(opus);
            JSONObject h264 = codec("H264", "video", 101);
            h264.put("rtx_payload_type", 102);
            codecs.add(h264);
            select.put("codecs", codecs);
        }
        sendJson(1, select);
    }

    private static JSONObject codec(String name, String type, int payload) {
        JSONObject codec = new JSONObject();
        codec.put("name", name);
        codec.put("type", type);
        codec.put("priority", 1000);
        codec.put("payload_type", payload);
        return codec;
    }

    /** Announce that our video starts or stops. */
    public void setVideo(boolean active, int width, int height, int fps, int bitrate)
        throws IOException {
        if (videoSsrc == 0) throw new IOException("Voice server did not offer video");

        JSONObject resolution = new JSONObject();
        resolution.put("type", "fixed");
        resolution.put("width", width);
        resolution.put("height", height);

        JSONObject stream = new JSONObject();
        stream.put("type", screenShare ? "screen" : "video");
        stream.put("rid", "100");
        stream.put("ssrc", videoSsrc & 0xffffffffL);
        stream.put("rtx_ssrc", rtxSsrc & 0xffffffffL);
        stream.put("active", active);
        stream.put("quality", 100);
        stream.put("max_bitrate", bitrate);
        stream.put("max_framerate", fps);
        stream.put("max_resolution", resolution);
        JSONArray streams = new JSONArray();
        streams.add(stream);

        JSONObject d = new JSONObject();
        d.put("audio_ssrc", ssrc & 0xffffffffL);
        d.put("video_ssrc", active ? videoSsrc & 0xffffffffL : 0L);
        d.put("rtx_ssrc", active ? rtxSsrc & 0xffffffffL : 0L);
        d.put("streams", streams);
        sendJson(12, d);
    }

    /** Send one encoded H.264 frame. Called from the encoder thread. */
    public void sendVideo(byte[] frame, long timeUs) {
        DatagramSocket socket = udp;
        if (socket == null) return;
        byte[][] packets;
        synchronized (lock) {
            if (closed) return;
            // RTP clock for video is 90 kHz
            packets = VoiceNative.encodeVideo(handle, frame, (int) (timeUs * 9 / 100));
        }
        if (packets == null) return;
        try {
            for (int i = 0; i < packets.length; i++) {
                socket.send(new DatagramPacket(packets[i], packets[i].length));
                // Spread out large key frames so that they are not dropped
                if (i % 10 == 9) Thread.sleep(2);
            }
        }
        catch (IOException e) {
            Log.d(TAG, "Failed to send video: " + e);
        }
        catch (InterruptedException ignored) {
        }
    }

    private void onSessionDescription(JSONObject d) throws IOException {
        JSONArray array = d.getArray("secret_key");
        byte[] key = new byte[array.size()];
        for (int i = 0; i < key.length; i++) key[i] = (byte) array.getInt(i);
        VoiceNative.setTransportKey(handle, key, ssrc);

        JSONObject speaking = new JSONObject();
        if (videoSsrc != 0) VoiceNative.setVideoSsrc(handle, videoSsrc);

        speaking.put("speaking", screenShare ? 2 : 1);
        speaking.put("delay", 0);
        speaking.put("ssrc", ssrc & 0xffffffffL);
        sendJson(5, speaking);

        dave.init(d.getInt("dave_protocol_version", 0));
        startReceiver();
        established = true;

        if (!connectedNotified) {
            connectedNotified = true;
            listener.onVoiceConnected();
        }
    }

    private void startHeartbeat(final int interval) {
        final VoiceSocket socket = ws;
        new Thread("voice-heartbeat") {
            public void run() {
                try {
                    while (!closed && ws == socket) {
                        // A dead network often gives no error, only silence
                        if (unanswered >= 3) {
                            Log.w(TAG, "Heartbeats are not answered");
                            socket.close();
                            return;
                        }
                        unanswered++;
                        JSONObject d = new JSONObject();
                        d.put("t", System.currentTimeMillis());
                        d.put("seq_ack", lastSequence);
                        sendJson(3, d);
                        sleep(interval);
                    }
                }
                catch (Exception e) {
                    Log.d(TAG, "Heartbeat stopped: " + e);
                }
            }
        }.start();
    }

    private void startReceiver() {
        final DatagramSocket socket = udp;
        new Thread("voice-receive") {
            public void run() {
                DatagramPacket packet = new DatagramPacket(new byte[4096], 4096);
                while (!closed) {
                    try {
                        packet.setLength(4096);
                        socket.receive(packet);
                    }
                    catch (IOException e) {
                        if (closed || socket.isClosed()) return;
                        // e.g. a transient ICMP error
                        try {
                            sleep(100);
                        }
                        catch (InterruptedException ignored) {
                            return;
                        }
                        continue;
                    }
                    handlePacket(packet.getData(), packet.getLength());
                }
            }
        }.start();
    }

    private void handlePacket(byte[] data, int length) {
        synchronized (lock) {
            if (closed) return;
            long source = VoiceNative.packetSsrc(data, length);
            if (source < 0) return;
            String user = ssrcUsers.get(source);
            if (user == null) return;
            short[] pcm = VoiceNative.decodePacket(handle, data, length, user);
            if (pcm != null) mixer.push(source, pcm);
        }
    }

    /** Send one 20 ms frame of microphone audio. */
    public void sendFrame(short[] pcm) {
        DatagramSocket socket = udp;
        if (socket == null) return;
        byte[] packet = null;

        synchronized (lock) {
            if (closed) return;
            if (!muted) {
                packet = VoiceNative.encodePacket(handle, pcm);
            }
            // After muting send a few silence frames, then only a keepalive
            if (packet == null && (silenceFrames > 0 ||
                System.currentTimeMillis() - lastSend > 5000)) {
                packet = VoiceNative.silencePacket(handle);
                if (silenceFrames > 0) silenceFrames--;
            }
        }
        if (packet == null) return;
        try {
            socket.send(new DatagramPacket(packet, packet.length));
            lastSend = System.currentTimeMillis();
        }
        catch (IOException e) {
            Log.d(TAG, "Failed to send audio: " + e);
        }
    }

    public void setMuted(boolean value) {
        synchronized (lock) {
            muted = value;
            silenceFrames = value ? 5 : 0;
        }
    }

    private static byte[] envelope(int op, JSONObject d) throws IOException {
        JSONObject message = new JSONObject();
        message.put("op", op);
        message.put("d", d);
        return message.build().getBytes("UTF-8");
    }

    public void sendJson(int op, JSONObject d) throws IOException {
        VoiceSocket socket = ws;
        if (socket != null) socket.send(VoiceSocket.TEXT, envelope(op, d));
    }

    public void sendBinary(int op, byte[] data) throws IOException {
        byte[] message = new byte[data.length + 1];
        message[0] = (byte) op;
        System.arraycopy(data, 0, message, 1, data.length);
        VoiceSocket socket = ws;
        if (socket != null) socket.send(VoiceSocket.BINARY, message);
    }

    public void close() {
        closed = true;
        VoiceSocket socket = ws;
        if (socket != null) socket.close();
        DatagramSocket datagram = udp;
        if (datagram != null) datagram.close();
        synchronized (lock) {
            if (handle != 0) {
                VoiceNative.destroy(handle);
                handle = 0;
            }
        }
    }
}
