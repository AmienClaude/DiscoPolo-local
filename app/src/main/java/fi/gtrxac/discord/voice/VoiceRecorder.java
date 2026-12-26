package fi.gtrxac.discord.voice;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/** Records a voice message from the microphone into Ogg Opus. */
public final class VoiceRecorder {
    private static final int MAX_FRAMES = 50 * 60 * 5;  // 5 minutes of 20 ms frames

    public byte[] ogg;
    public byte[] waveform;
    public double seconds;

    private volatile boolean running;
    private Thread thread;

    /** Returns false if the native library or the microphone is unavailable. */
    public boolean start() {
        if (!VoiceNative.load()) return false;
        int min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) return false;
        final AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.MIC, 48000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            Math.max(min, 9600));
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            record.release();
            return false;
        }
        try {
            record.startRecording();
        }
        catch (IllegalStateException e) {
            record.release();
            return false;
        }
        running = true;
        thread = new Thread() {
            public void run() {
                record(record);
            }
        };
        thread.start();
        return true;
    }

    private void record(AudioRecord record) {
        long encoder = VoiceNative.opusEncoderNew();
        List<byte[]> packets = new ArrayList<byte[]>();
        List<Integer> peaks = new ArrayList<Integer>();
        short[] pcm = new short[960];
        try {
            while (running && packets.size() < MAX_FRAMES) {
                int filled = 0;
                while (filled < pcm.length) {
                    int n = record.read(pcm, filled, pcm.length - filled);
                    if (n <= 0) return;
                    filled += n;
                }
                byte[] packet = VoiceNative.opusEncode(encoder, pcm);
                if (packet == null) return;
                packets.add(packet);
                int peak = 0;
                for (short s : pcm) peak = Math.max(peak, Math.abs((int) s));
                peaks.add(peak);
            }
        }
        catch (Exception e) {
            Log.e("VoiceRecorder", "Recording failed", e);
        }
        finally {
            record.release();
            VoiceNative.opusEncoderFree(encoder);
            if (!packets.isEmpty()) {
                ogg = OggOpus.write(packets);
                seconds = packets.size() / 50.0;
                waveform = new byte[Math.min(256, peaks.size())];
                for (int i = 0; i < peaks.size(); i++) {
                    int at = i * waveform.length / peaks.size();
                    int value = Math.min(255, peaks.get(i) / 128);
                    if (value > (waveform[at] & 0xff)) waveform[at] = (byte) value;
                }
            }
        }
    }

    /** Stops and waits for the file to be written. */
    public void stop() {
        running = false;
        try {
            if (thread != null) thread.join(2000);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
