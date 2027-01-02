package id.mkvgabung;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Logika murni (tanpa Android): model data, format chapter, dan perintah FFmpeg. */
final class Core {
    static final int MEDIA = 0, CHAPTERS = 1, ATTACHMENT = 2;

    static class Chapter {
        long start, end = -1;
        String title;
        Chapter(long start, long end, String title) {
            this.start = start;
            this.end = end;
            this.title = title;
        }
    }

    static class Track {
        int index, order;
        String type = "", codec = "", detail = "", fileName = "", mime = "";
        String name = "", language = "", delay = "";
        boolean use = true, expanded, def, forced, attachedPic;
        long bitrate, bytes;    // bytes: ukuran track, sering hanya perkiraan
        boolean exact;
        boolean mkvVtt;         // S_TEXT/WEBVTT: dibaca sendiri oleh aplikasi
        Map<String, String> tags = new LinkedHashMap<>();

        boolean isPicture() {
            return attachedPic || mime.startsWith("image/");
        }

        boolean isCover() {
            return isPicture() && (attachedPic || fileName.toLowerCase(Locale.ROOT).startsWith("cover"));
        }

        boolean isPlayable() {
            return !isPicture() && (type.equals("video") || type.equals("audio") || type.equals("subtitle"));
        }
    }

    static class Source {
        Object uri;
        String name = "", filePath = "", mime = "";
        int kind = MEDIA;
        long size;
        double duration;
        boolean useChapters = true;
        String language = "";   // dari nama file (mode batch)
        boolean manual;         // ditambahkan lewat panel pasangan
        boolean checked = true; // ekstrak batch
        String coverFile;       // salinan cover untuk ditampilkan di tab Info
        final List<Track> tracks = new ArrayList<>();
        final List<Chapter> chapters = new ArrayList<>();
        final Map<String, String> tags = new LinkedHashMap<>();

        boolean hasVideo() {
            for (Track t : tracks) if (t.type.equals("video") && !t.isPicture()) return true;
            return false;
        }
    }

    static class Info {
        String title = "", tagline = "", description = "";
        boolean removeCover;
        String coverPath;
    }

    interface Paths {
        String input(Source source);
    }

    // ---------- ukuran ----------

    static String size(long bytes, Locale locale) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1L << 20) return String.format(locale, "%.0f KB", bytes / 1024.0);
        if (bytes < 1L << 30) return String.format(locale, "%.1f MB", bytes / (double) (1L << 20));
        return String.format(locale, "%.2f GB", bytes / (double) (1L << 30));
    }

    /** Ukuran dari statistik MKV, atau dari bitrate; sisanya dibagi dari ukuran file. */
    static void estimate(Source source) {
        long rest = source.size;
        List<Track> unknown = new ArrayList<>();
        for (Track t : source.tracks) {
            t.bytes = 0;
            t.exact = false;
            for (Map.Entry<String, String> e : t.tags.entrySet()) {
                if (!e.getKey().toUpperCase(Locale.ROOT).startsWith("NUMBER_OF_BYTES")) continue;
                try {
                    t.bytes = Long.parseLong(e.getValue().trim());
                    t.exact = t.bytes > 0;
                } catch (NumberFormatException ignored) {
                }
            }
            if (t.bytes <= 0 && t.bitrate > 0 && source.duration > 0) t.bytes = (long) (t.bitrate * source.duration / 8);
            if (t.bytes > 0) rest -= t.bytes;
            else unknown.add(t);
        }
        // yang kecil diberi perkiraan dulu, sisanya untuk video
        int videos = 0;
        for (Track t : unknown) {
            if (t.type.equals("video") && !t.isPicture()) {
                videos++;
                continue;
            }
            long guess = t.type.equals("audio") ? (long) (24000 * source.duration) : 100 * 1024;
            t.bytes = Math.max(0, Math.min(guess <= 0 ? rest : guess, rest));
            rest -= t.bytes;
        }
        for (Track t : unknown)
            if (t.type.equals("video") && !t.isPicture()) t.bytes = Math.max(0, rest) / videos;
        if (source.tracks.size() == 1 && source.size > 0) {
            source.tracks.get(0).bytes = Math.min(source.size, Math.max(source.tracks.get(0).bytes, 0));
        }
    }

    /** Bagian file yang ikut ke hasil gabungan. */
    static long pickedBytes(Source source) {
        if (source.kind != MEDIA) return source.useChapters ? source.size : 0;
        long sum = 0;
        boolean all = true;
        for (Track t : source.tracks) {
            if (t.use) sum += t.bytes;
            else all = false;
        }
        return all ? source.size : Math.min(sum, source.size > 0 ? source.size : sum);
    }

    /** Berapa file dari urutan teratas yang muat. */
    static int fit(List<Long> sizes, long free, boolean split) {
        long total = 0, largest = 0;
        int n = 0;
        for (long one : sizes) {
            total += one;
            largest = Math.max(largest, one);
            if (total + (split ? largest : 0) > free) break;
            n++;
        }
        return n;
    }

    /** units: detik, menit, jam. */
    static String remaining(long seconds, String[] units) {
        if (seconds < 60) return seconds + " " + units[0];
        if (seconds < 3600) return seconds / 60 + " " + units[1] + " " + seconds % 60 + " " + units[0];
        return seconds / 3600 + " " + units[2] + " " + seconds / 60 % 60 + " " + units[1];
    }

    // ---------- tema ----------

    static final String[] THEMES = {"light", "dark", "red", "yellow", "green", "blue",
            "purple", "orange", "pink", "teal", "brown", "lime"};
    static final String[] THEME_NAMES = {"White", "Black", "Red", "Yellow", "Green", "Blue",
            "Purple", "Orange", "Pink", "Teal", "Brown", "Lime"};
    static final String[] THEME_NAMES_ID = {"Putih", "Hitam", "Merah", "Kuning", "Hijau", "Biru",
            "Ungu", "Jingga", "Pink", "Toska", "Cokelat", "Limau"};

    /** latar, kartu, teks, teks redup, tombol, teks tombol, tombol lembut, teks berwarna. */
    static String[] palette(String theme) {
        switch (theme) {
            case "dark": return new String[]{"#101114", "#1C1E24", "#ECEDF2", "#A0A3AF", "#A5B4FC", "#1E1B4B", "#2C2F45", "#A5B4FC"};
            case "red": return new String[]{"#FDF3F3", "#FFFFFF", "#241616", "#6F5A5A", "#B3261E", "#FFFFFF", "#FBE0DE", "#9F1F18"};
            case "yellow": return new String[]{"#FFFBEA", "#FFFFFF", "#221E0E", "#6B6244", "#FACC15", "#231B00", "#FDF0B5", "#6E5200"};
            case "green": return new String[]{"#F1F9F3", "#FFFFFF", "#122017", "#52685A", "#1B6E3C", "#FFFFFF", "#D8F0DF", "#17603A"};
            case "blue": return new String[]{"#F0FAFF", "#FFFFFF", "#0C1F2B", "#48626F", "#38BDF8", "#04263A", "#D3F0FE", "#005E8A"};
            case "purple": return new String[]{"#F8F3FC", "#FFFFFF", "#1E1426", "#66556F", "#6F32A0", "#FFFFFF", "#EDDFF7", "#63298F"};
            case "orange": return new String[]{"#FFF5EE", "#FFFFFF", "#27180C", "#715843", "#B84A00", "#FFFFFF", "#FFE3CC", "#8F3900"};
            case "pink": return new String[]{"#FDF2F7", "#FFFFFF", "#27121C", "#715563", "#B0175F", "#FFFFFF", "#FBDCEA", "#99104F"};
            case "teal": return new String[]{"#EFF9F9", "#FFFFFF", "#0E2021", "#476567", "#00696E", "#FFFFFF", "#D0EEEF", "#005A5F"};
            case "brown": return new String[]{"#F9F5F2", "#FFFFFF", "#221914", "#6A5A50", "#7A4A2E", "#FFFFFF", "#EEE0D6", "#6B3F26"};
            case "lime": return new String[]{"#F8FCEB", "#FFFFFF", "#1A2108", "#586340", "#A3D900", "#1B2600", "#E6F6AE", "#456000"};
            default: return new String[]{"#F4F5FA", "#FFFFFF", "#1B1C22", "#666A78", "#4F46E5", "#FFFFFF", "#E8E7FD", "#4F46E5"};
        }
    }

    // ---------- chapter ----------

    static String time(long ms) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d.%03d",
                ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000);
    }

    private static long parseTime(String value) {
        String[] p = value.trim().split(":");
        double seconds = 0;
        for (String part : p) seconds = seconds * 60 + Double.parseDouble(part);
        return Math.round(seconds * 1000);
    }

    /** Mengenali CUE, OGM, XML Matroska, dan FFmetadata. Daftar kosong bila bukan file chapter. */
    static List<Chapter> parseChapters(String text) {
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        String trimmed = text.trim();
        List<Chapter> result = new ArrayList<>();
        try {
            if (isCue(trimmed)) {
                result.addAll(parseCue(trimmed));
            } else if (trimmed.startsWith(";FFMETADATA")) {
                for (String block : trimmed.split("\\[CHAPTER\\]")) {
                    Map<String, String> data = new LinkedHashMap<>();
                    for (String line : block.split("\\r?\\n")) {
                        int eq = line.indexOf('=');
                        if (eq > 0) data.put(line.substring(0, eq), line.substring(eq + 1));
                    }
                    if (!data.containsKey("START")) continue;
                    String[] base = (data.containsKey("TIMEBASE") ? data.get("TIMEBASE") : "1/1000000000").split("/");
                    double ms = 1000.0 * Long.parseLong(base[0].trim()) / Long.parseLong(base[1].trim());
                    String title = data.containsKey("title") ? data.get("title").replaceAll("\\\\(.)", "$1") : "";
                    long end = data.containsKey("END") ? Math.round(Long.parseLong(data.get("END").trim()) * ms) : -1;
                    result.add(new Chapter(Math.round(Long.parseLong(data.get("START").trim()) * ms), end, title));
                }
            } else if (trimmed.startsWith("CHAPTER")) {
                Map<String, Chapter> byNumber = new LinkedHashMap<>();
                Pattern start = Pattern.compile("^CHAPTER(\\d+)=(.+)$");
                Pattern name = Pattern.compile("^CHAPTER(\\d+)NAME=(.*)$");
                for (String line : trimmed.split("\\r?\\n")) {
                    Matcher s = start.matcher(line.trim());
                    Matcher n = name.matcher(line.trim());
                    if (s.matches()) byNumber.put(s.group(1), new Chapter(parseTime(s.group(2)), -1, ""));
                    else if (n.matches() && byNumber.containsKey(n.group(1))) byNumber.get(n.group(1)).title = n.group(2);
                }
                result.addAll(byNumber.values());
            } else if (trimmed.startsWith("<") && trimmed.contains("<Chapters")) {
                // DTD luar dibuang agar tidak ada yang diunduh saat membaca
                String xml = trimmed.replaceAll("<!DOCTYPE[^>]*>", "");
                org.w3c.dom.Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                        .parse(new ByteArrayInputStream(xml.getBytes("UTF-8")));
                NodeList atoms = doc.getElementsByTagName("ChapterAtom");
                for (int i = 0; i < atoms.getLength(); i++) {
                    Element atom = (Element) atoms.item(i);
                    String from = first(atom, "ChapterTimeStart");
                    if (from == null) continue;
                    String to = first(atom, "ChapterTimeEnd");
                    String title = first(atom, "ChapterString");
                    result.add(new Chapter(parseTime(from), to == null ? -1 : parseTime(to), title == null ? "" : title));
                }
            }
        } catch (Exception e) {
            result.clear();
        }
        Collections.sort(result, (a, b) -> Long.compare(a.start, b.start));
        return result;
    }

    private static String first(Element parent, String tag) {
        NodeList list = parent.getElementsByTagName(tag);
        return list.getLength() == 0 ? null : list.item(0).getTextContent().trim();
    }

    static String toOgm(List<Chapter> chapters) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < chapters.size(); i++) {
            String n = String.format(Locale.ROOT, "%02d", i + 1);
            out.append("CHAPTER").append(n).append('=').append(time(chapters.get(i).start)).append('\n');
            out.append("CHAPTER").append(n).append("NAME=").append(chapters.get(i).title.replace('\n', ' ')).append('\n');
        }
        return out.toString();
    }

    static String toFfmetadata(List<Chapter> chapters, long durationMs) {
        StringBuilder out = new StringBuilder(";FFMETADATA1\n");
        for (int i = 0; i < chapters.size(); i++) {
            Chapter c = chapters.get(i);
            long end = c.end;
            if (end < c.start) end = i + 1 < chapters.size() ? chapters.get(i + 1).start : Math.max(durationMs, c.start + 1000);
            String title = c.title.replaceAll("([=;#\\\\])", "\\\\$1").replace('\n', ' ');
            out.append("[CHAPTER]\nTIMEBASE=1/1000\nSTART=").append(c.start)
                    .append("\nEND=").append(end).append("\ntitle=").append(title).append('\n');
        }
        return out.toString();
    }

    // ---------- cue sheet ----------

    private static final Pattern CUE_TRACK = Pattern.compile("(?im)^\\s*TRACK\\s+\\d+\\s+\\S+\\s*$");
    private static final Pattern CUE_INDEX = Pattern.compile("(?i)^INDEX\\s+0*1\\s+(\\d+):(\\d+):(\\d+)$");

    private static boolean isCue(String text) {
        return !text.startsWith("<") && !text.startsWith(";") && CUE_TRACK.matcher(text).find();
    }

    private static List<Chapter> parseCue(String text) {
        List<Chapter> out = new ArrayList<>();
        boolean inTrack = false;
        String title = "";
        for (String raw : text.split("\\r?\\n|\\r")) {
            String line = raw.trim();
            String upper = line.toUpperCase(Locale.ROOT);
            if (upper.startsWith("TRACK ")) {
                inTrack = true;
                title = "";
            } else if (inTrack && upper.startsWith("TITLE ")) {
                title = line.substring(6).trim();
                if (title.length() > 1 && title.startsWith("\"") && title.endsWith("\""))
                    title = title.substring(1, title.length() - 1);
            } else if (inTrack) {
                Matcher m = CUE_INDEX.matcher(line);
                // 75 frame per detik
                if (m.matches()) out.add(new Chapter(Long.parseLong(m.group(1)) * 60000
                        + Long.parseLong(m.group(2)) * 1000 + Long.parseLong(m.group(3)) * 1000 / 75, -1, title));
            }
        }
        return out;
    }

    static String toCue(List<Chapter> chapters, String fileName) {
        StringBuilder out = new StringBuilder("FILE \"").append(fileName.replace('"', '\'')).append("\" WAVE\n");
        for (int i = 0; i < chapters.size(); i++) {
            Chapter c = chapters.get(i);
            long frames = Math.round(c.start * 75 / 1000.0);
            out.append(String.format(Locale.ROOT, "  TRACK %02d AUDIO\n", i + 1));
            out.append("    TITLE \"").append(c.title.replace('"', '\'').replace('\n', ' ')).append("\"\n");
            out.append(String.format(Locale.ROOT, "    INDEX 01 %02d:%02d:%02d\n",
                    frames / 4500, frames / 75 % 60, frames % 75));
        }
        return out.toString();
    }

    // ---------- tags & timestamp ----------

    private static String xml(String s) {
        return s.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "")
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static String tagsXml(Source source) {
        StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Tags>\n  <Tag>\n    <Targets />\n");
        for (Map.Entry<String, String> e : source.tags.entrySet()) simple(out, e.getKey(), e.getValue());
        out.append("  </Tag>\n</Tags>\n");
        return out.toString();
    }

    private static void simple(StringBuilder out, String name, String value) {
        out.append("    <Simple>\n      <Name>").append(xml(name.toUpperCase(Locale.ROOT)))
                .append("</Name>\n      <String>").append(xml(value)).append("</String>\n    </Simple>\n");
    }

    /** Keluaran ffprobe (satu waktu dalam detik per baris) menjadi format timestamp v2. */
    static String timestamps(String probeOutput) {
        List<Double> times = new ArrayList<>();
        for (String line : probeOutput.split("\\r?\\n")) {
            String value = line.trim().replace(",", "");
            try {
                if (!value.isEmpty()) times.add(Double.parseDouble(value) * 1000);
            } catch (NumberFormatException ignored) {
            }
        }
        if (times.isEmpty()) return "";
        Collections.sort(times);
        StringBuilder out = new StringBuilder("# timestamp format v2\n");
        for (double t : times) out.append(String.format(Locale.ROOT, "%.3f", t)).append('\n');
        return out.toString();
    }

    // ---------- perintah FFmpeg ----------

    private static void add(List<String> list, String... values) {
        Collections.addAll(list, values);
    }

    static long delayMs(String value) {
        try {
            return Long.parseLong(value.trim().replace("+", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean keep(Track t, Info info) {
        if (!t.use) return false;
        return !(t.isCover() && (info.removeCover || info.coverPath != null));
    }

    private static void global(List<String> a, Info info) {
        add(a, "-metadata", "title=" + info.title.trim());
        add(a, "-metadata", "SUBTITLE=" + info.tagline.trim());
        add(a, "-metadata", "DESCRIPTION=" + info.description.trim());
    }

    private static int attachments(List<String> a, List<Source> sources, Info info, int stream) {
        List<String[]> files = new ArrayList<>();
        for (Source s : sources)
            if (s.kind == ATTACHMENT && s.useChapters) files.add(new String[]{s.filePath, s.mime, s.name});
        if (info.coverPath != null) {
            boolean png = info.coverPath.endsWith(".png");
            files.add(new String[]{info.coverPath, png ? "image/png" : "image/jpeg", png ? "cover.png" : "cover.jpg"});
        }
        for (String[] f : files) {
            add(a, "-attach", f[0]);
            add(a, "-metadata:s:" + stream, "mimetype=" + f[1]);
            add(a, "-metadata:s:" + stream, "filename=" + f[2]);
            stream++;
        }
        return stream;
    }

    /** Semua track file media, sesuai urutan yang diatur pengguna. */
    static List<Track> ordered(List<Source> sources) {
        List<Track> all = new ArrayList<>();
        for (Source s : sources) if (s.kind == MEDIA) all.addAll(s.tracks);
        Collections.sort(all, (a, b) -> Integer.compare(a.order, b.order));
        return all;
    }

    private static int owner(List<Source> sources, Track track) {
        for (int s = 0; s < sources.size(); s++)
            for (Track t : sources.get(s).tracks) if (t == track) return s;
        return -1;
    }

    static String[] split(String input, double seconds, String pattern, String list) {
        return new String[]{"-y", "-i", input, "-map", "0", "-c", "copy", "-f", "segment",
                "-segment_list", list, "-segment_list_type", "csv",
                "-segment_time", String.format(Locale.ROOT, "%.3f", seconds),
                "-segment_format", "matroska", "-segment_start_number", "1",
                "-reset_timestamps", "1", pattern};
    }

    /** Chapter yang jatuh di antara from..to, waktunya dihitung dari awal bagian. */
    static List<Chapter> slice(List<Chapter> chapters, long from, long to) {
        List<Chapter> out = new ArrayList<>();
        for (int i = 0; i < chapters.size(); i++) {
            Chapter c = chapters.get(i);
            long end = c.end > c.start ? c.end : i + 1 < chapters.size() ? chapters.get(i + 1).start : to;
            long a = Math.max(c.start, from), b = Math.min(end, to);
            // sisa di bawah setengah detik di perbatasan tidak dibuat chapter
            if (b - a >= 500 || (c.start >= from && c.start < to && b > a)) out.add(new Chapter(a - from, b - from, c.title));
        }
        return out;
    }

    static String[] addChapters(String input, String metadata, String output) {
        return new String[]{"-y", "-i", input, "-f", "ffmetadata", "-i", metadata, "-map", "0", "-map_metadata", "0",
                "-map_chapters", "1", "-c", "copy", "-default_mode", "passthrough", "-f", "matroska", output};
    }

    // ---------- batch: memasangkan file menurut nama ----------

    static final int T_VIDEO = 0, T_AUDIO = 1, T_SUBTITLE = 2, T_CHAPTER = 3, T_OTHER = 4;

    static String baseName(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    static int fileType(String name) {
        String e = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (e.matches("mp4|mkv|webm|avi|mov|m4v|ts|m2ts|flv|wmv|mpg|mpeg|3gp|h264|h265|hevc")) return T_VIDEO;
        if (e.matches("mp3|m4a|aac|ac3|eac3|flac|opus|ogg|mka|dts|wav")) return T_AUDIO;
        if (e.matches("srt|ass|ssa|vtt|sup|sub|idx|mks")) return T_SUBTITLE;
        if (e.matches("txt|xml|cue")) return T_CHAPTER;
        return T_OTHER;
    }

    /** Indeks video pemilik tiap file (video menunjuk dirinya sendiri), atau -1. */
    static int[] match(List<String> names) {
        int[] owner = new int[names.size()];
        for (int i = 0; i < names.size(); i++) {
            owner[i] = -1;
            if (fileType(names.get(i)) == T_VIDEO) {
                owner[i] = i;
                continue;
            }
            String base = baseName(names.get(i)).toLowerCase(Locale.ROOT);
            int longest = -1;
            for (int v = 0; v < names.size(); v++) {
                if (fileType(names.get(v)) != T_VIDEO) continue;
                String video = baseName(names.get(v)).toLowerCase(Locale.ROOT);
                boolean same = base.equals(video) || (base.startsWith(video)
                        && "._- [(".indexOf(base.charAt(video.length())) >= 0);
                if (same && video.length() > longest) {
                    longest = video.length();
                    owner[i] = v;
                }
            }
        }
        return owner;
    }

    private static final String[] LANGUAGES = {"ind id indonesia indonesian", "eng en english", "jpn ja jp japanese",
            "kor ko korean", "chi zh zho chinese", "may ms msa", "ara ar arabic", "spa es", "fre fr fra", "ger de deu",
            "rus ru", "por pt", "tha th", "vie vi", "hin hi", "ita it", "dut nl nld", "tur tr", "jav jv", "sun su"};

    /** Kode bahasa dari akhiran nama, mis. "ep01.ind.srt" dengan video "ep01.mp4" menjadi "ind". */
    static String languageFromName(String name, String videoName) {
        String base = baseName(name).toLowerCase(Locale.ROOT), video = baseName(videoName).toLowerCase(Locale.ROOT);
        if (base.startsWith(video)) base = base.substring(video.length());
        else if (base.lastIndexOf('.') >= 0) base = base.substring(base.lastIndexOf('.'));
        else return "";
        String[] words = base.split("[^a-z]+");
        for (int i = words.length - 1; i >= 0; i--)
            for (String group : LANGUAGES)
                for (String alias : group.split(" "))
                    if (alias.equals(words[i])) return group.substring(0, 3);
        return "";
    }

    /** Baris terakhir yang berisi dari log FFmpeg, untuk ringkasan. */
    static String shortReason(String log) {
        String[] lines = log.trim().split("\\r?\\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.equals("Conversion failed!")) continue;
            return line.length() > 160 ? line.substring(line.length() - 160) : line;
        }
        return "";
    }

    /** chapterFile: FFmetadata dari file chapter yang diimpor, atau null. */
    static String[] mux(List<Source> sources, Info info, Paths paths, String chapterFile, String output) {
        List<String> inputs = new ArrayList<>(), maps = new ArrayList<>(), options = new ArrayList<>();
        Map<String, Integer> inputIndex = new LinkedHashMap<>();
        int count = 0, stream = 0, chapterInput = -1, firstInput = -1;
        boolean videoChosen = false;
        for (Track t : ordered(sources)) {
            if (!keep(t, info)) continue;
            int s = owner(sources, t);
            long delay = t.isPlayable() ? delayMs(t.delay) : 0;
            String key = s + ":" + delay;
            Integer input = inputIndex.get(key);
            if (input == null) {
                if (delay != 0) add(inputs, "-itsoffset", String.format(Locale.ROOT, "%.3f", delay / 1000.0));
                add(inputs, "-i", paths.input(sources.get(s)));
                input = count++;
                inputIndex.put(key, input);
            }
            add(maps, "-map", input + ":" + t.index);
            if (t.codec.equals("mov_text")) add(options, "-c:" + stream, "srt");
            if (t.isPlayable()) {
                add(options, "-metadata:s:" + stream, "title=" + t.name.trim());
                if (!t.language.trim().isEmpty())
                    add(options, "-metadata:s:" + stream, "language=" + t.language.trim());
                String flags = t.def ? (t.forced ? "default+forced" : "default") : (t.forced ? "forced" : "0");
                add(options, "-disposition:" + stream, flags);
            } else if (t.isPicture()) {
                // cover dari MP4 belum punya nama file yang diwajibkan MKV
                boolean png = t.codec.equals("png");
                if (t.fileName.isEmpty())
                    add(options, "-metadata:s:" + stream, "filename=" + (png ? "cover.png" : "cover.jpg"));
                if (t.mime.isEmpty())
                    add(options, "-metadata:s:" + stream, "mimetype=" + (png ? "image/png" : "image/jpeg"));
            }
            stream++;
        }
        // chapter dan info umum diambil dari file media pertama menurut urutan daftar file
        for (int s = 0; s < sources.size(); s++) {
            Source source = sources.get(s);
            if (source.kind != MEDIA) continue;
            Integer input = inputIndex.containsKey(s + ":0") ? inputIndex.get(s + ":0") : null;
            for (Map.Entry<String, Integer> e : inputIndex.entrySet())
                if (input == null && e.getKey().startsWith(s + ":")) input = e.getValue();
            // info umum lebih baik diambil dari file yang punya video
            if (input != null && (firstInput < 0 || (source.hasVideo() && !videoChosen))) {
                firstInput = input;
                videoChosen = source.hasVideo();
            }
            if (chapterFile == null && chapterInput < 0 && source.useChapters && !source.chapters.isEmpty()) {
                if (input == null) {
                    add(inputs, "-i", paths.input(source));
                    input = count++;
                    inputIndex.put(s + ":0", input);
                }
                chapterInput = input;
            }
        }
        if (stream == 0) return null;
        if (chapterFile != null) {
            add(inputs, "-f", "ffmetadata", "-i", chapterFile);
            chapterInput = count++;
        }
        List<String> a = new ArrayList<>();
        add(a, "-y");
        a.addAll(inputs);
        a.addAll(maps);
        add(a, "-map_metadata", String.valueOf(firstInput));
        add(a, "-map_chapters", String.valueOf(chapterInput));
        add(a, "-c", "copy");
        a.addAll(options);
        global(a, info);
        attachments(a, sources, info, stream);
        add(a, "-default_mode", "passthrough", "-f", "matroska", output);
        return a.toArray(new String[0]);
    }

    /** listFile berisi daftar input untuk demuxer concat. */
    static String[] join(List<Source> sources, Info info, String listFile, String chapterFile, String output) {
        List<String> a = new ArrayList<>();
        add(a, "-y", "-f", "concat", "-safe", "0", "-protocol_whitelist", "file,saf,crypto,fd", "-i", listFile);
        if (chapterFile != null) add(a, "-f", "ffmetadata", "-i", chapterFile);
        add(a, "-map", "0");
        int stream = 0;
        for (Source s : sources) {
            if (s.kind != MEDIA) continue;
            for (Track t : s.tracks) {
                if (t.isCover() && (info.removeCover || info.coverPath != null)) add(a, "-map", "-0:" + t.index);
                else stream++;
            }
            break;
        }
        add(a, "-map_chapters", chapterFile != null ? "1" : "-1", "-c", "copy");
        global(a, info);
        attachments(a, sources, info, stream);
        add(a, "-f", "matroska", output);
        return a.toArray(new String[0]);
    }

    static String extension(Track t) {
        if (t.isPicture()) return t.codec.equals("png") || t.mime.equals("image/png") ? "png" : "jpg";
        if (t.type.equals("attachment")) {
            int dot = t.fileName.lastIndexOf('.');
            return dot >= 0 ? t.fileName.substring(dot + 1) : "bin";
        }
        if (t.type.equals("video")) {
            switch (t.codec) {
                case "h264": case "hevc": case "mpeg4": case "av1": return "mp4";
                case "vp8": case "vp9": return "webm";
                default: return "mkv";
            }
        }
        switch (t.codec) {
            case "aac": case "alac": return "m4a";
            case "mp3": return "mp3";
            case "opus": return "opus";
            case "vorbis": return "ogg";
            case "flac": return "flac";
            case "ac3": return "ac3";
            case "eac3": return "eac3";
            case "dts": return "dts";
            case "subrip": case "mov_text": return "srt";
            case "ass": case "ssa": return "ass";
            case "webvtt": return "vtt";
            case "hdmv_pgs_subtitle": return "sup";
            default: return t.type.equals("audio") ? "mka" : "mks";
        }
    }

    static String[] extract(Track t, String input, String output) {
        List<String> a = new ArrayList<>();
        add(a, "-y");
        if (t.type.equals("attachment")) {
            add(a, "-dump_attachment:" + t.index, output, "-i", input, "-t", "0", "-f", "null", "-");
        } else {
            add(a, "-i", input, "-map", "0:" + t.index, "-c", t.codec.equals("mov_text") ? "srt" : "copy");
            if (t.isPicture()) add(a, "-frames:v", "1", "-f", "image2", "-update", "1");
            add(a, output);
        }
        return a.toArray(new String[0]);
    }
}
