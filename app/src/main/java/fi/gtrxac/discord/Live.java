package fi.gtrxac.discord;

import cc.nnproject.json.JSONObject;

/** Gateway events which only one screen at a time cares about. */
public class Live {
    public interface Listener {
        /** Called on the gateway thread. */
        void onEvent(String type, JSONObject data);
    }

    public static volatile Listener reactions;
    public static volatile Listener members;

    static void dispatch(String type, JSONObject data) {
        Listener target = type.startsWith("MESSAGE_REACTION") ? reactions : members;
        if (target != null) target.onEvent(type, data);
    }
}
