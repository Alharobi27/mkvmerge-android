package id.mkvgabung;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Inflater;

/**
 * Pembaca kecil Matroska khusus subtitle WebVTT buatan MKVToolNix (S_TEXT/WEBVTT),
 * yang tidak dikenali FFmpeg 6.0.
 */
final class Vtt {
    private static final long SEGMENT = 0x18538067L, INFO = 0x1549A966L, SCALE = 0x2AD7B1L, TRACKS = 0x1654AE6BL,
            ENTRY = 0xAEL, NUMBER = 0xD7L, CODEC = 0x86L, PRIVATE = 0x63A2L, DEFAULT_DURATION = 0x23E383L,
            ENCODINGS = 0x6D80L, ENCODING = 0x6240L, COMPRESSION = 0x5034L, ALGORITHM = 0x4254L,
            SETTINGS = 0x4255L, CLUSTER = 0x1F43B675L, TIME = 0xE7L, SIMPLE = 0xA3L, GROUP = 0xA0L,
            BLOCK = 0xA1L, DURATION = 0x9BL, ADDITIONS = 0x75A1L, MORE = 0xA6L, ADDITIONAL = 0xA5L;

    static final class Info {
        long number, defaultDuration, scale = 1000000;
        String codec = "";
        byte[] header = new byte[0], prefix = new byte[0];
        int compression = -1;   // -1 tidak ada, 0 zlib, 3 header dipotong
    }

    private static final class Cue {
        long start, duration = -1;
        String text, settings = "", id = "";
    }

    private final FileChannel file;
    private final long size;
    private final ByteBuffer buffer = ByteBuffer.allocate(8192);
    private long at, bufferAt = -1;

    private Vtt(FileChannel file) throws IOException {
        this.file = file;
        size = file.size();
        buffer.limit(0);
    }

    private int read() throws IOException {
        if (bufferAt < 0 || at < bufferAt || at >= bufferAt + buffer.limit()) {
            buffer.clear();
            bufferAt = at;
            while (buffer.hasRemaining()) if (file.read(buffer, bufferAt + buffer.position()) <= 0) break;
            buffer.flip();
            if (buffer.limit() == 0) throw new EOFException();
        }
        return buffer.get((int) (at++ - bufferAt)) & 0xFF;
    }

    /** Angka EBML; keepMarker untuk ID. Ukuran "tidak diketahui" menjadi -1. */
    private long vint(boolean keepMarker) throws IOException {
        int first = read();
        if (first == 0) throw new IOException("EBML");
        int length = Integer.numberOfLeadingZeros(first) - 23;
        long value = keepMarker ? first : first & (0xFF >> length);
        boolean all = !keepMarker && value == (0xFF >> length);
        for (int i = 1; i < length; i++) {
            int next = read();
            all &= next == 0xFF;
            value = value << 8 | next;
        }
        return all ? -1 : value;
    }

    private long number(long length) throws IOException {
        long v = 0;
        for (long i = 0; i < length; i++) v = v << 8 | read();
        return v;
    }

    private byte[] bytes(long length) throws IOException {
        if (length < 0 || length > 4 << 20 || at + length > size) throw new IOException("EBML");
        byte[] out = new byte[(int) length];
        for (int i = 0; i < out.length; i++) out[i] = (byte) read();
        return out;
    }

    private static String utf8(byte[] data) throws IOException {
        int end = data.length;
        while (end > 0 && data[end - 1] == 0) end--;
        return new String(data, 0, end, "UTF-8");
    }

    /** Keterangan track ke-index (urutan stream FFmpeg), atau null. */
    static Info track(FileChannel channel, int index) throws IOException {
        Vtt in = new Vtt(channel);
        Info info = new Info();
        int seen = -1;
        boolean mine = false;
        try {
            while (in.at < in.size) {
                long id = in.vint(true), length = in.vint(false), end = in.at + length;
                if (id == SEGMENT || id == INFO || id == TRACKS || id == ENCODINGS || id == ENCODING) continue;
                if (id == ENTRY) {
                    if (mine) return info;
                    mine = ++seen == index;
                    continue;
                }
                if (id == CLUSTER || length < 0) break;
                if (id == SCALE) info.scale = in.number(length);
                else if (mine && id == COMPRESSION) {
                    info.compression = 0;
                    continue;
                } else if (mine && id == ALGORITHM) info.compression = (int) in.number(length);
                else if (mine && id == SETTINGS) info.prefix = in.bytes(length);
                else if (mine && id == NUMBER) info.number = in.number(length);
                else if (mine && id == CODEC) info.codec = utf8(in.bytes(length));
                else if (mine && id == PRIVATE) info.header = in.bytes(length);
                else if (mine && id == DEFAULT_DURATION) info.defaultDuration = in.number(length);
                in.at = end;
            }
        } catch (EOFException ignored) {
        }
        return mine ? info : null;
    }

    private static byte[] decode(byte[] data, Info info) throws IOException {
        if (info.compression == 3) {
            byte[] out = new byte[info.prefix.length + data.length];
            System.arraycopy(info.prefix, 0, out, 0, info.prefix.length);
            System.arraycopy(data, 0, out, info.prefix.length, data.length);
            return out;
        }
        if (info.compression != 0) return data;
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[4096];
            while (!inflater.finished()) {
                int n = inflater.inflate(part);
                if (n == 0) break;
                out.write(part, 0, n);
            }
            return out.toByteArray();
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException(e);
        } finally {
            inflater.end();
        }
    }

    /** Isi block bila milik track ini, selain itu null. Waktu relatif ditaruh di cue. */
    private Cue block(long end, long cluster, Info info) throws IOException {
        if (vint(false) != info.number) return null;
        int relative = (short) number(2);
        int flags = read();
        if ((flags & 0x06) != 0) return null;   // lacing tidak dipakai untuk WebVTT
        Cue cue = new Cue();
        cue.start = (cluster + relative) * info.scale / 1000000;
        cue.text = utf8(decode(bytes(end - at), info));
        return cue;
    }

    private void additions(long end, Cue cue) throws IOException {
        while (at < end) {
            long id = vint(true), length = vint(false), next = at + length;
            if (id == MORE) continue;
            if (id == ADDITIONAL) {
                String[] lines = utf8(bytes(length)).split("\n", 3);
                cue.settings = lines[0].trim();
                if (lines.length > 1) cue.id = lines[1].trim();
            }
            at = next;
        }
    }

    /** Seluruh isi file .vtt, atau null bila tidak ada satu pun cue. */
    static String extract(FileChannel channel, int index) throws IOException {
        Info info = track(channel, index);
        if (info == null) return null;
        Vtt in = new Vtt(channel);
        List<Cue> cues = new ArrayList<>();
        long cluster = 0;
        try {
            while (in.at < in.size) {
                long id = in.vint(true), length = in.vint(false), end = in.at + length;
                if (id == SEGMENT || id == CLUSTER) continue;
                if (length < 0) break;
                if (id == TIME) cluster = in.number(length);
                else if (id == SIMPLE) {
                    Cue cue = in.block(end, cluster, info);
                    if (cue != null) cues.add(cue);
                } else if (id == GROUP) {
                    Cue cue = null;
                    long duration = -1, extra = -1, extraEnd = 0;
                    while (in.at < end) {
                        long child = in.vint(true), n = in.vint(false), next = in.at + n;
                        if (child == BLOCK) cue = in.block(next, cluster, info);
                        else if (child == DURATION) duration = in.number(n);
                        else if (child == ADDITIONS) {
                            extra = in.at;
                            extraEnd = next;
                        }
                        in.at = next;
                    }
                    if (cue != null) {
                        if (duration >= 0) cue.duration = duration * info.scale / 1000000;
                        if (extra >= 0) {
                            in.at = extra;
                            in.additions(extraEnd, cue);
                        }
                        cues.add(cue);
                    }
                }
                in.at = end;
            }
        } catch (EOFException ignored) {
            // file terpotong: pakai yang sudah terbaca
        }
        if (cues.isEmpty()) return null;
        java.util.Collections.sort(cues, (a, b) -> Long.compare(a.start, b.start));
        String header = utf8(info.header).replace("\r\n", "\n").trim();
        StringBuilder out = new StringBuilder(header.startsWith("WEBVTT") ? header : "WEBVTT");
        out.append("\n\n");
        for (int i = 0; i < cues.size(); i++) {
            Cue c = cues.get(i);
            long duration = c.duration >= 0 ? c.duration
                    : info.defaultDuration > 0 ? info.defaultDuration / 1000000
                    : i + 1 < cues.size() ? cues.get(i + 1).start - c.start : 2000;
            if (!c.id.isEmpty()) out.append(c.id).append('\n');
            out.append(Core.time(c.start)).append(" --> ").append(Core.time(c.start + duration));
            if (!c.settings.isEmpty()) out.append(' ').append(c.settings);
            out.append('\n').append(c.text.replace("\r\n", "\n").trim()).append("\n\n");
        }
        return out.toString();
    }
}
