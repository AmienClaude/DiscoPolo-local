package fi.gtrxac.discord.voice;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Mixes the decoded audio of all remote speakers, with a small jitter buffer
 * for each of them.
 */
public class Mixer {
    private static class Source {
        final ArrayDeque<short[]> chunks = new ArrayDeque<short[]>();
        int offset;
        int buffered;
        boolean playing;
    }

    private final Map<Long, Source> sources = new HashMap<Long, Source>();
    private final int prefill;
    private final int limit;

    Mixer(int sampleRate) {
        prefill = sampleRate * 60 / 1000;
        limit = sampleRate * 400 / 1000;
    }

    synchronized void push(long ssrc, short[] pcm) {
        Source s = sources.get(ssrc);
        if (s == null) {
            s = new Source();
            sources.put(ssrc, s);
        }
        s.chunks.add(pcm);
        s.buffered += pcm.length;

        // Keep latency bounded if playback falls behind
        while (s.buffered > limit) {
            short[] dropped = s.chunks.poll();
            s.buffered -= dropped.length - s.offset;
            s.offset = 0;
        }
    }

    /** Fill the buffer with the next samples; silence where nothing is queued. */
    public synchronized void pull(short[] out) {
        int[] sum = new int[out.length];

        for (Iterator<Source> it = sources.values().iterator(); it.hasNext(); ) {
            Source s = it.next();
            if (!s.playing) {
                if (s.buffered < prefill) continue;
                s.playing = true;
            }

            int i = 0;
            while (i < out.length && !s.chunks.isEmpty()) {
                short[] chunk = s.chunks.peek();
                int n = Math.min(out.length - i, chunk.length - s.offset);
                for (int j = 0; j < n; j++) sum[i + j] += chunk[s.offset + j];
                i += n;
                s.offset += n;
                s.buffered -= n;
                if (s.offset == chunk.length) {
                    s.chunks.poll();
                    s.offset = 0;
                }
            }
            if (s.chunks.isEmpty()) s.playing = false;
        }

        for (int i = 0; i < out.length; i++) {
            out[i] = (short) Math.max(-32768, Math.min(32767, sum[i]));
        }
    }
}
