package fi.gtrxac.discord.voice;

/**
 * IMA ADPCM, 4 bits per sample: 16 kHz speech in about 65 kbit/s. Every frame carries
 * its own starting state, so a skipped frame does no harm. Plain Java, also used on PC.
 */
public final class Adpcm {
    public static final int RATE = 16000;
    /** 20 ms */
    public static final int FRAME = 320;

    private static final int[] INDEX = {-1, -1, -1, -1, 2, 4, 6, 8};
    private static final int[] STEP = {7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28,
        31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190,
        209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
        1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660,
        4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767};

    private int predictor;
    private int index;

    public byte[] encode(short[] pcm) {
        byte[] out = new byte[4 + pcm.length / 2];
        out[0] = (byte) (predictor >> 8);
        out[1] = (byte) predictor;
        out[2] = (byte) index;
        for (int i = 0; i < pcm.length / 2 * 2; i++) {
            int step = STEP[index];
            int diff = pcm[i] - predictor;
            int code = 0;
            if (diff < 0) {
                code = 8;
                diff = -diff;
            }
            if (diff >= step) {
                code |= 4;
                diff -= step;
            }
            if (diff >= step >> 1) {
                code |= 2;
                diff -= step >> 1;
            }
            if (diff >= step >> 2) code |= 1;
            step(code);
            out[4 + i / 2] |= (byte) ((i & 1) == 0 ? code : code << 4);
        }
        return out;
    }

    private void step(int code) {
        int step = STEP[index];
        int delta = step >> 3;
        if ((code & 4) != 0) delta += step;
        if ((code & 2) != 0) delta += step >> 1;
        if ((code & 1) != 0) delta += step >> 2;
        predictor += (code & 8) != 0 ? -delta : delta;
        predictor = Math.max(-32768, Math.min(32767, predictor));
        index = Math.max(0, Math.min(STEP.length - 1, index + INDEX[code & 7]));
    }

    /** Decode a frame starting at offset; null if it is not a valid one. */
    public static short[] decode(byte[] data, int offset) {
        int length = data.length - offset - 4;
        if (length <= 0 || length > FRAME) return null;
        Adpcm state = new Adpcm();
        state.predictor = (short) (((data[offset] & 255) << 8) | (data[offset + 1] & 255));
        state.index = Math.min(STEP.length - 1, data[offset + 2] & 255);
        short[] out = new short[length * 2];
        for (int i = 0; i < out.length; i++) {
            int b = data[offset + 4 + i / 2];
            state.step((i & 1) == 0 ? b & 15 : (b >> 4) & 15);
            out[i] = (short) state.predictor;
        }
        return out;
    }
}
