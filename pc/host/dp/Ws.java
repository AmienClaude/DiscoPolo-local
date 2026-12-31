package dp;

import java.io.*;
import java.net.Socket;
import java.util.concurrent.ArrayBlockingQueue;

/** Server side of one WebSocket. Writes go through a queue so a slow client blocks nobody. */
final class Ws {
    static final int TEXT = 1, BINARY = 2;
    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(256);
    private final Thread writer;
    private volatile boolean closed;

    Ws(Socket socket, InputStream in, OutputStream out) {
        this.socket = socket;
        this.in = new DataInputStream(in);
        this.out = out;
        writer = new Thread(() -> {
            try {
                while (!closed) {
                    this.out.write(queue.take());
                    this.out.flush();
                }
            }
            catch (Exception e) {
                close();
            }
        });
        writer.setDaemon(true);
        writer.start();
    }

    private static byte[] frame(int type, byte[] data) {
        ByteArrayOutputStream f = new ByteArrayOutputStream(data.length + 10);
        f.write(0x80 | type);
        if (data.length < 126) f.write(data.length);
        else if (data.length < 65536) {
            f.write(126);
            f.write(data.length >> 8);
            f.write(data.length);
        }
        else {
            f.write(127);
            for (int s = 56; s >= 0; s -= 8) f.write((int) ((long) data.length >> s));
        }
        f.write(data, 0, data.length);
        return f.toByteArray();
    }

    /** Send; a full queue means the client is not reading, so it is dropped. */
    void send(int type, byte[] data) {
        if (!closed && !queue.offer(frame(type, data))) close();
    }

    /** Send audio; when the client lags the frame is simply skipped. */
    void sendLossy(byte[] data) {
        if (!closed && queue.size() < 25) queue.offer(frame(BINARY, data));
    }

    static final class Message {
        final int type;
        final byte[] data;
        Message(int type, byte[] data) { this.type = type; this.data = data; }
    }

    /** Next text or binary message, or null when the peer closes. */
    Message read(int max) throws IOException {
        while (true) {
            int first = in.read();
            if (first < 0) return null;
            int second = in.readUnsignedByte();
            long length = second & 127;
            if (length == 126) length = in.readUnsignedShort();
            else if (length == 127) length = in.readLong();
            if (length < 0 || length > max || (second & 128) == 0 || (first & 128) == 0) return null;
            byte[] mask = new byte[4];
            in.readFully(mask);
            byte[] data = new byte[(int) length];
            in.readFully(data);
            for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
            int type = first & 15;
            if (type == 8) return null;
            if (type == TEXT || type == BINARY) return new Message(type, data);
        }
    }

    void close() {
        closed = true;
        writer.interrupt();
        try { socket.close(); }
        catch (IOException ignored) { }
    }
}
