package dp;

import static dp.Json.*;

import fi.gtrxac.discord.voice.Adpcm;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.sound.sampled.*;

/** One call: microphone to the host, everybody else to the speakers. */
final class Voice {
    private static final AudioFormat FORMAT = new AudioFormat(Adpcm.RATE, 16, 1, true, false);

    volatile boolean muted;
    private volatile boolean closed;
    private WebSocket ws;
    private TargetDataLine mic;
    private SourceDataLine speakers;
    /** Waiting samples of each speaker. */
    private final Map<Long, ArrayDeque<short[]>> queues = new ConcurrentHashMap<>();

    Voice(HostApi api, String channel, Consumer<List<String>> people, Runnable ended) throws Exception {
        speakers = AudioSystem.getSourceDataLine(FORMAT);
        speakers.open(FORMAT, Adpcm.FRAME * 2 * 6);
        try {
            mic = AudioSystem.getTargetDataLine(FORMAT);
            mic.open(FORMAT, Adpcm.FRAME * 2 * 6);
        }
        catch (Exception e) {
            mic = null; // listen only
        }
        try {
            ws = api.socket("/voice?channel=" + channel + "&token=" + HostApi.encode(api.token),
                text -> {
                    List<String> names = new ArrayList<>();
                    for (Object u : list(map(parse(text)).get("users"))) {
                        names.add((String) map(u).get("global_name"));
                    }
                    people.accept(names);
                },
                this::received,
                () -> {
                    if (!closed) {
                        close();
                        ended.run();
                    }
                });
        }
        catch (Exception e) {
            close();
            throw e;
        }
        speakers.start();
        new Thread(this::play, "play").start();
        if (mic != null) {
            mic.start();
            new Thread(this::record, "record").start();
        }
    }

    boolean hasMicrophone() { return mic != null; }

    private void received(byte[] data) {
        if (data.length < 13) return;
        short[] pcm = Adpcm.decode(data, 8);
        if (pcm == null) return;
        ArrayDeque<short[]> q = queues.computeIfAbsent(ByteBuffer.wrap(data).getLong(),
            k -> new ArrayDeque<>());
        synchronized (q) {
            q.add(pcm);
            while (q.size() > 15) q.poll();
        }
    }

    private void play() {
        byte[] out = new byte[Adpcm.FRAME * 2];
        while (!closed) {
            int[] sum = new int[Adpcm.FRAME];
            for (ArrayDeque<short[]> q : queues.values()) {
                short[] pcm;
                synchronized (q) { pcm = q.poll(); }
                if (pcm == null) continue;
                for (int i = 0; i < Math.min(pcm.length, sum.length); i++) sum[i] += pcm[i];
            }
            for (int i = 0; i < sum.length; i++) {
                int v = Math.max(-32768, Math.min(32767, sum[i]));
                out[i * 2] = (byte) v;
                out[i * 2 + 1] = (byte) (v >> 8);
            }
            speakers.write(out, 0, out.length); // blocks, which paces the loop
        }
    }

    private void record() {
        byte[] in = new byte[Adpcm.FRAME * 2];
        short[] pcm = new short[Adpcm.FRAME];
        Adpcm encoder = new Adpcm();
        while (!closed) {
            int read = 0;
            while (read < in.length && !closed) read += mic.read(in, read, in.length - read);
            if (closed) break;
            for (int i = 0; i < pcm.length; i++) {
                pcm[i] = (short) ((in[i * 2] & 255) | (in[i * 2 + 1] << 8));
            }
            byte[] frame = muted ? new byte[1] : encoder.encode(pcm);
            try {
                ws.sendBinary(ByteBuffer.wrap(frame), true).join();
            }
            catch (Exception e) {
                break;
            }
        }
    }

    synchronized void close() {
        closed = true;
        if (ws != null) ws.abort();
        if (mic != null) mic.close();
        if (speakers != null) speakers.close();
    }
}
