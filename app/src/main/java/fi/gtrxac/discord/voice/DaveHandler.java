package fi.gtrxac.discord.voice;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import cc.nnproject.json.JSONObject;

/**
 * DAVE protocol state machine, following samples/typescript/DaveSessionManager.ts
 * of https://github.com/discord/libdave. All methods must be called while holding
 * the owner's native lock.
 */
class DaveHandler {
    interface Sender {
        void sendJson(int op, JSONObject data) throws IOException;

        void sendBinary(int op, byte[] data) throws IOException;
    }

    private static final int KEY_PACKAGE = 26;
    private static final int COMMIT_WELCOME = 28;
    private static final int READY_FOR_TRANSITION = 23;
    private static final int INVALID_COMMIT_WELCOME = 31;

    private final long handle;
    private final Sender sender;
    private final Set<String> users = new HashSet<String>();
    private final Map<Integer, Integer> pending = new HashMap<Integer, Integer>();
    private int latestVersion;

    DaveHandler(long handle, Sender sender) {
        this.handle = handle;
        this.sender = sender;
    }

    void addUser(String id) {
        users.add(id);
        VoiceNative.addUser(handle, id);
        VoiceNative.updateReceiver(handle, id, latestVersion);
    }

    void removeUser(String id) {
        users.remove(id);
        VoiceNative.removeUser(handle, id);
    }

    void init(int version) throws IOException {
        if (version > 0) {
            VoiceNative.sessionInit(handle, version);
            sendKeyPackage();
        }
        else {
            prepare(0, 0);
            VoiceNative.sessionReset(handle);
        }
    }

    void prepareEpoch(long epoch, int version) throws IOException {
        if (epoch == 1) init(version);
    }

    void prepareTransition(int id, int version) throws IOException {
        prepare(id, version);
        sendReady(id);
    }

    void executeTransition(int id) {
        Integer version = pending.remove(id);
        if (version == null) return;
        if (version == 0) VoiceNative.sessionReset(handle);
        VoiceNative.updateSender(handle, version);
    }

    void externalSender(byte[] data) {
        VoiceNative.setExternalSender(handle, data);
    }

    void proposals(byte[] data) throws IOException {
        byte[] result = VoiceNative.processProposals(handle, data);
        if (result != null) sender.sendBinary(COMMIT_WELCOME, result);
    }

    void commit(int id, byte[] data) throws IOException {
        int result = VoiceNative.processCommit(handle, data);
        if (result == 1) return;
        if (result == 0) {
            prepareTransition(id, VoiceNative.sessionVersion(handle));
        }
        else {
            sendInvalid(id);
            init(VoiceNative.sessionVersion(handle));
        }
    }

    void welcome(int id, byte[] data) throws IOException {
        if (VoiceNative.processWelcome(handle, data)) {
            prepareTransition(id, VoiceNative.sessionVersion(handle));
        }
        else {
            sendInvalid(id);
            sendKeyPackage();
        }
    }

    private void prepare(int id, int version) {
        for (String user : users) VoiceNative.updateReceiver(handle, user, version);
        // Transition 0 takes effect at once, others when the server says so
        if (id == 0) VoiceNative.updateSender(handle, version);
        else pending.put(id, version);
        latestVersion = version;
    }

    private void sendKeyPackage() throws IOException {
        byte[] keyPackage = VoiceNative.keyPackage(handle);
        if (keyPackage != null) sender.sendBinary(KEY_PACKAGE, keyPackage);
    }

    private void sendReady(int id) throws IOException {
        if (id == 0) return;
        JSONObject data = new JSONObject();
        data.put("transition_id", id);
        sender.sendJson(READY_FOR_TRANSITION, data);
    }

    private void sendInvalid(int id) throws IOException {
        JSONObject data = new JSONObject();
        data.put("transition_id", id);
        sender.sendJson(INVALID_COMMIT_WELCOME, data);
    }
}
