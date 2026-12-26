package fi.gtrxac.discord.voice;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.security.SecureRandom;

/**
 * Minimal WebSocket client for the voice gateway. Unlike the one used by the
 * main gateway, this supports binary frames and a request path.
 */
public class VoiceSocket {
    public static final int TEXT = 1;
    static final int BINARY = 2;
    private static final int CLOSE = 8;
    private static final int PING = 9;
    private static final int PONG = 10;
    private static final int MAX_LENGTH = 1024 * 1024;

    public static class Message {
        final int type;
        public final byte[] data;

        Message(int type, byte[] data) {
            this.type = type;
            this.data = data;
        }
    }

    static class ClosedException extends IOException {
        final int code;

        ClosedException(int code) {
            super("Voice server closed the connection (" + code + ")");
            this.code = code;
        }
    }

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom random = new SecureRandom();

    VoiceSocket(Socket socket, String host, String path) throws IOException {
        this(socket, host, path, null);
    }

    public VoiceSocket(Socket socket, String host, String path, String origin)
        throws IOException {
        this.socket = socket;
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        out = socket.getOutputStream();

        out.write(("GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\n" +
            "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
            "Sec-WebSocket-Version: 13\r\n" +
            (origin != null ? "Origin: " + origin + "\r\n" : "") + "\r\n").getBytes("US-ASCII"));
        out.flush();

        StringBuilder response = new StringBuilder();
        while (response.indexOf("\r\n\r\n") == -1) {
            int c = in.read();
            if (c == -1 || response.length() > 8192) throw new IOException("Bad handshake");
            response.append((char) c);
        }
        if (!response.toString().startsWith("HTTP/1.1 101")) {
            throw new IOException("WebSocket upgrade refused");
        }
    }

    public synchronized void send(int type, byte[] payload) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x80 | type);
        if (payload.length < 126) {
            frame.write(0x80 | payload.length);
        }
        else if (payload.length < 65536) {
            frame.write(0x80 | 126);
            frame.write(payload.length >> 8);
            frame.write(payload.length);
        }
        else {
            throw new IOException("Payload too large");
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        frame.write(mask);
        for (int i = 0; i < payload.length; i++) frame.write(payload[i] ^ mask[i & 3]);
        out.write(frame.toByteArray());
        out.flush();
    }

    /** Next text or binary message. Only call from one thread. */
    public Message receive() throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        int type = 0;

        while (true) {
            int first = in.readUnsignedByte();
            int second = in.readUnsignedByte();
            long length = second & 0x7f;
            if (length == 126) length = in.readUnsignedShort();
            else if (length == 127) length = in.readLong();
            if (length < 0 || length + message.size() > MAX_LENGTH || (second & 0x80) != 0) {
                throw new IOException("Invalid WebSocket frame");
            }
            byte[] payload = new byte[(int) length];
            in.readFully(payload);

            int opcode = first & 0x0f;
            if (opcode == PING) {
                send(PONG, payload);
                continue;
            }
            if (opcode == PONG) continue;
            if (opcode == CLOSE) {
                int code = payload.length >= 2 ?
                    ((payload[0] & 0xff) << 8) | (payload[1] & 0xff) : 1000;
                throw new ClosedException(code);
            }
            if (opcode != 0) type = opcode;
            message.write(payload);
            if ((first & 0x80) != 0) return new Message(type, message.toByteArray());
        }
    }

    public void close() {
        try {
            socket.close();
        }
        catch (IOException ignored) {
        }
    }
}
