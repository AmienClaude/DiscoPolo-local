package fi.gtrxac.discord.voice;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Minimal Ogg Opus container (RFC 7845), mono. No Android dependencies. */
final class OggOpus {
    private static final int PRE_SKIP = 312;
    private static final int SERIAL = 0x44534346;

    static byte[] write(List<byte[]> packets) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        byte[] head = {'O','p','u','s','H','e','a','d', 1, 1,
            (byte) PRE_SKIP, (byte) (PRE_SKIP >> 8), (byte) 0x80, (byte) 0xBB, 0, 0, 0, 0, 0};
        byte[] tags = {'O','p','u','s','T','a','g','s', 7, 0, 0, 0,
            'D','i','s','c','o','f','i', 0, 0, 0, 0};
        page(out, head, 2, 0, 0);
        page(out, tags, 0, 0, 1);

        // one packet per page; every packet is 20 ms (960 samples)
        for (int i = 0; i < packets.size(); i++) {
            int type = i == packets.size() - 1 ? 4 : 0;
            page(out, packets.get(i), type, (i + 1) * 960L, i + 2);
        }
        return out.toByteArray();
    }

    private static void page(ByteArrayOutputStream out, byte[] packet, int type, long granule,
        int sequence) {
        int segments = packet.length / 255 + 1;
        byte[] page = new byte[27 + segments + packet.length];
        page[0] = 'O'; page[1] = 'g'; page[2] = 'g'; page[3] = 'S';
        page[5] = (byte) type;
        for (int i = 0; i < 8; i++) page[6 + i] = (byte) (granule >>> (8 * i));
        put32(page, 14, SERIAL);
        put32(page, 18, sequence);
        page[26] = (byte) segments;
        for (int i = 0; i < segments - 1; i++) page[27 + i] = (byte) 255;
        page[27 + segments - 1] = (byte) (packet.length % 255);
        System.arraycopy(packet, 0, page, 27 + segments, packet.length);
        put32(page, 22, crc(page));
        out.write(page, 0, page.length);
    }

    private static void put32(byte[] b, int at, int value) {
        for (int i = 0; i < 4; i++) b[at + i] = (byte) (value >>> (8 * i));
    }

    private static int crc(byte[] data) {
        int crc = 0;
        for (byte b : data) {
            crc ^= (b & 0xff) << 24;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 0x80000000) != 0 ? (crc << 1) ^ 0x04c11db7 : crc << 1;
            }
        }
        return crc;
    }

    /** Audio packets of an Ogg Opus file, without the two header packets. */
    static List<byte[]> read(byte[] file) throws IOException {
        List<byte[]> packets = new ArrayList<byte[]>();
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        int at = 0;
        while (at + 27 <= file.length) {
            if (file[at] != 'O' || file[at + 1] != 'g' || file[at + 2] != 'g'
                || file[at + 3] != 'S') throw new IOException("Not an Ogg file");
            int segments = file[at + 26] & 0xff;
            int data = at + 27 + segments;
            if (data > file.length) break;
            for (int i = 0; i < segments; i++) {
                int length = file[at + 27 + i] & 0xff;
                if (data + length > file.length) throw new IOException("Truncated Ogg file");
                packet.write(file, data, length);
                data += length;
                if (length < 255) {
                    packets.add(packet.toByteArray());
                    packet.reset();
                }
            }
            at = data;
        }
        if (packets.size() < 2) throw new IOException("No Opus headers");
        return packets.subList(2, packets.size());
    }
}
