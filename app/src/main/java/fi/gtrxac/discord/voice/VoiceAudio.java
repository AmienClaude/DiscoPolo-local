package fi.gtrxac.discord.voice;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Process;
import android.util.Log;

import java.util.Arrays;

/** Microphone capture and speaker playback for a call. Requires API 19. */
class VoiceAudio {
    private static final String TAG = "VoiceAudio";

    private final int sampleRate;
    private final VoiceConnection connection;
    private final AudioManager manager;
    private volatile boolean running = true;
    private volatile boolean silent;
    private volatile boolean held;
    private volatile boolean speakerOn;
    private Thread capture;
    private Thread playback;

    /** 48 kHz where the device can record it, otherwise 16 kHz. */
    static int sampleRate() {
        return AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT) > 0 ? 48000 : 16000;
    }

    VoiceAudio(Context context, int sampleRate, VoiceConnection connection) {
        this.sampleRate = sampleRate;
        this.connection = connection;
        manager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    void start(boolean speaker) {
        speakerOn = speaker;
        if (!held) {
            manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            manager.setSpeakerphoneOn(speaker);
        }

        capture = new Thread("voice-capture") {
            public void run() {
                capture();
            }
        };
        playback = new Thread("voice-playback") {
            public void run() {
                play();
            }
        };
        capture.start();
        playback.start();
    }

    void setSpeaker(boolean speaker) {
        speakerOn = speaker;
        if (!held) manager.setSpeakerphoneOn(speaker);
    }

    /** Stop playing what others say. */
    void setSilent(boolean value) {
        silent = value;
    }

    /** Give up the microphone while something else, like a phone call, needs it. */
    void setHeld(boolean value) {
        if (held == value) return;
        held = value;
        if (!value) {
            manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            manager.setSpeakerphoneOn(speakerOn);
        }
    }

    private void capture() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        short[] pcm = new short[sampleRate / 50];
        while (running) {
            if (held) {
                // The connection is muted now and only needs to be kept alive
                connection.sendFrame(pcm);
                pause(20);
                continue;
            }
            try {
                record(pcm);
            }
            catch (Exception e) {
                Log.e(TAG, "Capture failed, retrying", e);
                connection.sendFrame(new short[pcm.length]);
                pause(1000);
            }
        }
    }

    /** Record and send until the call ends or is put on hold. */
    private void record(short[] pcm) {
        int frame = pcm.length;
        AudioRecord record = null;
        AcousticEchoCanceler echo = null;
        try {
            int size = Math.max(frame * 8, AudioRecord.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT));
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
            if (AcousticEchoCanceler.isAvailable()) {
                echo = AcousticEchoCanceler.create(record.getAudioSessionId());
                if (echo != null) echo.setEnabled(true);
            }
            record.startRecording();

            while (running && !held) {
                int filled = 0;
                while (running && filled < frame) {
                    int n = record.read(pcm, filled, frame - filled);
                    if (n <= 0) throw new IllegalStateException("Microphone read failed: " + n);
                    filled += n;
                }
                if (running) connection.sendFrame(pcm);
            }
        }
        finally {
            if (echo != null) echo.release();
            if (record != null) record.release();
        }
    }

    private void play() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        short[] pcm = new short[sampleRate / 50];
        while (running) {
            try {
                playTrack(pcm);
            }
            catch (Exception e) {
                Log.e(TAG, "Playback failed, retrying", e);
                pause(1000);
            }
        }
    }

    private void playTrack(short[] pcm) {
        int frame = pcm.length;
        AudioTrack track = null;
        try {
            int size = Math.max(frame * 8, AudioTrack.getMinBufferSize(sampleRate,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT));
            track = new AudioTrack(AudioManager.STREAM_VOICE_CALL, sampleRate,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, size,
                AudioTrack.MODE_STREAM);
            track.play();

            while (running) {
                // write() blocks, which paces this loop at real time
                connection.mixer.pull(pcm);
                if (silent) Arrays.fill(pcm, (short) 0);
                if (track.write(pcm, 0, frame) < 0) {
                    throw new IllegalStateException("Audio output failed");
                }
            }
        }
        finally {
            if (track != null) track.release();
        }
    }

    private static void pause(int millis) {
        try {
            Thread.sleep(millis);
        }
        catch (InterruptedException ignored) {
        }
    }

    void stop() {
        running = false;
        try {
            if (capture != null) capture.join(500);
            if (playback != null) playback.join(500);
        }
        catch (InterruptedException ignored) {
        }
        manager.setSpeakerphoneOn(false);
        manager.setMode(AudioManager.MODE_NORMAL);
    }
}
