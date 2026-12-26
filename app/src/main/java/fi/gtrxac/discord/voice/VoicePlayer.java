package fi.gtrxac.discord.voice;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;

import java.util.List;

import fi.gtrxac.bluewap.http.HTTP;

/** Plays one voice message at a time (Android before 5.0 has no Ogg Opus player). */
public final class VoicePlayer {
    private static Thread current;
    private static String currentUrl;

    /** Starts playing the URL, or stops if it is already playing. */
    public static synchronized void toggle(final String url) {
        boolean wasPlaying = current != null && current.isAlive() && url.equals(currentUrl);
        stop();
        if (wasPlaying || !VoiceNative.load()) return;

        currentUrl = url;
        current = new Thread() {
            public void run() {
                play(url);
            }
        };
        current.start();
    }

    public static synchronized void stop() {
        if (current != null) current.interrupt();
        current = null;
    }

    private static void play(String url) {
        long decoder = 0;
        AudioTrack track = null;
        try {
            HTTP request = HTTP.createRequest("GET", url);
            if (request.getResponseCode() != 200) {
                request.close();
                return;
            }
            List<byte[]> packets = OggOpus.read(request.getResponseBytes());

            int min = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack(AudioManager.STREAM_MUSIC, 48000,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(min, 9600), AudioTrack.MODE_STREAM);
            track.play();
            decoder = VoiceNative.opusDecoderNew();

            for (byte[] packet : packets) {
                if (isInterrupted()) return;
                short[] pcm = VoiceNative.opusDecode(decoder, packet);
                if (pcm != null) track.write(pcm, 0, pcm.length);
            }
            // let the buffered tail play out
            Thread.sleep(300);
        }
        catch (InterruptedException e) {
            // stopped by the user
        }
        catch (Exception e) {
            Log.e("VoicePlayer", "Failed to play voice message", e);
        }
        finally {
            if (track != null) track.release();
            if (decoder != 0) VoiceNative.opusDecoderFree(decoder);
        }
    }

    private static boolean isInterrupted() {
        return Thread.currentThread().isInterrupted();
    }
}
