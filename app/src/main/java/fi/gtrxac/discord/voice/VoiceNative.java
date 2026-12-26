package fi.gtrxac.discord.voice;

/**
 * JNI bindings to libdiscofivoice (see app/src/main/cpp/voice.cpp). A handle
 * must not be used after destroy().
 */
final class VoiceNative {
    private static boolean loaded;

    static synchronized boolean load() {
        if (!loaded) {
            try {
                System.loadLibrary("discofivoice");
                loaded = true;
            }
            catch (UnsatisfiedLinkError e) {
                return false;
            }
        }
        return true;
    }

    static native long opusEncoderNew();
    static native byte[] opusEncode(long handle, short[] pcm960);
    static native void opusEncoderFree(long handle);
    static native long opusDecoderNew();
    static native short[] opusDecode(long handle, byte[] packet);
    static native void opusDecoderFree(long handle);

    static native int maxProtocolVersion();
    static native long create(int sampleRate, String selfUserId, long channelId);
    static native void destroy(long handle);
    static native void setTransportKey(long handle, byte[] key, int ssrc);

    static native void addUser(long handle, String userId);
    static native void removeUser(long handle, String userId);
    static native void sessionInit(long handle, int version);
    static native void sessionReset(long handle);
    static native int sessionVersion(long handle);
    static native void setExternalSender(long handle, byte[] data);
    static native byte[] keyPackage(long handle);
    static native byte[] processProposals(long handle, byte[] proposals);
    static native int processCommit(long handle, byte[] commit);
    static native boolean processWelcome(long handle, byte[] welcome);
    static native void updateReceiver(long handle, String userId, int version);
    static native void updateSender(long handle, int version);

    static native void setVideoSsrc(long handle, int ssrc);
    static native byte[][] encodeVideo(long handle, byte[] frame, int timestamp);
    static native byte[] encodePacket(long handle, short[] pcm);
    static native byte[] silencePacket(long handle);
    static native long packetSsrc(byte[] data, int length);
    static native short[] decodePacket(long handle, byte[] data, int length, String userId);
}
