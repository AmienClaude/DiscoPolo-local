package fi.gtrxac.discord.core.model;

import cc.nnproject.json.JSONObject;

/**
 * Created by Leap on 4.10.2026.
 */

public class Attachment {
    private static final String[] VIDEO_EXTENSIONS =
        {".mp4", ".3gp", ".webm", ".mov", ".m4v", ".mkv", ".avi", ".gifv"};

    // requesting a proxy-scaled preview wider than this is a waste of data
    private static final int MAX_PREVIEW_WIDTH = 512;

    public String id;
    public String filename;
    public String contentType;
    public int size;

    public int width;
    public int height;

    public String url;
    public String proxyUrl;

    // images and videos can be previewed (videos as their first frame)
    public boolean previewable;
    public boolean isVideo;
    // previewable gifs that can be played back as an animation
    public boolean animated;
    // voice message (only those have a waveform)
    public boolean isVoice;
    public int seconds;

    private boolean isSticker;

    public static Attachment sticker(JSONObject data) {
        int format = data.getInt("format_type", 1);
        if (format == 3) return null;  // Lottie animations cannot be drawn
        String url = "https://media.discordapp.net/stickers/" + data.getString("id") +
            (format == 4 ? ".gif" : ".png");
        JSONObject json = new JSONObject();
        json.put("url", url);
        json.put("proxy_url", url);
        json.put("width", 160);
        json.put("height", 160);
        json.put("filename", data.getString("name", "sticker") + (format == 4 ? ".gif" : ".png"));
        Attachment result = new Attachment(json);
        result.isSticker = true;
        return result;
    }

    public Attachment(JSONObject data) {
        this(data, false);
    }

    public Attachment(JSONObject data, boolean isEmbed) {
        width = data.getInt("width", 0);
        height = data.getInt("height", 0);
        contentType = data.getString("content_type", null);

        url = data.getString("url", null);
        proxyUrl = data.getString("proxy_url", null);

        if (!isEmbed) {
            id = data.getString("id", null);
            filename = data.getString("filename", "attachment");
            size = data.getInt("size", 0);
        }

        isVideo = (isContentType("video/")) ||
            (filename != null && endsWithAny(filename.toLowerCase(), VIDEO_EXTENSIONS));

        // Anything with dimensions can be rendered by the media proxy
        previewable = (proxyUrl != null && width > 0);

        isVoice = data.getString("waveform", null) != null;
        if (isVoice) {
            try {
                seconds = (int) Math.round(Double.parseDouble(data.getString("duration_secs", "0")));
            }
            catch (NumberFormatException e) {}
        }

        animated = (isContentType("image/gif")) ||
            (filename != null && filename.toLowerCase().endsWith(".gif"));
    }

    private static int getPreviewWidth(int maxWidth) {
        int width = maxWidth > 0 ? maxWidth : 512;
        if (width > MAX_PREVIEW_WIDTH) width = MAX_PREVIEW_WIDTH;
        return width;
    }

    private static String appendQuery(String url, String query) {
        if (url == null) return null;

        if (url.endsWith("?") || url.endsWith("&")) {
            return url + query;
        }

        return url + (url.indexOf('?') == -1 ? "?" : "&") + query;
    }

    private String getSizeParameters(int maxWidth) {
        int previewWidth = getPreviewWidth(maxWidth);
        float ratio = (float) height/width;
        int previewHeight = (int) (ratio*previewWidth);

        return "&width=" + previewWidth + "&height=" + previewHeight;
    }

    private static boolean endsWithAny(String name, String[] extensions) {
        for (int i = 0; i < extensions.length; i++) {
            if (name.endsWith(extensions[i])) return true;
        }
        return false;
    }

    public static String formatSize(int size) {
        if (size >= 1000000) return (size / 1000000) + " MB";
        if (size >= 1000) return (size / 1000) + " kB";
        return size + " bytes";
    }

    private boolean isContentType(String check) {
        return contentType != null && contentType.startsWith(check);
    }

    public String getPreviewUrl(int maxWidth) {
        if (!previewable) return null;
        if (isSticker) return proxyUrl + "?size=160";
        if (animated) return appendQuery(proxyUrl, "format=gif" + getSizeParameters(maxWidth));
        return getStillPreviewUrl(maxWidth);
    }

    /**
     * Still-frame preview URL. Also used as a fallback when an animated
     * preview cannot be played back.
     */
    public String getStillPreviewUrl(int maxWidth) {
        if (!previewable) return null;
        return appendQuery(proxyUrl, "format=jpeg" + getSizeParameters(maxWidth));
    }
}
