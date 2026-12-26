// Native part of voice calls: DAVE (libdave), Discord transport encryption
// (aead_aes256_gcm_rtpsize), Opus and RTP packet handling.
#include <jni.h>
#include <string.h>

#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <vector>

#include <dave/dave.h>
#include <openssl/evp.h>
#include <openssl/rand.h>
#include <opus.h>

#ifdef __ANDROID__
#include <android/log.h>
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "VoiceNative", __VA_ARGS__)
#else
#include <cstdio>
#define LOGW(...) (fprintf(stderr, __VA_ARGS__), fprintf(stderr, "\n"))
#endif

namespace {

const size_t RTP_HEADER = 12;
const size_t TAG = 16;
const size_t NONCE_SUFFIX = 4;
const uint8_t OPUS_PAYLOAD_TYPE = 0x78;
const uint8_t H264_PAYLOAD_TYPE = 101;
// Largest H.264 payload of one packet, leaves room for headers within the MTU
const size_t MAX_VIDEO_PAYLOAD = 1150;
const uint8_t SILENCE[3] = {0xF8, 0xFF, 0xFE};

// Decoding state of one remote audio stream
struct Stream {
    OpusDecoder* decoder = nullptr;
    bool started = false;
    uint16_t lastSequence = 0;
};

struct Core {
    std::mutex lock;
    int sampleRate = 48000;
    int frameSize = 960;
    uint64_t channelId = 0;
    std::string selfId;

    DAVESessionHandle session = nullptr;
    DAVEEncryptorHandle encryptor = nullptr;
    std::map<std::string, DAVEDecryptorHandle> decryptors;
    std::set<std::string> users;

    OpusEncoder* encoder = nullptr;
    std::map<uint32_t, Stream> streams;

    uint8_t key[32] = {0};
    bool haveKey = false;
    uint32_t ssrc = 0;
    uint16_t sequence = 0;
    uint32_t timestamp = 0;
    uint32_t nonce = 0;
    uint32_t videoSsrc = 0;
    uint16_t videoSequence = 0;

    ~Core() {
        for (auto& d : decryptors) daveDecryptorDestroy(d.second);
        for (auto& s : streams) opus_decoder_destroy(s.second.decoder);
        if (encryptor) daveEncryptorDestroy(encryptor);
        if (session) daveSessionDestroy(session);
        if (encoder) opus_encoder_destroy(encoder);
    }

    DAVEDecryptorHandle decryptorFor(const std::string& userId) {
        auto it = decryptors.find(userId);
        if (it != decryptors.end()) return it->second;
        DAVEDecryptorHandle d = daveDecryptorCreate();
        decryptors[userId] = d;
        return d;
    }
};

void onMlsFailure(const char* source, const char* reason, void*) {
    LOGW("MLS failure in %s: %s", source, reason);
}

void onLog(DAVELoggingSeverity severity, const char*, int, const char* message) {
    // libdave is very chatty below this level
    if (severity >= DAVE_LOGGING_SEVERITY_ERROR) LOGW("libdave: %s", message);
}

std::string toString(JNIEnv* env, jstring s) {
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string result(chars);
    env->ReleaseStringUTFChars(s, chars);
    return result;
}

std::vector<uint8_t> toVector(JNIEnv* env, jbyteArray a, jsize length) {
    std::vector<uint8_t> result(length);
    if (length > 0) env->GetByteArrayRegion(a, 0, length, reinterpret_cast<jbyte*>(result.data()));
    return result;
}

std::vector<uint8_t> toVector(JNIEnv* env, jbyteArray a) {
    return toVector(env, a, env->GetArrayLength(a));
}

jbyteArray toArray(JNIEnv* env, const uint8_t* data, size_t length) {
    jbyteArray result = env->NewByteArray(static_cast<jsize>(length));
    if (result && length) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(length),
            reinterpret_cast<const jbyte*>(data));
    }
    return result;
}

bool gcm(bool encrypt, const uint8_t* key, const uint8_t* iv, const uint8_t* aad, size_t aadLength,
    const uint8_t* in, size_t length, uint8_t* out, uint8_t* tag) {
    EVP_CIPHER_CTX* ctx = EVP_CIPHER_CTX_new();
    if (!ctx) return false;
    int n = 0;
    uint8_t empty[16];
    bool ok = EVP_CipherInit_ex(ctx, EVP_aes_256_gcm(), nullptr, key, iv, encrypt ? 1 : 0) == 1 &&
        EVP_CipherUpdate(ctx, nullptr, &n, aad, static_cast<int>(aadLength)) == 1 &&
        EVP_CipherUpdate(ctx, out, &n, in, static_cast<int>(length)) == 1;
    if (ok && !encrypt) ok = EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_TAG, TAG, tag) == 1;
    if (ok) ok = EVP_CipherFinal_ex(ctx, empty, &n) == 1;
    if (ok && encrypt) ok = EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_GET_TAG, TAG, tag) == 1;
    EVP_CIPHER_CTX_free(ctx);
    return ok;
}

void put16(uint8_t* p, uint16_t v) { p[0] = v >> 8; p[1] = v & 0xff; }
void put32(uint8_t* p, uint32_t v) { put16(p, v >> 16); put16(p + 2, v & 0xffff); }
uint16_t get16(const uint8_t* p) { return static_cast<uint16_t>((p[0] << 8) | p[1]); }
uint32_t get32(const uint8_t* p) { return (static_cast<uint32_t>(get16(p)) << 16) | get16(p + 2); }

// RTP header + transport encrypted payload + tag + nonce
std::vector<uint8_t> sealRtp(Core* c, uint8_t type, uint16_t sequence, uint32_t timestamp,
    uint32_t ssrc, const uint8_t* payload, size_t length) {
    std::vector<uint8_t> packet(RTP_HEADER + length + TAG + NONCE_SUFFIX);
    packet[0] = 0x80;
    packet[1] = type;
    put16(&packet[2], sequence);
    put32(&packet[4], timestamp);
    put32(&packet[8], ssrc);

    uint8_t iv[12] = {0};
    put32(iv, c->nonce++);
    memcpy(&packet[packet.size() - NONCE_SUFFIX], iv, NONCE_SUFFIX);

    if (!gcm(true, c->key, iv, packet.data(), RTP_HEADER, payload, length, &packet[RTP_HEADER],
            &packet[RTP_HEADER + length])) {
        packet.clear();
    }
    return packet;
}

std::vector<uint8_t> seal(Core* c, const uint8_t* payload, size_t length) {
    std::vector<uint8_t> packet = sealRtp(c, OPUS_PAYLOAD_TYPE, c->sequence++, c->timestamp,
        c->ssrc, payload, length);
    c->timestamp += 960;  // RTP clock for Opus is always 48 kHz
    return packet;
}

// RFC 6184: one NAL unit per packet, or FU-A fragments for large ones
void packetizeNal(Core* c, const uint8_t* nal, size_t length, uint32_t timestamp, bool last,
    std::vector<std::vector<uint8_t>>& out) {
    if (length == 0) return;
    if (length <= MAX_VIDEO_PAYLOAD) {
        out.push_back(sealRtp(c, H264_PAYLOAD_TYPE | (last ? 0x80 : 0), c->videoSequence++,
            timestamp, c->videoSsrc, nal, length));
        return;
    }
    size_t offset = 1;
    while (offset < length) {
        size_t n = length - offset;
        if (n > MAX_VIDEO_PAYLOAD - 2) n = MAX_VIDEO_PAYLOAD - 2;
        bool end = offset + n == length;
        std::vector<uint8_t> fragment(n + 2);
        fragment[0] = (nal[0] & 0xe0) | 28;
        fragment[1] = (nal[0] & 0x1f) | (offset == 1 ? 0x80 : 0) | (end ? 0x40 : 0);
        memcpy(&fragment[2], nal + offset, n);
        out.push_back(sealRtp(c, H264_PAYLOAD_TYPE | (end && last ? 0x80 : 0), c->videoSequence++,
            timestamp, c->videoSsrc, fragment.data(), fragment.size()));
        offset += n;
    }
}

// Offset of the next 00 00 01 start code, or length if there is none
size_t startCode(const uint8_t* data, size_t length, size_t from) {
    for (size_t i = from; i + 3 <= length; i++) {
        if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) return i;
    }
    return length;
}

Core* core(jlong handle) { return reinterpret_cast<Core*>(handle); }

}  // namespace

#define NATIVE(type, name) \
    extern "C" JNIEXPORT type JNICALL Java_fi_gtrxac_discord_voice_VoiceNative_##name
#define LOCKED \
    Core* c = core(handle); \
    std::lock_guard<std::mutex> guard(c->lock)

NATIVE(jint, maxProtocolVersion)(JNIEnv*, jclass) {
    return daveMaxSupportedProtocolVersion();
}

NATIVE(jlong, create)(JNIEnv* env, jclass, jint sampleRate, jstring selfId, jlong channelId) {
    std::unique_ptr<Core> c(new Core());
    c->sampleRate = sampleRate;
    c->frameSize = sampleRate / 50;
    c->selfId = toString(env, selfId);
    c->channelId = static_cast<uint64_t>(channelId);
    daveSetLogSinkCallback(onLog);
    c->session = daveSessionCreate(nullptr, "", onMlsFailure, nullptr);
    c->encryptor = daveEncryptorCreate();

    int error = 0;
    c->encoder = opus_encoder_create(sampleRate, 1, OPUS_APPLICATION_VOIP, &error);
    if (!c->session || !c->encryptor || error != OPUS_OK) return 0;
    opus_encoder_ctl(c->encoder, OPUS_SET_BITRATE(32000));
    opus_encoder_ctl(c->encoder, OPUS_SET_COMPLEXITY(5));
    opus_encoder_ctl(c->encoder, OPUS_SET_INBAND_FEC(1));
    opus_encoder_ctl(c->encoder, OPUS_SET_PACKET_LOSS_PERC(5));

    RAND_bytes(reinterpret_cast<uint8_t*>(&c->sequence), sizeof(c->sequence));
    RAND_bytes(reinterpret_cast<uint8_t*>(&c->timestamp), sizeof(c->timestamp));
    return reinterpret_cast<jlong>(c.release());
}

NATIVE(void, destroy)(JNIEnv*, jclass, jlong handle) {
    delete core(handle);
}

NATIVE(void, setTransportKey)(JNIEnv* env, jclass, jlong handle, jbyteArray key, jint ssrc) {
    LOCKED;
    std::vector<uint8_t> k = toVector(env, key);
    if (k.size() != sizeof(c->key)) return;
    memcpy(c->key, k.data(), sizeof(c->key));
    c->haveKey = true;
    c->ssrc = static_cast<uint32_t>(ssrc);
    c->nonce = 0;
    daveEncryptorAssignSsrcToCodec(c->encryptor, c->ssrc, DAVE_CODEC_OPUS);
}

NATIVE(void, addUser)(JNIEnv* env, jclass, jlong handle, jstring userId) {
    LOCKED;
    std::string id = toString(env, userId);
    c->users.insert(id);
    daveSessionAddRecognizedUser(c->session, id.c_str());
}

NATIVE(void, removeUser)(JNIEnv* env, jclass, jlong handle, jstring userId) {
    LOCKED;
    std::string id = toString(env, userId);
    c->users.erase(id);
    daveSessionRemoveRecognizedUser(c->session, id.c_str());
    auto it = c->decryptors.find(id);
    if (it != c->decryptors.end()) {
        daveDecryptorDestroy(it->second);
        c->decryptors.erase(it);
    }
}

NATIVE(void, sessionInit)(JNIEnv*, jclass, jlong handle, jint version) {
    LOCKED;
    daveSessionInit(c->session, static_cast<uint16_t>(version), c->channelId, c->selfId.c_str());
}

NATIVE(void, sessionReset)(JNIEnv*, jclass, jlong handle) {
    LOCKED;
    daveSessionReset(c->session);
}

NATIVE(jint, sessionVersion)(JNIEnv*, jclass, jlong handle) {
    LOCKED;
    return daveSessionGetProtocolVersion(c->session);
}

NATIVE(void, setExternalSender)(JNIEnv* env, jclass, jlong handle, jbyteArray data) {
    LOCKED;
    std::vector<uint8_t> v = toVector(env, data);
    daveSessionSetExternalSender(c->session, v.data(), v.size());
}

NATIVE(jbyteArray, keyPackage)(JNIEnv* env, jclass, jlong handle) {
    LOCKED;
    uint8_t* data = nullptr;
    size_t length = 0;
    daveSessionGetMarshalledKeyPackage(c->session, &data, &length);
    jbyteArray result = length ? toArray(env, data, length) : nullptr;
    daveFree(data);
    return result;
}

NATIVE(jbyteArray, processProposals)(JNIEnv* env, jclass, jlong handle, jbyteArray proposals) {
    LOCKED;
    std::vector<uint8_t> v = toVector(env, proposals);
    uint8_t* data = nullptr;
    size_t length = 0;
    daveSessionProcessProposals(c->session, v.data(), v.size(), &data, &length);
    jbyteArray result = length ? toArray(env, data, length) : nullptr;
    daveFree(data);
    return result;
}

// 0 = joined the new epoch, 1 = ignored, 2 = failed
NATIVE(jint, processCommit)(JNIEnv* env, jclass, jlong handle, jbyteArray commit) {
    LOCKED;
    std::vector<uint8_t> v = toVector(env, commit);
    DAVECommitResultHandle r = daveSessionProcessCommit(c->session, v.data(), v.size());
    if (!r) return 2;
    int result = daveCommitResultIsIgnored(r) ? 1 : daveCommitResultIsFailed(r) ? 2 : 0;
    daveCommitResultDestroy(r);
    return result;
}

NATIVE(jboolean, processWelcome)(JNIEnv* env, jclass, jlong handle, jbyteArray welcome) {
    LOCKED;
    std::vector<uint8_t> v = toVector(env, welcome);
    DAVEWelcomeResultHandle r = daveSessionProcessWelcome(c->session, v.data(), v.size());
    if (!r) return JNI_FALSE;
    daveWelcomeResultDestroy(r);
    return JNI_TRUE;
}

// Switch decryption of one remote user to the given protocol version
NATIVE(void, updateReceiver)(JNIEnv* env, jclass, jlong handle, jstring userId, jint version) {
    LOCKED;
    std::string id = toString(env, userId);
    DAVEDecryptorHandle d = c->decryptorFor(id);
    if (version == 0) {
        daveDecryptorTransitionToPassthroughMode(d, true);
        return;
    }
    DAVEKeyRatchetHandle ratchet = daveSessionGetKeyRatchet(c->session, id.c_str());
    if (ratchet) {
        daveDecryptorTransitionToKeyRatchet(d, ratchet);
        daveDecryptorTransitionToPassthroughMode(d, false);
        daveKeyRatchetDestroy(ratchet);
    }
}

// Switch encryption of our own audio to the given protocol version
NATIVE(void, updateSender)(JNIEnv*, jclass, jlong handle, jint version) {
    LOCKED;
    if (version == 0) {
        daveEncryptorSetPassthroughMode(c->encryptor, true);
        return;
    }
    DAVEKeyRatchetHandle ratchet = daveSessionGetKeyRatchet(c->session, c->selfId.c_str());
    // Without a ratchet the encryptor refuses to encrypt, so nothing is sent
    daveEncryptorSetKeyRatchet(c->encryptor, ratchet);
    daveEncryptorSetPassthroughMode(c->encryptor, false);
    if (ratchet) daveKeyRatchetDestroy(ratchet);
}

NATIVE(void, setVideoSsrc)(JNIEnv*, jclass, jlong handle, jint ssrc) {
    LOCKED;
    c->videoSsrc = static_cast<uint32_t>(ssrc);
    daveEncryptorAssignSsrcToCodec(c->encryptor, c->videoSsrc, DAVE_CODEC_H264);
}

// One Annex B H.264 access unit to UDP packets, or null if keys are not ready
NATIVE(jobjectArray, encodeVideo)(JNIEnv* env, jclass, jlong handle, jbyteArray data,
    jint timestamp) {
    LOCKED;
    if (!c->haveKey || !c->videoSsrc) return nullptr;
    std::vector<uint8_t> in = toVector(env, data);
    if (in.empty()) return nullptr;

    // DAVE encrypts whole frames, before they are split into packets
    std::vector<uint8_t> frame(
        daveEncryptorGetMaxCiphertextByteSize(c->encryptor, DAVE_MEDIA_TYPE_VIDEO, in.size()) + 256);
    size_t written = 0;
    if (daveEncryptorEncrypt(c->encryptor, DAVE_MEDIA_TYPE_VIDEO, c->videoSsrc, in.data(),
            in.size(), frame.data(), frame.size(), &written) != DAVE_ENCRYPTOR_RESULT_CODE_SUCCESS) {
        return nullptr;
    }

    std::vector<std::vector<uint8_t>> packets;
    size_t position = startCode(frame.data(), written, 0);
    while (position < written) {
        size_t begin = position + 3;
        size_t next = startCode(frame.data(), written, begin);
        size_t end = next;
        // The zero of a following 4 byte start code is not part of this unit
        if (next < written && end > begin && frame[end - 1] == 0) end--;
        packetizeNal(c, &frame[begin], end - begin, static_cast<uint32_t>(timestamp),
            next == written, packets);
        position = next;
    }

    jclass type = env->FindClass("[B");
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(packets.size()), type, nullptr);
    if (!result) return nullptr;
    for (size_t i = 0; i < packets.size(); i++) {
        jbyteArray packet = toArray(env, packets[i].data(), packets[i].size());
        env->SetObjectArrayElement(result, static_cast<jsize>(i), packet);
        env->DeleteLocalRef(packet);
    }
    return result;
}

// One 20 ms PCM frame to a ready-to-send UDP packet, or null if keys are not ready
NATIVE(jbyteArray, encodePacket)(JNIEnv* env, jclass, jlong handle, jshortArray pcm) {
    LOCKED;
    if (!c->haveKey || env->GetArrayLength(pcm) < c->frameSize) return nullptr;
    std::vector<jshort> samples(c->frameSize);
    env->GetShortArrayRegion(pcm, 0, c->frameSize, samples.data());

    uint8_t opus[1275];
    int n = opus_encode(c->encoder, samples.data(), c->frameSize, opus, sizeof(opus));
    if (n <= 0) return nullptr;

    std::vector<uint8_t> frame(
        daveEncryptorGetMaxCiphertextByteSize(c->encryptor, DAVE_MEDIA_TYPE_AUDIO, n) + 64);
    size_t written = 0;
    if (daveEncryptorEncrypt(c->encryptor, DAVE_MEDIA_TYPE_AUDIO, c->ssrc, opus, n, frame.data(),
            frame.size(), &written) != DAVE_ENCRYPTOR_RESULT_CODE_SUCCESS) {
        return nullptr;
    }
    std::vector<uint8_t> packet = seal(c, frame.data(), written);
    return packet.empty() ? nullptr : toArray(env, packet.data(), packet.size());
}

NATIVE(jbyteArray, silencePacket)(JNIEnv* env, jclass, jlong handle) {
    LOCKED;
    if (!c->haveKey) return nullptr;
    std::vector<uint8_t> packet = seal(c, SILENCE, sizeof(SILENCE));
    return packet.empty() ? nullptr : toArray(env, packet.data(), packet.size());
}

// SSRC of a received audio packet, or -1 if it is not one
NATIVE(jlong, packetSsrc)(JNIEnv* env, jclass, jbyteArray data, jint length) {
    if (length < static_cast<jint>(RTP_HEADER)) return -1;
    uint8_t h[RTP_HEADER];
    env->GetByteArrayRegion(data, 0, RTP_HEADER, reinterpret_cast<jbyte*>(h));
    if ((h[0] >> 6) != 2 || (h[1] & 0x7f) != OPUS_PAYLOAD_TYPE) return -1;
    return get32(&h[8]);
}

// Decrypt and decode a received packet of a known user. Null if it can't be played.
NATIVE(jshortArray, decodePacket)(JNIEnv* env, jclass, jlong handle, jbyteArray data, jint length,
    jstring userId) {
    LOCKED;
    if (!c->haveKey || length < 0 || length > env->GetArrayLength(data)) return nullptr;
    std::vector<uint8_t> packet = toVector(env, data, length);
    if (packet.size() < RTP_HEADER + TAG + NONCE_SUFFIX) return nullptr;

    // In the "rtpsize" modes the CSRC list and the 4 byte extension header are
    // authenticated but not encrypted; the extension body is encrypted
    size_t header = RTP_HEADER + 4 * (packet[0] & 0x0f);
    size_t extension = 0;
    if (packet[0] & 0x10) {
        if (packet.size() < header + 4) return nullptr;
        extension = 4 * static_cast<size_t>(get16(&packet[header + 2]));
        header += 4;
    }
    if (packet.size() < header + TAG + NONCE_SUFFIX) return nullptr;
    size_t encrypted = packet.size() - header - TAG - NONCE_SUFFIX;

    uint8_t iv[12] = {0};
    memcpy(iv, &packet[packet.size() - NONCE_SUFFIX], NONCE_SUFFIX);
    std::vector<uint8_t> plain(encrypted + 1);
    if (!gcm(false, c->key, iv, packet.data(), header, &packet[header], encrypted, plain.data(),
            &packet[header + encrypted])) {
        return nullptr;
    }
    size_t end = encrypted;
    if ((packet[0] & 0x20) && end > 0) {
        if (plain[end - 1] > end) return nullptr;
        end -= plain[end - 1];
    }
    if (end <= extension) return nullptr;

    uint32_t ssrc = get32(&packet[8]);
    uint16_t sequence = get16(&packet[2]);
    Stream& stream = c->streams[ssrc];
    if (!stream.decoder) {
        int error = 0;
        stream.decoder = opus_decoder_create(c->sampleRate, 1, &error);
        if (error != OPUS_OK) {
            c->streams.erase(ssrc);
            return nullptr;
        }
    }
    // Drop late and duplicated packets
    if (stream.started && static_cast<int16_t>(sequence - stream.lastSequence) <= 0) return nullptr;

    std::string id = toString(env, userId);
    DAVEDecryptorHandle d = c->decryptorFor(id);
    size_t inLength = end - extension;
    std::vector<uint8_t> opus(
        daveDecryptorGetMaxPlaintextByteSize(d, DAVE_MEDIA_TYPE_AUDIO, inLength) + 64);
    size_t written = 0;
    if (daveDecryptorDecrypt(d, DAVE_MEDIA_TYPE_AUDIO, &plain[extension], inLength, opus.data(),
            opus.size(), &written) != DAVE_DECRYPTOR_RESULT_CODE_SUCCESS || written == 0) {
        return nullptr;
    }
    stream.started = true;
    stream.lastSequence = sequence;

    // A packet may hold up to 120 ms of audio
    std::vector<jshort> pcm(c->frameSize * 6);
    int n = opus_decode(stream.decoder, opus.data(), static_cast<opus_int32>(written), pcm.data(),
        static_cast<int>(pcm.size()), 0);
    if (n <= 0) return nullptr;
    jshortArray result = env->NewShortArray(n);
    if (result) env->SetShortArrayRegion(result, 0, n, pcm.data());
    return result;
}

// Plain Opus (no RTP, no encryption) for voice messages: 48 kHz mono
NATIVE(jlong, opusEncoderNew)(JNIEnv*, jclass) {
    int error = 0;
    OpusEncoder* e = opus_encoder_create(48000, 1, OPUS_APPLICATION_VOIP, &error);
    return reinterpret_cast<jlong>(error == OPUS_OK ? e : nullptr);
}

NATIVE(jbyteArray, opusEncode)(JNIEnv* env, jclass, jlong handle, jshortArray pcm) {
    OpusEncoder* e = reinterpret_cast<OpusEncoder*>(handle);
    jshort in[960];
    if (!e || env->GetArrayLength(pcm) < 960) return nullptr;
    env->GetShortArrayRegion(pcm, 0, 960, in);
    uint8_t out[4000];
    int n = opus_encode(e, reinterpret_cast<const opus_int16*>(in), 960, out, sizeof(out));
    return n > 0 ? toArray(env, out, n) : nullptr;
}

NATIVE(void, opusEncoderFree)(JNIEnv*, jclass, jlong handle) {
    if (handle) opus_encoder_destroy(reinterpret_cast<OpusEncoder*>(handle));
}

NATIVE(jlong, opusDecoderNew)(JNIEnv*, jclass) {
    int error = 0;
    OpusDecoder* d = opus_decoder_create(48000, 1, &error);
    return reinterpret_cast<jlong>(error == OPUS_OK ? d : nullptr);
}

NATIVE(jshortArray, opusDecode)(JNIEnv* env, jclass, jlong handle, jbyteArray packet) {
    OpusDecoder* d = reinterpret_cast<OpusDecoder*>(handle);
    if (!d) return nullptr;
    std::vector<uint8_t> in = toVector(env, packet);
    if (in.empty()) return nullptr;
    opus_int16 out[5760];  // 120 ms, the longest Opus packet
    int n = opus_decode(d, in.data(), static_cast<opus_int32>(in.size()), out, 5760, 0);
    if (n <= 0) return nullptr;
    jshortArray result = env->NewShortArray(n);
    if (result) env->SetShortArrayRegion(result, 0, n, reinterpret_cast<const jshort*>(out));
    return result;
}

NATIVE(void, opusDecoderFree)(JNIEnv*, jclass, jlong handle) {
    if (handle) opus_decoder_destroy(reinterpret_cast<OpusDecoder*>(handle));
}
