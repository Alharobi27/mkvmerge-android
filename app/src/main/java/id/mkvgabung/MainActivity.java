package id.mkvgabung;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.system.Os;
import android.system.StructStatVfs;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.MediaInformation;
import com.arthenica.ffmpegkit.StreamInformation;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static id.mkvgabung.Core.Source;
import static id.mkvgabung.Core.Track;

public class MainActivity extends Activity {
    private static final int PICK = 1, SAVE = 2, COVER = 3, FOLDER_EXTRACT = 4, FOLDER_SPLIT = 5;
    private static final int PICK_BATCH = 6, PICK_PAIR = 7, PICK_SHARED = 8, PICK_VIDEOS = 9,
            FOLDER_BATCH_PACK = 10, FOLDER_BATCH_EXTRACT = 11;
    private static final int PICK_SPLIT = 12, FOLDER_SPLIT_BATCH = 13;
    private static final String[] TYPES = {"video", "audio", "subtitle", "chapter", "attachment", "timestamp", "tags", "cue"};

    /** Satu video beserta file yang hanya miliknya (mode batch). */
    private static final class Pair {
        Source video;
        final List<Source> extra = new ArrayList<>();
        boolean checked = true, touched;

        String name() {
            return Core.baseName(video.name);
        }
    }
    private static final int GABUNG = 0, EKSTRAK = 1, SPLIT = 2, INFO = 3;

    /** Isi layar disimpan di luar Activity agar tidak hilang saat tema, bahasa, atau orientasi berubah. */
    private static final class Model {
        final List<Source> sources = new ArrayList<>();
        final Core.Info info = new Core.Info();
        final Set<String> picked = new HashSet<>();
        int tab = GABUNG, extractSource, splitMode = 1; // 1 durasi, 2 ukuran
        String splitValue = "10";
        boolean splitBatch, cue;
        Source splitOne;
        final List<Source> splitList = new ArrayList<>();
        boolean join, loading;
        boolean titleEdited, taglineEdited, descriptionEdited;
        int nextOrder;
        String notice = "";

        boolean batchPack, batchExtract, keepChapters = true;
        final List<Pair> pairs = new ArrayList<>();
        final List<Source> shared = new ArrayList<>(), videos = new ArrayList<>();
        final Set<String> types = new HashSet<>();
        String defaultLanguage = "ind", filterLanguage = "", addLanguage = "ind";
        Pair open;          // pasangan yang panelnya sedang terbuka
        int queueMode, queueMax = 10; // 0 saran, 1 atur sendiri, 2 tanpa batas
        int policy;         // JobService.ASK
    }

    private static final Model model = new Model();
    private static MainActivity current;

    private String language, theme;
    private boolean dark;
    private int background, surface, text, muted, accent, onAccent, soft, ink;
    private LinearLayout side;
    private ScrollView sideScroll;
    private Dialog review;
    private android.widget.PopupWindow themes;
    private LinearLayout body;
    private ScrollView scroll;
    private Button action;
    private ProgressBar progressBar;
    private TextView progressTitle, progressDetail;
    private Dialog sheet, asking;
    private Runnable sheetContent;
    private LinearLayout sheetBody;

    @Override
    protected void onCreate(Bundle state) {
        language = getPreferences(MODE_PRIVATE).getString("language", "auto");
        theme = getPreferences(MODE_PRIVATE).getString("theme", "light");
        if (!java.util.Arrays.asList(Core.THEMES).contains(theme)) theme = "light";
        dark = theme.equals("dark");
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        String[] colors = Core.palette(theme);
        background = Color.parseColor(colors[0]);
        surface = Color.parseColor(colors[1]);
        text = Color.parseColor(colors[2]);
        muted = Color.parseColor(colors[3]);
        accent = Color.parseColor(colors[4]);
        onAccent = Color.parseColor(colors[5]);
        soft = Color.parseColor(colors[6]);
        ink = Color.parseColor(colors[7]);
        applyRotation();

        Window window = getWindow();
        window.setStatusBarColor(Build.VERSION.SDK_INT >= 23 ? background : Color.BLACK);
        if (!dark && Build.VERSION.SDK_INT >= 23)
            window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        current = this;
        JobService.listener = this::onJob;
        render();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 10);
    }

    @Override
    protected void onResume() {
        super.onResume();
        current = this;
        JobService.visible = true;
        JobService.listener = this::onJob;
        render();
        showQuestion();
    }

    @Override
    protected void onPause() {
        JobService.visible = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (sheet != null) sheet.dismiss();
        if (asking != null) asking.dismiss();
        if (review != null) review.dismiss();
        if (themes != null) themes.dismiss();
        if (current == this) {
            current = null;
            JobService.listener = null;
        }
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        scroll = sideScroll = null;
        if (themes != null) themes.dismiss();
        render();
        refreshSheet();
    }

    private void applyRotation() {
        String rotation = getPreferences(MODE_PRIVATE).getString("rotation", "auto");
        setRequestedOrientation(rotation.equals("portrait") ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : rotation.equals("landscape") ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : rotation.equals("system") ? ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                : ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
    }

    private boolean landscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    /** Kode bahasa yang sedang dipakai: id, en, ru, ja, ko, zh, atau es. */
    private String code() {
        String code = language.equals("auto") ? Locale.getDefault().getLanguage() : language;
        if (code.equals("in")) return "id";
        return code.equals("id") || Lang.column(code) >= 0 ? code : "en";
    }

    private String size(long bytes) {
        String code = code();
        String out = Core.size(bytes, code.equals("en") ? Locale.ROOT : new Locale(code, code.equals("id") ? "ID" : ""));
        return code.equals("ru") ? out.replace("KB", "\u041A\u0411").replace("MB", "\u041C\u0411")
                .replace("GB", "\u0413\u0411") : out;
    }

    private String tr(String indonesian, String english) {
        String code = code();
        return code.equals("id") ? indonesian : Lang.text(code, english);
    }

    private String[] units() {
        return new String[]{tr("detik", "sec"), tr("menit", "min"), tr("jam", "h")};
    }

    private boolean busy() {
        return JobService.running || model.loading;
    }

    // ---------- layar ----------

    private void render() {
        int position = scroll == null ? 0 : scroll.getScrollY();
        int sidePosition = sideScroll == null ? 0 : sideScroll.getScrollY();
        boolean wide = landscape();
        if (!JobService.running) finishQueue();
        LinearLayout root = column();
        root.setBackgroundColor(background);
        root.setFitsSystemWindows(true);

        LinearLayout header = column();
        header.setPadding(dp(16), dp(wide ? 4 : 12), dp(16), dp(4));
        LinearLayout top = row();
        top.addView(label("MKV Packer", wide ? 18 : 22, text, true), weighted());
        top.addView(link("\u27F3", v -> chooseRotation()));
        top.addView(link("\u25D0", this::chooseTheme));
        top.addView(link(code().toUpperCase(Locale.ROOT), v -> chooseLanguage()));
        top.addView(link("\u24D8", v -> showAbout()));
        header.addView(top);
        LinearLayout tabs = wide ? column() : row();
        tabs.setBackground(rounded(surface, 14));
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        String[] names = {tr("Kemas", "Pack"), tr("Ekstrak", "Extract"), tr("Pecah", "Split"), tr("Info", "Info")};
        for (int i = 0; i < names.length; i++) {
            final int tab = i;
            TextView t = label(names[i], wide ? 14 : 13, model.tab == i ? ink : muted, model.tab == i);
            t.setSingleLine(true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(10), 0, dp(10));
            if (model.tab == i) t.setBackground(rounded(soft, 11));
            t.setOnClickListener(v -> {
                model.tab = tab;
                scroll = sideScroll = null;
                render();
            });
            tabs.addView(t, wide ? spaced(0) : weighted());
        }
        if (!wide) header.addView(tabs, spaced(8));
        root.addView(header);

        body = column();
        body.setPadding(dp(wide ? 6 : 16), 0, dp(wide ? 6 : 16), dp(16));
        side = body;
        if (wide) {
            side = column();
            side.setPadding(dp(6), 0, dp(6), dp(8));
        }
        LinearLayout switches = column();
        progressBar = null;
        if (model.tab == GABUNG) {
            modeSwitch(wide ? switches : body, model.batchPack, on -> model.batchPack = on);
            if (model.batchPack) buildBatchPack();
            else buildPack();
        } else if (model.tab == EKSTRAK) {
            modeSwitch(wide ? switches : body, model.batchExtract, on -> model.batchExtract = on);
            if (model.batchExtract) buildBatchExtract();
            else buildExtract();
        } else if (model.tab == SPLIT) {
            modeSwitch(wide ? switches : body, model.splitBatch, on -> model.splitBatch = on);
            buildSplit();
        } else {
            buildInfo();
        }
        if (model.loading) body.addView(label(tr("Membaca file...", "Reading files..."), 14, muted, false), spaced(12));
        if (JobService.running) {
            lock(body);
            lock(side);
            buildProgress(side);
        } else if (JobService.result != null) {
            buildResult();
        }
        if (!model.notice.isEmpty()) {
            TextView n = label(model.notice, 14, text, false);
            n.setTextIsSelectable(true);
            body.addView(n, spaced(12));
        }

        scroll = new ScrollView(this);
        scroll.addView(body);
        sideScroll = null;

        String caption = tr("Simpan MKV", "Save MKV");
        if (model.tab == GABUNG) caption = !model.batchPack ? tr("Kemas", "Pack")
                : tr("Kemas ", "Pack ") + checkedPairs().size() + tr(" file", " files");
        if (model.tab == EKSTRAK) caption = model.batchExtract
                ? tr("Ekstrak dari ", "Extract from ") + checkedVideos().size() + tr(" file", " files")
                : tr("Ekstrak", "Extract") + (model.picked.isEmpty() ? "" : " (" + model.picked.size() + ")");
        if (model.tab == SPLIT) caption = !model.splitBatch ? tr("Pecah", "Split")
                : tr("Pecah ", "Split ") + checkedSplit().size() + tr(" file", " files");
        LinearLayout bottom = column();
        action = button(bottom, caption, accent, onAccent, v -> {
            if (busy()) return;
            if (model.tab == EKSTRAK && model.batchExtract) askBatchExtract();
            else if (model.tab == EKSTRAK) askExtract();
            else if (model.tab == GABUNG && model.batchPack) askBatchPack();
            else if (model.tab == SPLIT) askSplit();
            else askPack();
        });
        action.setAlpha(busy() ? 0.4f : 1f);

        if (wide) {
            LinearLayout columns = new LinearLayout(this);
            columns.setPadding(dp(10), 0, dp(10), 0);
            LinearLayout menu = column();
            menu.addView(switches);
            menu.addView(tabs, spaced(8));
            ScrollView left = new ScrollView(this);
            left.addView(menu);
            columns.addView(left, new LinearLayout.LayoutParams(dp(140), -1));
            boolean info = model.tab == INFO;
            columns.addView(scroll, new LinearLayout.LayoutParams(0, -1, info ? 0.8f : 1.3f));
            LinearLayout right = column();
            sideScroll = new ScrollView(this);
            sideScroll.addView(side);
            right.addView(sideScroll, new LinearLayout.LayoutParams(-1, 0, 1));
            bottom.setPadding(dp(6), 0, dp(6), dp(6));
            right.addView(bottom);
            columns.addView(right, new LinearLayout.LayoutParams(0, -1, info ? 1.2f : 1f));
            root.addView(columns, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            bottom.setBackgroundColor(surface);
            bottom.setPadding(dp(16), 0, dp(16), dp(12));
            root.addView(bottom);
        }
        setContentView(root);
        final ScrollView s = scroll, other = sideScroll;
        s.post(() -> s.scrollTo(0, position));
        if (other != null) other.post(() -> other.scrollTo(0, sidePosition));
    }

    /** Yang sudah selesai dilepas centangnya, sisanya menunggu giliran berikutnya. */
    private void finishQueue() {
        for (JobService.Job j : JobService.jobs) {
            if (j.tag == null || !j.allDone()) continue;
            if (j.tag instanceof Pair) {
                ((Pair) j.tag).checked = false;
                ((Pair) j.tag).touched = true;
            } else if (j.tag instanceof Source) {
                ((Source) j.tag).checked = false;
            }
            j.tag = null;
        }
    }

    private List<Source> checkedVideos() {
        List<Source> list = new ArrayList<>();
        for (Source s : model.videos) if (s.checked) list.add(s);
        return list;
    }

    private void buildPack() {
        addFilesButton();
        body.addView(label(tr("Video, audio, subtitle, chapter, gambar, font",
                "Video, audio, subtitle, chapters, images, fonts"), 12, muted, false), spaced(6));

        for (Source source : model.sources) {
            LinearLayout box = card(body);
            LinearLayout title = row();
            title.addView(label(source.name, 15, text, true), weighted());
            title.addView(link("\u2715", v -> remove(source)));
            box.addView(title);
            if (source.kind == Core.ATTACHMENT) {
                box.addView(check(tr("Lampiran", "Attachment") + "  \u00B7  " + source.mime, source.useChapters,
                        on -> source.useChapters = on));
                continue;
            }
            for (Track t : source.tracks) trackRow(box, t);
            if (!source.chapters.isEmpty())
                box.addView(check("Chapter  \u00B7  " + source.chapters.size(), source.useChapters,
                        on -> source.useChapters = on));
        }

        orderCard();

        LinearLayout join = card(side);
        Switch s = new Switch(this);
        s.setText(tr("Sambung video berurutan", "Join videos in sequence"));
        s.setTextColor(text);
        s.setChecked(model.join);
        tint(s);
        s.setOnCheckedChangeListener((b, on) -> model.join = on);
        join.addView(s);
        join.addView(label(tr("Untuk video berformat sama. Urutan track, nama, dan delay tidak berlaku.",
                "For videos with the same format. Track order, names, and delay are ignored."), 12, muted, false));
    }

    private String describe(Track t) {
        String kind = t.isCover() ? "Cover" : t.isPicture() ? tr("Gambar", "Image")
                : t.type.equals("video") ? "Video" : t.type.equals("audio") ? "Audio"
                : t.type.equals("subtitle") ? "Subtitle" : tr("Lampiran", "Attachment");
        StringBuilder s = new StringBuilder(kind);
        if (!t.codec.isEmpty()) s.append("  \u00B7  ").append(t.codec.toUpperCase(Locale.ROOT));
        if (!t.detail.isEmpty()) s.append("  \u00B7  ").append(t.detail);
        if (!t.language.isEmpty()) s.append("  \u00B7  ").append(t.language);
        if (t.type.equals("attachment") && !t.fileName.isEmpty()) s.append("  \u00B7  ").append(t.fileName);
        return s.toString();
    }

    private void trackRow(LinearLayout box, Track t) {
        LinearLayout line = row();
        line.addView(check(describe(t), t.use, on -> t.use = on), weighted());
        if (t.isPlayable()) line.addView(link(t.expanded ? "\u25B4" : "\u25BE", v -> {
            t.expanded = !t.expanded;
            render();
        }));
        box.addView(line);
        if (!t.expanded || !t.isPlayable()) return;
        field(box, tr("Nama track", "Track name"), t.name, v -> t.name = v);
        field(box, tr("Bahasa (ind, eng)", "Language (ind, eng)"), t.language, v -> t.language = v);
        EditText delay = field(box, tr("Delay dalam milidetik (boleh minus)", "Delay in milliseconds (may be negative)"),
                t.delay, v -> t.delay = v);
        delay.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        LinearLayout flags = row();
        flags.addView(check("Default", t.def, on -> t.def = on), weighted());
        flags.addView(check("Forced", t.forced, on -> t.forced = on), weighted());
        box.addView(flags);
    }

    private void orderCard() {
        List<Track> tracks = Core.ordered(model.sources);
        if (tracks.size() < 2) return;
        LinearLayout box = card(side);
        box.addView(label(tr("Urutan track", "Track order"), 15, text, true));
        for (int i = 0; i < tracks.size(); i++) {
            final int at = i;
            Track t = tracks.get(i);
            LinearLayout line = row();
            line.addView(label((i + 1) + ".  " + describe(t), 13, t.use ? text : muted, false), weighted());
            line.addView(link("\u25B2", v -> move(tracks, at, at - 1)));
            line.addView(link("\u25BC", v -> move(tracks, at, at + 1)));
            box.addView(line);
        }
    }

    private void move(List<Track> tracks, int from, int to) {
        if (to < 0 || to >= tracks.size() || busy()) return;
        int order = tracks.get(from).order;
        tracks.get(from).order = tracks.get(to).order;
        tracks.get(to).order = order;
        render();
    }

    private List<Source> media() {
        List<Source> list = new ArrayList<>();
        for (Source s : model.sources) if (s.kind == Core.MEDIA) list.add(s);
        return list;
    }

    private void buildExtract() {
        List<Source> media = media();
        if (media.isEmpty()) {
            addFilesButton();
            body.addView(label(tr("Tambahkan video untuk diekstrak.", "Add a video to extract from."), 14, muted, false),
                    spaced(12));
            return;
        }
        if (model.extractSource >= media.size()) model.extractSource = 0;
        for (int i = 0; i < media.size() && media.size() > 1; i++) {
            final int index = i;
            body.addView(chip(media.get(i).name, model.extractSource == i, v -> {
                model.extractSource = index;
                model.picked.clear();
                render();
            }), spaced(4));
        }
        Source source = media.get(model.extractSource);
        body.addView(label(source.name + "  \u00B7  " + tr("pilih yang mau diekstrak", "choose what to extract"),
                12, muted, false), spaced(8));
        for (Track t : source.tracks) {
            pick("t" + t.index, describe(t), "\u2192 ." + Core.extension(t));
            if (t.type.equals("video") && !t.isPicture())
                pick("s" + t.index, tr("Timestamp video", "Video timestamps"), "format v2 \u2192 .txt");
        }
        if (!source.chapters.isEmpty()) chapterCard(source);
        else if (!tag(source.tags, "CUESHEET").isEmpty()) pick("chapter", "Cue sheet", "\u2192 .cue");
        if (!source.tags.isEmpty()) pick("tags", "Tags", "XML \u2192 .xml");
    }

    private void chapterCard(Source source) {
        LinearLayout box = card(body);
        box.addView(check("Chapter (" + source.chapters.size() + ")", model.picked.contains("chapter"), on -> {
            if (on) model.picked.add("chapter");
            else model.picked.remove("chapter");
            action.setText(tr("Ekstrak", "Extract")
                    + (model.picked.isEmpty() ? "" : " (" + model.picked.size() + ")"));
        }));
        box.addView(label(tr("Format hasil", "Output format"), 12, muted, false));
        LinearLayout formats = row();
        formats.addView(chip("OGM .txt", !model.cue, v -> {
            model.cue = false;
            render();
        }), weighted());
        formats.addView(chip("CUE .cue", model.cue, v -> {
            model.cue = true;
            render();
        }), weighted());
        box.addView(formats, spaced(6));
    }

    private void pick(String key, String title, String detail) {
        LinearLayout box = card(body);
        box.addView(check(title + "\n" + detail, model.picked.contains(key), on -> {
            if (on) model.picked.add(key);
            else model.picked.remove(key);
            action.setText(tr("Ekstrak", "Extract")
                    + (model.picked.isEmpty() ? "" : " (" + model.picked.size() + ")"));
        }));
    }

    private void buildInfo() {
        body.addView(label(tr("Terisi otomatis dari video. Ubah atau kosongkan sesukamu.",
                "Filled in from the video. Change or clear as you like."), 12, muted, false), spaced(4));
        buildCover();
        LinearLayout box = card(side);
        box.addView(label(tr("Judul", "Title"), 12, muted, false));
        field(box, tr("Judul", "Title"), model.info.title, v -> {
            model.info.title = v;
            model.titleEdited = true;
        });
        box.addView(label("Tagline", 12, muted, false), spaced(8));
        field(box, "Tagline", model.info.tagline, v -> {
            model.info.tagline = v;
            model.taglineEdited = true;
        });
        box.addView(label(tr("Deskripsi", "Description"), 12, muted, false), spaced(8));
        EditText description = field(box, tr("Deskripsi", "Description"), model.info.description, v -> {
            model.info.description = v;
            model.descriptionEdited = true;
        });
        description.setSingleLine(false);
        description.setMinLines(3);
    }

    private void buildCover() {
        String path = model.info.coverPath;
        if (path == null && !model.info.removeCover)
            for (Source s : model.sources) if (s.coverFile != null) {
                path = s.coverFile;
                break;
            }
        Bitmap picture = path == null ? null : decode(path);
        if (picture != null) {
            ImageView image = new ImageView(this);
            image.setImageBitmap(picture);
            image.setAdjustViewBounds(true);
            image.setMaxHeight(dp(220));
            image.setContentDescription("Cover");
            body.addView(image, spaced(8));
        }
        boolean has = picture != null || path == null && !model.info.removeCover && hasCover();
        if (model.info.removeCover) body.addView(label(tr("Cover akan dihapus", "Cover will be removed"),
                13, muted, false), spaced(8));
        LinearLayout buttons = row();
        LinearLayout first = column();
        buttons.addView(first, weighted());
        button(first, has ? tr("Ganti cover", "Change cover") : tr("+ Tambah cover", "+ Add cover"), soft, ink, v -> {
            if (busy()) return;
            Intent i = openDocument("image/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/jpeg", "image/png"});
            startActivityForResult(i, COVER);
        });
        if (has) {
            LinearLayout second = column();
            second.setPadding(dp(8), 0, 0, 0);
            buttons.addView(second, weighted());
            button(second, tr("Hapus", "Remove"), soft, ink, v -> {
                if (busy()) return;
                model.info.coverPath = null;
                model.info.removeCover = true;
                render();
            });
        }
        body.addView(buttons);
    }

    private static Bitmap decode(String path) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, options);
        int sample = 1;
        while (options.outHeight / sample > 1024 || options.outWidth / sample > 1024) sample *= 2;
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, options);
    }

    private boolean hasCover() {
        for (Source s : model.sources) for (Track t : s.tracks) if (t.isCover()) return true;
        return false;
    }

    private void buildProgress(LinearLayout parent) {
        LinearLayout box = card(parent);
        progressTitle = label("", 16, text, true);
        box.addView(progressTitle);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setProgressTintList(ColorStateList.valueOf(accent));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(accent));
        box.addView(progressBar, spaced(8));
        progressDetail = label("", 12, muted, false);
        box.addView(progressDetail);
        button(box, tr("Batal", "Cancel"), soft, ink, v -> JobService.cancel());
        updateProgress();
    }

    private void updateProgress() {
        int p = JobService.percent;
        progressTitle.setText(JobService.title());
        progressBar.setIndeterminate(p < 0);
        progressBar.setProgress(Math.max(0, p));
        progressDetail.setText((JobService.eta >= 0 ? JobService.etaText + " " + Core.remaining(JobService.eta,
                units()) + "\n" : "")
                + (JobService.bytes > 0 ? size(JobService.bytes) + "  \u00B7  " : "")
                + tr("boleh ditinggal", "you can leave the app"));
    }

    private void buildResult() {
        if (JobService.batch) {
            buildSummary();
            return;
        }
        LinearLayout box = card(body);
        box.addView(label(JobService.result, 16, text, true));
        for (JobService.Job j : JobService.jobs) for (JobService.Step step : j.steps) {
            String name = step.splitDir != null && step.done
                    ? step.fileName + " (" + step.saved.size() + tr(" bagian", " parts") + ")" : step.fileName;
            if (j.steps.size() == 1 && !step.done) continue;
            String state = !step.done ? tr("Tidak tersimpan", "Not saved")
                    + (step.reason.isEmpty() ? "" : ": " + step.reason)
                    : step.incomplete ? tr("Tersimpan tidak lengkap (_peringatan)", "Saved incomplete (_peringatan)")
                    : tr("Tersimpan", "Saved");
            resultRow(box, (step.done && !step.incomplete ? "\u2713  " : "!  ") + name, state, step);
        }
        if (JobService.usedTemp) box.addView(label(tempNote(), 12, muted, false), spaced(6));
        if (JobService.error != null) {
            TextView e = label(JobService.error, 12, muted, false);
            e.setTextIsSelectable(true);
            box.addView(e, spaced(6));
        }
        button(box, tr("Tutup", "Close"), soft, ink, v -> {
            JobService.result = null;
            render();
        });
    }

    private String tempNote() {
        return tr("Lokasi tujuan tidak mendukung tulis langsung, jadi memakai file sementara.",
                "This destination cannot be written directly, so a temporary file was used.");
    }

    private void resultRow(LinearLayout box, String title, String state, JobService.Step step) {
        LinearLayout line = row();
        LinearLayout names = column();
        names.addView(label(title, 14, text, true));
        TextView detail = label(state, 12, muted, false);
        detail.setTextIsSelectable(true);
        names.addView(detail);
        line.addView(names, weighted());
        if (step != null && step.done && !step.saved.isEmpty())
            line.addView(link(tr("Buka", "Open"), v -> open(step.saved.get(0))));
        box.addView(line, spaced(10));
    }

    private void open(Uri uri) {
        String name = name(uri).toLowerCase(Locale.ROOT);
        String ext = name.substring(name.lastIndexOf('.') + 1);
        String mime = ext.equals("mkv") ? "video/x-matroska"
                : ext.matches("txt|srt|ass|vtt") ? "text/plain"
                : android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(uri, mime == null ? "*/*" : mime);
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (Exception e) {
            notice(tr("Tidak ada aplikasi yang bisa membuka file ini.", "No app can open this file."));
        }
    }

    private void onJob() {
        showQuestion();
        if (JobService.running && progressBar != null) {
            updateProgress();
        } else {
            if (!JobService.running) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            render();
        }
    }

    // ---------- dialog ----------

    private void choose(String[] names, String[] codes, String preference, Runnable after) {
        if (busy()) return;
        String now = getPreferences(MODE_PRIVATE).getString(preference, "auto");
        int checked = java.util.Arrays.asList(codes).indexOf(now);
        new AlertDialog.Builder(this).setSingleChoiceItems(names, checked, (dialog, which) -> {
            getPreferences(MODE_PRIVATE).edit().putString(preference, codes[which]).apply();
            dialog.dismiss();
            after.run();
        }).show();
    }

    private String themeName(int i) {
        return tr(Core.THEME_NAMES_ID[i], Core.THEME_NAMES[i]);
    }

    /** Popup kecil di bawah tombol tema: dua baris bulatan warna. */
    private void chooseTheme(View anchor) {
        if (busy()) return;
        LinearLayout box = column();
        box.setPadding(dp(12), dp(12), dp(12), dp(8));
        GradientDrawable back = rounded(surface, 16);
        back.setStroke(dp(1), soft);
        box.setBackground(back);
        int at = Math.max(0, java.util.Arrays.asList(Core.THEMES).indexOf(theme));
        TextView title = label(tr("Tema", "Theme") + ": " + themeName(at), 14, text, true);
        title.setPadding(dp(4), 0, 0, dp(6));
        box.addView(title);
        android.widget.PopupWindow popup = new android.widget.PopupWindow(box, -2, -2, true);
        LinearLayout line = null;
        for (int i = 0; i < Core.THEMES.length; i++) {
            if (i % 6 == 0) {
                line = row();
                box.addView(line);
            }
            final String code = Core.THEMES[i];
            boolean selected = code.equals(theme);
            String[] colors = Core.palette(code);
            TextView dot = label(selected ? "\u2713" : "", 14, Color.parseColor(
                    code.equals("light") || code.equals("yellow") || code.equals("lime") || code.equals("blue")
                            ? "#1B1C22" : "#FFFFFF"), true);
            dot.setGravity(Gravity.CENTER);
            GradientDrawable fill = new GradientDrawable();
            fill.setShape(GradientDrawable.OVAL);
            fill.setColor(Color.parseColor(code.equals("light") ? "#FFFFFF"
                    : code.equals("dark") ? "#101114" : colors[4]));
            if (selected) fill.setStroke(dp(3), ink);
            else fill.setStroke(dp(1), Color.parseColor("#80808080"));
            dot.setBackground(fill);
            dot.setContentDescription(themeName(i));
            dot.setOnClickListener(v -> {
                popup.dismiss();
                if (code.equals(theme)) return;
                getPreferences(MODE_PRIVATE).edit().putString("theme", code).apply();
                recreate();
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(34), dp(34));
            p.setMargins(dp(5), dp(5), dp(5), dp(5));
            line.addView(dot, p);
        }
        popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        if (Build.VERSION.SDK_INT >= 21) popup.setElevation(dp(8));
        themes = popup;
        popup.showAsDropDown(anchor, -dp(220), 0);
    }

    private void chooseRotation() {
        choose(new String[]{tr("Otomatis (ikut sensor)", "Automatic (sensor)"),
                tr("Ikuti sistem", "Follow system"), tr("Potret", "Portrait"), tr("Lanskap", "Landscape")},
                new String[]{"auto", "system", "portrait", "landscape"}, "rotation", this::applyRotation);
    }

    private void chooseLanguage() {
        choose(new String[]{tr("Otomatis (ikut HP)", "Automatic (follow phone)"), "Indonesia", "English",
                        "\u0420\u0443\u0441\u0441\u043A\u0438\u0439", "\u65E5\u672C\u8A9E", "\uD55C\uAD6D\uC5B4",
                        "\u7B80\u4F53\u4E2D\u6587", "Espa\u00F1ol", "\u0939\u093F\u0928\u094D\u0926\u0940"},
                new String[]{"auto", "id", "en", "ru", "ja", "ko", "zh", "es", "hi"}, "language", this::recreate);
    }

    private void showAbout() {
        StringBuilder about = new StringBuilder("MKV Packer 4.5\n" + tr("Tim developer", "Developer team") + ": Alharobi\n\n");
        for (String file : new String[]{"LICENSE.txt", "LGPL-3.0.txt"}) {
            try (java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(getAssets().open(file), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) about.append(line).append('\n');
                about.append('\n');
            } catch (java.io.IOException e) {
                about.append(file).append('\n');
            }
        }
        TextView view = label(about.toString(), 13, text, false);
        view.setTextIsSelectable(true);
        view.setPadding(dp(20), dp(16), dp(20), dp(16));
        ScrollView s = new ScrollView(this);
        s.addView(view);
        new AlertDialog.Builder(this).setView(s).setPositiveButton(tr("Tutup", "Close"), null).show();
    }

    // ---------- membaca file ----------

    private Intent openDocument(String type) {
        // GET_CONTENT: selain Files, galeri dan file manager lain ikut tercantum
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(type);
        return i;
    }

    private void addFilesButton() {
        button(body, tr("+  Tambah file", "+  Add files"), soft, ink, v -> {
            if (busy()) return;
            Intent i = openDocument("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, PICK);
        });
    }

    private void remove(Source source) {
        if (busy()) return;
        model.sources.remove(source);
        model.picked.clear();
        model.extractSource = 0;
        if (model.sources.isEmpty()) {
            model.info.title = model.info.tagline = model.info.description = "";
            model.info.coverPath = null;
            model.info.removeCover = false;
            model.titleEdited = model.taglineEdited = model.descriptionEdited = false;
            model.notice = "";
        }
        render();
    }

    private void addFiles(List<Uri> uris) {
        model.loading = true;
        model.notice = "";
        render();
        new Thread(() -> {
            for (Uri uri : uris) {
                Source source = null;
                try {
                    source = read(uri);
                } catch (Exception ignored) {
                }
                final Source loaded = source;
                final String name = loaded == null ? name(uri) : loaded.name;
                runOnUiThread(() -> {
                    if (loaded == null) model.notice += tr("Tidak bisa dibaca: ", "Cannot read: ") + name + "\n";
                    else accept(loaded);
                    if (current != null) current.render();
                });
            }
            runOnUiThread(() -> {
                model.loading = false;
                if (current != null) current.render();
            });
        }).start();
    }

    private void accept(Source source) {
        for (Track t : source.tracks) t.order = model.nextOrder++;
        model.sources.add(source);
        if (source.kind != Core.MEDIA) return;
        if (!model.titleEdited && model.info.title.isEmpty()) model.info.title = tag(source.tags, "title");
        if (!model.taglineEdited && model.info.tagline.isEmpty()) model.info.tagline = tag(source.tags, "SUBTITLE");
        if (!model.descriptionEdited && model.info.description.isEmpty())
            model.info.description = tag(source.tags, "DESCRIPTION");
    }

    private static String tag(Map<String, String> tags, String name) {
        for (Map.Entry<String, String> e : tags.entrySet())
            if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
        return "";
    }

    private static void copyTags(JSONObject from, Map<String, String> to) {
        if (from == null) return;
        for (Iterator<String> keys = from.keys(); keys.hasNext(); ) {
            String key = keys.next();
            to.put(key, from.optString(key));
        }
    }

    private File copyToCache(Uri uri, String name) throws Exception {
        File file = new File(getCacheDir(), name);
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
        return file;
    }

    private Source read(Uri uri) throws Exception {
        Source source = new Source();
        source.uri = uri;
        source.name = name(uri);
        source.size = fileSize(uri);
        String lower = source.name.toLowerCase(Locale.ROOT);
        String mime = String.valueOf(getContentResolver().getType(uri));

        if ((lower.endsWith(".txt") || lower.endsWith(".xml") || lower.endsWith(".cue")) && source.size < 2_000_000) {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0 && bytes.size() < 2_000_000) bytes.write(buffer, 0, n);
            }
            source.chapters.addAll(Core.parseChapters(bytes.toString("UTF-8")));
            if (source.chapters.isEmpty()) return null;
            source.kind = Core.CHAPTERS;
            return source;
        }

        boolean font = lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc");
        if (font || mime.startsWith("image/")) {
            source.kind = Core.ATTACHMENT;
            source.mime = font ? (lower.endsWith(".otf") ? "application/vnd.ms-opentype" : "application/x-truetype-font") : mime;
            File folder = new File(getCacheDir(), "lampiran" + System.nanoTime());
            folder.mkdirs();
            source.filePath = copyToCache(uri, folder.getName() + "/" + source.name.replace('/', '_')).getAbsolutePath();
            return source;
        }

        MediaInformation info = FFprobeKit
                .getMediaInformation(FFmpegKitConfig.getSafParameterForRead(this, uri))
                .getMediaInformation();
        if (info == null || info.getStreams() == null || info.getStreams().isEmpty()) return null;
        try {
            source.duration = Double.parseDouble(info.getDuration());
        } catch (Exception ignored) {
        }
        copyTags(info.getTags(), source.tags);
        for (StreamInformation s : info.getStreams()) {
            Track t = new Track();
            t.index = s.getIndex().intValue();
            t.type = s.getType() == null ? "" : s.getType();
            t.codec = s.getCodec() == null ? "" : s.getCodec();
            copyTags(s.getTags(), t.tags);
            t.language = tag(t.tags, "language");
            t.name = tag(t.tags, "title");
            t.fileName = tag(t.tags, "filename");
            t.mime = tag(t.tags, "mimetype");
            JSONObject all = s.getAllProperties();
            if (all != null) {
                JSONObject d = all.optJSONObject("disposition");
                if (d != null) {
                    t.def = d.optInt("default") == 1;
                    t.forced = d.optInt("forced") == 1;
                    t.attachedPic = d.optInt("attached_pic") == 1;
                }
                t.bitrate = all.optLong("bit_rate");
                if (t.type.equals("video") && all.optInt("width") > 0)
                    t.detail = all.optInt("width") + "\u00D7" + all.optInt("height");
            }
            source.tracks.add(t);
        }
        if (info.getChapters() != null) {
            for (com.arthenica.ffmpegkit.Chapter c : info.getChapters()) {
                long start = Math.round(Double.parseDouble(c.getStartTime()) * 1000);
                long end = Math.round(Double.parseDouble(c.getEndTime()) * 1000);
                JSONObject tags = c.getTags();
                source.chapters.add(new Core.Chapter(start, end, tags == null ? "" : tags.optString("title", "")));
            }
        }
        markVtt(source);
        Core.estimate(source);
        for (Track t : source.tracks) {
            if (!t.isCover()) continue;
            File file = new File(getCacheDir(), "cover_tampil" + System.nanoTime() + "." + Core.extension(t));
            FFmpegKit.executeWithArguments(Core.extract(t, FFmpegKitConfig.getSafParameterForRead(this, uri),
                    file.getAbsolutePath()));
            if (file.length() > 0) source.coverFile = file.getAbsolutePath();
            break;
        }
        return source;
    }

    /** FFmpeg tidak mengenali S_TEXT/WEBVTT: dikenali sendiri dari header MKV. */
    private void markVtt(Source source) {
        for (Track t : source.tracks) {
            if (!t.type.equals("subtitle") || !t.codec.isEmpty() && !t.codec.equals("none") && !t.codec.equals("unknown")) continue;
            try (ParcelFileDescriptor p = getContentResolver().openFileDescriptor((Uri) source.uri, "r");
                 java.io.FileInputStream in = new java.io.FileInputStream(p.getFileDescriptor())) {
                Vtt.Info found = Vtt.track(in.getChannel(), t.index);
                if (found != null && found.codec.startsWith("S_TEXT/WEBVTT")) {
                    t.codec = "webvtt";
                    t.mkvVtt = true;
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static String readVtt(android.content.Context app, Uri uri, int index) throws Exception {
        try (ParcelFileDescriptor p = app.getContentResolver().openFileDescriptor(uri, "r");
             java.io.FileInputStream in = new java.io.FileInputStream(p.getFileDescriptor())) {
            return Vtt.extract(in.getChannel(), index);
        }
    }

    private String name(Uri uri) {
        if ("file".equals(uri.getScheme()) && uri.getLastPathSegment() != null) return uri.getLastPathSegment();
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int column = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) return c.getString(column);
            }
        }
        return "file";
    }

    private long fileSize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int column = c.getColumnIndex(OpenableColumns.SIZE);
                if (column >= 0 && c.getLong(column) > 0) return c.getLong(column);
            }
        } catch (Exception ignored) {
        }
        // sebagian file manager tidak memberi ukuran
        try (ParcelFileDescriptor p = getContentResolver().openFileDescriptor(uri, "r")) {
            return Math.max(0, p.getStatSize());
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------- menjalankan ----------

    private File work() {
        File dir = getExternalCacheDir();
        return dir != null ? dir : getCacheDir();
    }

    private double totalDuration() {
        double total = 0;
        for (Source s : media()) total = model.join ? total + s.duration : Math.max(total, s.duration);
        return total;
    }

    private void notice(String message) {
        model.notice = message;
        render();
    }

    private void askPack() {
        model.notice = "";
        if (media().isEmpty()) {
            notice(tr("Tambahkan file media dulu.", "Add a media file first."));
            return;
        }
        if (model.join && media().size() < 2) {
            notice(tr("Untuk menyambung, tambahkan minimal 2 video.", "Add at least 2 videos to join."));
            return;
        }
        if (!hasTrack(model.sources)) {
            notice(tr("Pilih minimal satu track.", "Select at least one track."));
            return;
        }
        create("hasil.mkv", "video/x-matroska");
    }

    private void create(String fileName, String mime) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        i.putExtra(Intent.EXTRA_TITLE, fileName);
        startActivityForResult(i, SAVE);
    }

    private String saf(Source source) {
        return FFmpegKitConfig.getSafParameterForRead(this, (Uri) source.uri);
    }

    private String outputName(Source source) {
        return Core.baseName(source.name) + ".mkv";
    }

    private static File writeText(File file, String content) throws Exception {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes("UTF-8"));
        }
        return file;
    }

    /** Langkah gabung untuk sekumpulan file. Perintahnya baru disusun saat dijalankan. */
    private JobService.Step packStep(List<Source> sources, Core.Info info, boolean join, long durationMs)
            throws Exception {
        JobService.Step step = new JobService.Step();
        step.temp = new File(work(), "hasil.mkv");
        step.durationMs = durationMs;
        step.fileName = "hasil.mkv";
        step.direct = true;
        for (Source s : sources) step.estimate += Core.pickedBytes(s);
        if (info.coverPath != null) step.estimate += new File(info.coverPath).length();
        android.content.Context app = getApplicationContext();
        File cache = getCacheDir();
        step.command = output -> {
            String chapterFile = null;
            for (Source s : sources) {
                if (s.kind == Core.CHAPTERS && s.useChapters) {
                    chapterFile = writeText(new File(cache, "chapter.txt"), Core.toFfmetadata(s.chapters, durationMs))
                            .getAbsolutePath();
                    break;
                }
            }
            Core.Paths paths = s -> s.uri == null ? s.filePath
                    : FFmpegKitConfig.getSafParameterForRead(app, (Uri) s.uri);
            if (join) {
                StringBuilder list = new StringBuilder();
                for (Source s : sources) if (s.kind == Core.MEDIA) list.append("file '").append(paths.input(s)).append("'\n");
                File file = writeText(new File(cache, "daftar.txt"), list.toString());
                return Core.join(sources, info, file.getAbsolutePath(), chapterFile, output);
            }
            return Core.mux(withVtt(app, cache, sources), info, paths, chapterFile, output);
        };
        return step;
    }

    /** Track WebVTT di dalam MKV disalin dulu ke file .vtt agar bisa ikut digabung. */
    private static List<Source> withVtt(android.content.Context app, File cache, List<Source> sources) {
        List<Source> out = new ArrayList<>();
        int number = 0;
        for (Source s : sources) {
            boolean found = false;
            for (Track t : s.tracks) found |= t.mkvVtt && t.use;
            if (!found) {
                out.add(s);
                continue;
            }
            Source rest = new Source();
            rest.uri = s.uri;
            rest.name = s.name;
            rest.duration = s.duration;
            rest.useChapters = s.useChapters;
            rest.chapters.addAll(s.chapters);
            rest.tags.putAll(s.tags);
            out.add(rest);
            for (Track t : s.tracks) {
                if (!t.mkvVtt) {
                    rest.tracks.add(t);
                    continue;
                }
                if (!t.use) continue;
                try {
                    String text = readVtt(app, (Uri) s.uri, t.index);
                    if (text == null) continue;
                    Source extra = new Source();
                    extra.filePath = writeText(new File(cache, "sub" + (number++) + ".vtt"), text).getAbsolutePath();
                    extra.uri = null;
                    extra.useChapters = false;
                    Track copy = new Track();
                    copy.index = 0;
                    copy.order = t.order;
                    copy.type = t.type;
                    copy.codec = t.codec;
                    copy.name = t.name;
                    copy.language = t.language;
                    copy.delay = t.delay;
                    copy.def = t.def;
                    copy.forced = t.forced;
                    extra.tracks.add(copy);
                    out.add(extra);
                } catch (Exception e) {
                    throw new IllegalStateException("WebVTT: " + e);
                }
            }
        }
        return out;
    }

    private static boolean hasTrack(List<Source> sources) {
        for (Source s : sources) if (s.kind == Core.MEDIA) for (Track t : s.tracks) if (t.use) return true;
        return false;
    }

    private void run(List<JobService.Job> jobs, boolean batch, String running, String done) {
        JobService.units = units();
        JobService.etaText = tr("Sisa waktu \u00B1", "Time left \u00B1");
        JobService.jobs = jobs;
        JobService.batch = batch;
        // ekstrak satuan: track yang gagal tidak menghentikan yang lain
        boolean extracting = !jobs.isEmpty() && !jobs.get(0).steps.isEmpty() && jobs.get(0).steps.get(0).splitDir == null
                && model.tab == EKSTRAK;
        JobService.policy = batch ? model.policy : extracting ? JobService.WARN : JobService.STOP;
        JobService.runningText = running;
        JobService.doneText = done;
        JobService.notesText = tr("Selesai dengan catatan", "Finished with notes");
        JobService.failText = tr("Gagal", "Failed");
        JobService.cancelText = tr("Dibatalkan", "Cancelled");
        JobService.askText = tr("gagal diproses, ketuk untuk memilih", "failed, tap to choose");
        JobService.cancelLabel = tr("Batal", "Cancel");
        model.notice = "";
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        JobService.start(this);
        render();
    }

    private void startPack(Uri file) {
        try {
            JobService.Step step = packStep(model.sources, model.info, model.join, Math.round(totalDuration() * 1000));
            step.destination = file;
            step.fileName = name(file);
            JobService.Job job = new JobService.Job();
            job.label = step.fileName;
            job.steps.add(step);
            review(Collections.singletonList(job), false, file, false, false, tr("Kemas", "Pack"),
                    tr("Mengemas", "Packing"), tr("Selesai", "Done"));
        } catch (Exception e) {
            notice(e.toString());
        }
    }

    private void askExtract() {
        if (media().isEmpty() || model.picked.isEmpty()) {
            notice(tr("Pilih dulu yang mau diekstrak.", "Choose what to extract first."));
            return;
        }
        model.notice = "";
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), FOLDER_EXTRACT);
    }

    private JobService.Step textStep(Uri folder, String fileName, String content) {
        JobService.Step step = new JobService.Step();
        step.folder = folder;
        step.fileName = fileName;
        step.text = content;
        step.estimate = content.getBytes().length;
        step.exact = true;
        return step;
    }

    private JobService.Step trackStep(Uri folder, Source source, Track t, String fileName) {
        JobService.Step step = new JobService.Step();
        step.folder = folder;
        step.fileName = fileName;
        step.temp = new File(work(), "ekstrak" + t.index + "." + Core.extension(t));
        step.durationMs = Math.round(source.duration * 1000);
        step.direct = !t.isPicture() && !t.type.equals("attachment");
        step.estimate = t.bytes;
        step.exact = t.exact;
        android.content.Context app = getApplicationContext();
        if (t.mkvVtt) {
            step.maker = () -> readVtt(app, (Uri) source.uri, t.index);
            step.direct = false;
            step.temp = null;
            return step;
        }
        step.command = output -> Core.extract(t, FFmpegKitConfig.getSafParameterForRead(app, (Uri) source.uri),
                output);
        return step;
    }

    private JobService.Step timestampStep(Uri folder, Source source, Track t, String fileName) {
        JobService.Step step = new JobService.Step();
        step.folder = folder;
        step.fileName = fileName;
        // kira-kira 12 byte per frame
        step.estimate = Math.round(source.duration * 30 * 12);
        android.content.Context app = getApplicationContext();
        step.probe = output -> new String[]{"-v", "error", "-select_streams", String.valueOf(t.index), "-show_entries",
                "packet=pts_time", "-of", "csv=p=0", FFmpegKitConfig.getSafParameterForRead(app, (Uri) source.uri)};
        return step;
    }

    private void startExtract(Uri folder) {
        List<Source> media = media();
        if (media.isEmpty()) return;
        Source source = media.get(Math.min(model.extractSource, media.size() - 1));
        String base = Core.baseName(source.name);
        JobService.Job job = new JobService.Job();
        job.label = source.name;
        for (Track t : source.tracks) {
            if (model.picked.contains("t" + t.index))
                job.steps.add(trackStep(folder, source, t, base + "_" + t.index + "." + Core.extension(t)));
            if (model.picked.contains("s" + t.index))
                job.steps.add(timestampStep(folder, source, t, base + "_" + t.index + "_timestamps.txt"));
        }
        if (model.picked.contains("chapter")) {
            if (source.chapters.isEmpty())
                job.steps.add(textStep(folder, base + ".cue", tag(source.tags, "CUESHEET")));
            else if (model.cue)
                job.steps.add(textStep(folder, base + ".cue", Core.toCue(source.chapters, source.name)));
            else job.steps.add(textStep(folder, base + "_chapter.txt", Core.toOgm(source.chapters)));
        }
        if (model.picked.contains("tags"))
            job.steps.add(textStep(folder, base + "_tags.xml", Core.tagsXml(source)));
        if (!job.steps.isEmpty())
            review(Collections.singletonList(job), false, folder, true, false, tr("Ekstrak", "Extract"),
                    tr("Mengekstrak", "Extracting"), tr("Ekstrak selesai", "Extraction done"));
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || JobService.running) return;
        if (request == PICK) {
            addFiles(uris(data));
        } else if (request == COVER) {
            try {
                boolean png = "image/png".equals(getContentResolver().getType(data.getData()));
                model.info.coverPath = copyToCache(data.getData(), png ? "cover.png" : "cover.jpg").getAbsolutePath();
                model.info.removeCover = false;
                render();
            } catch (Exception e) {
                notice(e.toString());
            }
        } else if (request == SAVE) {
            startPack(data.getData());
        } else if (request == FOLDER_SPLIT) {
            startSplit(data.getData(), false);
        } else if (request == FOLDER_SPLIT_BATCH) {
            startSplit(data.getData(), true);
        } else if (request == PICK_SPLIT) {
            addSplit(uris(data));
        } else if (request == FOLDER_EXTRACT) {
            startExtract(data.getData());
        } else if (request == PICK_BATCH) {
            addBatch(uris(data));
        } else if (request == PICK_PAIR && model.open != null) {
            addToPair(model.open, uris(data));
        } else if (request == PICK_SHARED) {
            addShared(uris(data));
        } else if (request == PICK_VIDEOS) {
            addVideos(uris(data));
        } else if (request == FOLDER_BATCH_PACK) {
            startBatchPack(data.getData());
        } else if (request == FOLDER_BATCH_EXTRACT) {
            startBatchExtract(data.getData());
        }
    }

    // ---------- batch ----------

    private static List<Uri> uris(Intent data) {
        List<Uri> list = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++)
                list.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            list.add(data.getData());
        }
        return list;
    }

    private void pickMany(int request) {
        if (busy()) return;
        Intent i = openDocument("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, request);
    }

    private void modeSwitch(LinearLayout parent, boolean batch, Toggle set) {
        LinearLayout box = row();
        box.setBackground(rounded(surface, 12));
        box.setPadding(dp(3), dp(3), dp(3), dp(3));
        String[] names = {tr("Satuan", "Single"), "Batch"};
        for (int i = 0; i < 2; i++) {
            final boolean value = i == 1;
            TextView t = label(names[i], 13, batch == value ? onAccent : muted, false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(7), 0, dp(7));
            if (batch == value) t.setBackground(rounded(accent, 9));
            t.setOnClickListener(v -> {
                if (busy()) return;
                set.set(value);
                model.notice = "";
                scroll = sideScroll = null;
                render();
            });
            box.addView(t, weighted());
        }
        parent.addView(box, spaced(4));
    }

    /** Selama proses berjalan isian tidak bisa diubah. */
    private static void lock(View view) {
        view.setEnabled(false);
        view.setClickable(false);
        if (view instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) lock(((ViewGroup) view).getChildAt(i));
    }

    private List<Source> checkedSplit() {
        List<Source> list = new ArrayList<>();
        for (Source s : model.splitList) if (s.checked) list.add(s);
        return list;
    }

    private String sourceDetail(Source s) {
        long seconds = Math.round(s.duration);
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                + "  \u00B7  " + size(s.size);
    }

    private void buildSplit() {
        button(body, tr("+  Tambah file", "+  Add files"), soft, ink, v -> pickMany(PICK_SPLIT));
        String example = "video";
        if (!model.splitBatch) {
            Source s = model.splitOne;
            if (s != null) {
                LinearLayout box = card(body);
                LinearLayout line = row();
                line.addView(label(s.name, 15, text, true), weighted());
                line.addView(link("\u2715", v -> {
                    if (busy()) return;
                    model.splitOne = null;
                    render();
                }));
                box.addView(line);
                box.addView(label(sourceDetail(s), 12, muted, false));
                example = Core.baseName(s.name);
            }
        } else if (!model.splitList.isEmpty()) {
            LinearLayout list = card(body);
            for (Source s : model.splitList) {
                LinearLayout line = row();
                line.addView(check(s.name + "\n" + sourceDetail(s), s.checked, on -> {
                    s.checked = on;
                    action.setText(tr("Pecah ", "Split ") + checkedSplit().size() + tr(" file", " files"));
                }), weighted());
                line.addView(link("\u00D7", v -> {
                    if (busy()) return;
                    model.splitList.remove(s);
                    render();
                }));
                list.addView(line);
            }
            example = Core.baseName(model.splitList.get(0).name);
        }

        LinearLayout box = card(side);
        String[] modes = {tr("Durasi", "Duration"), tr("Ukuran", "Size")};
        LinearLayout choices = row();
        for (int i = 0; i < modes.length; i++) {
            final int mode = i + 1;
            choices.addView(chip(modes[i], model.splitMode == mode, v -> {
                if (busy() || model.splitMode == mode) return;
                model.splitMode = mode;
                model.splitValue = mode == 1 ? "10" : "700";
                render();
            }), weighted());
        }
        box.addView(choices, spaced(6));
        box.addView(label(model.splitMode == 1 ? tr("Menit per bagian", "Minutes per part")
                : tr("MB per bagian", "MB per part"), 12, muted, false), spaced(8));
        EditText value = field(box, "", model.splitValue, v -> model.splitValue = v);
        value.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        box.addView(check(tr("Bawa chapter", "Carry chapters"), model.keepChapters, on -> model.keepChapters = on));
        box.addView(label(tr("Potongan mengikuti keyframe, ukuran hanya perkiraan.",
                "Cuts follow keyframes; sizes are approximate."), 12, muted, false));

        LinearLayout names = card(side);
        names.addView(label(tr("Contoh nama hasil", "Example output names"), 12, muted, false));
        names.addView(label(example + "_001.mkv\n" + example + "_002.mkv", 14, text, true));

        if (model.splitBatch) {
            LinearLayout settings = card(side);
            queueOption(settings);
            option(settings, tr("Jika ada yang gagal", "If something fails"), policies()[model.policy],
                    () -> new AlertDialog.Builder(this).setItems(policies(), (d, which) -> {
                        model.policy = which;
                        render();
                    }).show());
        }
    }

    private void addSplit(List<Uri> uris) {
        final boolean batch = model.splitBatch;
        List<Source> added = new ArrayList<>();
        load(uris, (uri, name) -> {
            Source source = readOrFail(uri);
            if (source.kind != Core.MEDIA || !source.hasVideo() && source.duration <= 0) throw new java.io.IOException();
            added.add(source);
        }, () -> {
            if (added.isEmpty()) return;
            if (batch) model.splitList.addAll(added);
            else model.splitOne = added.get(0);
        });
    }

    private void askSplit() {
        model.notice = "";
        if (model.splitBatch ? checkedSplit().isEmpty() : model.splitOne == null) {
            notice(tr("Tambahkan video dulu.", "Add a video first."));
            return;
        }
        if (number(model.splitValue) <= 0) {
            notice(tr("Isi nilai split dengan angka lebih dari 0.", "Enter a split value greater than 0."));
            return;
        }
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),
                model.splitBatch ? FOLDER_SPLIT_BATCH : FOLDER_SPLIT);
    }

    private void startSplit(Uri folder, boolean batch) {
        try {
            List<Source> videos = batch ? checkedSplit() : new ArrayList<>();
            if (!batch && model.splitOne != null) videos.add(model.splitOne);
            List<JobService.Job> jobs = new ArrayList<>();
            double value = number(model.splitValue);
            for (Source source : videos) {
                int order = 0;
                for (Track t : source.tracks) t.order = order++;
                Core.Info info = new Core.Info();
                info.title = tag(source.tags, "title");
                info.tagline = tag(source.tags, "SUBTITLE");
                info.description = tag(source.tags, "DESCRIPTION");
                JobService.Step step = packStep(Collections.singletonList(source), info, false,
                        Math.round(source.duration * 1000));
                step.folder = folder;
                step.fileName = outputName(source);
                step.splitDir = new File(work(), "split");
                step.splitSeconds = model.splitMode == 1 ? value * 60 : source.size > 0 && source.duration > 0
                        ? Math.max(1, source.duration * value * (1 << 20) / source.size) : 0;
                step.keepChapters = model.keepChapters;
                JobService.Job job = new JobService.Job();
                job.label = source.name;
                job.steps.add(step);
                if (step.splitSeconds <= 0) {
                    // tanpa durasi, ukuran tidak bisa dihitung
                    job.steps.clear();
                    job.reason = tr("durasi tidak diketahui", "unknown duration");
                }
                if (batch) job.tag = source;
                jobs.add(job);
            }
            if (jobs.isEmpty()) return;
            if (!batch && jobs.get(0).steps.isEmpty()) {
                notice(jobs.get(0).reason);
                return;
            }
            review(jobs, batch, folder, true, true, tr("Pecah", "Split"), tr("Memecah", "Splitting"), tr("Selesai", "Done"));
        } catch (Exception e) {
            notice(e.toString());
        }
    }

    private List<Pair> checkedPairs() {
        List<Pair> list = new ArrayList<>();
        for (Pair p : model.pairs) if (p.checked) list.add(p);
        return list;
    }

    private String summary(Pair pair) {
        List<String> languages = new ArrayList<>();
        int subtitles = 0, audio = 0, chapters = 0;
        for (Source s : pair.extra) {
            if (s.kind == Core.CHAPTERS) chapters++;
            else if (Core.fileType(s.name) == Core.T_AUDIO) audio++;
            else {
                subtitles++;
                languages.add(s.language.isEmpty() ? model.defaultLanguage : s.language);
            }
        }
        StringBuilder out = new StringBuilder("1 video");
        if (subtitles > 0) out.append(" \u00B7 ").append(subtitles).append(" subtitle (")
                .append(android.text.TextUtils.join(", ", languages)).append(')');
        if (audio > 0) out.append(" \u00B7 ").append(audio).append(" audio");
        if (chapters > 0) out.append(" \u00B7 chapter");
        if (pair.extra.isEmpty()) out.append(tr(" \u00B7 tanpa file tambahan", " \u00B7 no extra files"));
        return out.toString();
    }

    private void option(LinearLayout box, String name, String value, Runnable open) {
        LinearLayout line = row();
        line.setPadding(0, dp(11), 0, dp(11));
        line.addView(label(name, 14, text, false), weighted());
        line.addView(label(value + "  \u203A", 14, ink, false));
        line.setOnClickListener(v -> {
            if (!busy()) open.run();
        });
        box.addView(line);
    }

    private String[] policies() {
        return new String[]{tr("Tanya saya", "Ask me"), tr("Berhenti", "Stop"), tr("Ulangi (2\u00D7)", "Retry (2\u00D7)"),
                tr("Lewati", "Skip"), tr("Lanjut dgn peringatan", "Continue with warning")};
    }

    private void buildBatchPack() {
        if (model.pairs.isEmpty()) {
            button(body, tr("+  Tambah banyak file", "+  Add many files"), soft, ink, v -> pickMany(PICK_BATCH));
            body.addView(label(tr("Dipasangkan otomatis menurut nama file, mis. ep01.mp4 + ep01.ind.srt",
                    "Paired automatically by file name, e.g. ep01.mp4 + ep01.ind.srt"), 12, muted, false), spaced(6));
        } else {
            LinearLayout box = card(body);
            LinearLayout head = row();
            head.addView(label(model.pairs.size() + tr(" pasangan", " pairs"), 15, text, true), weighted());
            head.addView(link(tr("+ Tambah", "+ Add"), v -> pickMany(PICK_BATCH)));
            box.addView(head);
            for (Pair pair : model.pairs) {
                LinearLayout line = row();
                line.addView(check("", pair.checked, on -> {
                    pair.checked = on;
                    pair.touched = true;
                    action.setText(tr("Kemas ", "Pack ") + checkedPairs().size() + tr(" file", " files"));
                }), new LinearLayout.LayoutParams(-2, -2));
                LinearLayout names = column();
                names.addView(label(pair.name(), 14, text, true));
                names.addView(label(summary(pair), 12, muted, false));
                names.setPadding(0, dp(6), 0, dp(6));
                names.setOnClickListener(v -> openPair(pair));
                line.addView(names, weighted());
                final int at = model.pairs.indexOf(pair);
                line.addView(link("\u25B2", v -> reorder(model.pairs, at, at - 1)));
                line.addView(link("\u25BC", v -> reorder(model.pairs, at, at + 1)));
                box.addView(line);
            }
            body.addView(label(tr("Ketuk pasangan untuk mengubah isinya", "Tap a pair to change its files"),
                    12, muted, false), spaced(6));
        }
        LinearLayout settings = card(side);
        queueOption(settings);
        option(settings, tr("Font & lampiran bersama", "Shared fonts & attachments"), model.shared.size() + " file",
                this::openShared);
        option(settings, tr("Bahasa bawaan", "Default language"), model.defaultLanguage, this::chooseDefaultLanguage);
        option(settings, tr("Jika ada yang gagal", "If something fails"), policies()[model.policy],
                () -> new AlertDialog.Builder(this).setItems(policies(), (d, which) -> {
                    model.policy = which;
                    render();
                }).show());
    }

    private <T> void reorder(List<T> list, int from, int to) {
        if (busy() || to < 0 || to >= list.size()) return;
        Collections.swap(list, from, to);
        render();
    }

    private long internalFree() {
        return new StatFs(work().getAbsolutePath()).getAvailableBytes();
    }

    private int suggestion() {
        List<Long> sizes = new ArrayList<>();
        if (model.tab == SPLIT) {
            for (Source s : checkedSplit()) sizes.add(s.size);
        } else if (model.tab == GABUNG) {
            for (Pair p : checkedPairs()) {
                long one = p.video.size;
                for (Source s : p.extra) one += s.size;
                sizes.add(one);
            }
        } else {
            for (Source s : checkedVideos()) sizes.add(s.size);
        }
        return Core.fit(sizes, internalFree(), model.tab == SPLIT);
    }

    private void queueOption(LinearLayout box) {
        option(box, tr("Maksimal antrean", "Queue limit"), model.queueMode == 0 ? tr("Saran: ", "Suggested: ") + suggestion()
                : model.queueMode == 1 ? String.valueOf(model.queueMax) : tr("Tanpa batas", "Unlimited"), this::openQueue);
    }

    private void openQueue() {
        openSheet(() -> {
            sheetHead(tr("Maksimal antrean", "Queue limit"), tr("Tetap diproses satu per satu", "Still processed one at a time"));
            String[] names = {tr("Saran: ", "Suggested: ") + suggestion() + tr(" file", " files"),
                    tr("Atur sendiri", "Custom"), tr("Tanpa batas", "Unlimited")};
            for (int i = 0; i < 3; i++) {
                final int mode = i;
                sheetBody.addView(chip((model.queueMode == i ? "\u25C9  " : "\u25CB  ") + names[i], model.queueMode == i,
                        v -> {
                            model.queueMode = mode;
                            refreshSheet();
                        }), spaced(8));
            }
            if (model.queueMode == 0) sheetBody.addView(label(tr("Dihitung dari ruang kosong internal (",
                    "Based on free internal storage (") + size(internalFree()) + tr(") dan ukuran file yang dicentang.",
                    ") and the size of ticked files."), 12, muted, false), spaced(8));
            if (model.queueMode == 1) {
                LinearLayout line = row();
                line.addView(chip("\u2212", false, v -> {
                    model.queueMax = Math.max(1, model.queueMax - 1);
                    refreshSheet();
                }), weighted());
                TextView n = label(String.valueOf(model.queueMax), 18, text, true);
                n.setGravity(Gravity.CENTER);
                line.addView(n, weighted());
                line.addView(chip("+", false, v -> {
                    model.queueMax++;
                    refreshSheet();
                }), weighted());
                sheetBody.addView(line, spaced(10));
            }
            done();
        });
    }

    private void chooseDefaultLanguage() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(model.defaultLanguage);
        new AlertDialog.Builder(this)
                .setTitle(tr("Bahasa bawaan (ind, eng, jpn)", "Default language (ind, eng, jpn)"))
                .setView(input)
                .setPositiveButton("OK", (d, w) -> {
                    model.defaultLanguage = input.getText().toString().trim();
                    model.addLanguage = model.defaultLanguage;
                    render();
                })
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .show();
    }

    // ---------- panel bawah ----------

    private Dialog bottomDialog(View content) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView s = new ScrollView(this);
        s.setBackground(rounded(surface, 22));
        s.addView(content);
        dialog.setContentView(s);
        Window w = dialog.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        w.getDecorView().setPadding(0, 0, 0, 0);
        w.setLayout(sheetWidth(), -2);
        return dialog;
    }

    private void openSheet(Runnable content) {
        if (busy() && !model.loading) return;
        if (sheet != null) sheet.dismiss();
        sheetBody = column();
        sheetBody.setPadding(dp(16), dp(20), dp(16), dp(16));
        sheetContent = content;
        content.run();
        sheet = bottomDialog(sheetBody);
        sheet.setOnDismissListener(d -> {
            if (d != sheet) return;
            sheet = null;
            sheetContent = null;
            model.open = null;
            if (!isFinishing()) render();
        });
        sheet.show();
        sheet.getWindow().setLayout(sheetWidth(), -2);
    }

    private int sheetWidth() {
        return landscape() ? Math.min(dp(600), getResources().getDisplayMetrics().widthPixels) : -1;
    }

    private void refreshSheet() {
        if (sheet == null) return;
        sheet.getWindow().setLayout(sheetWidth(), -2);
        sheetBody.removeAllViews();
        sheetContent.run();
    }

    private void sheetHead(String title, String detail) {
        sheetBody.addView(label(title, 17, text, true));
        sheetBody.addView(label(detail, 12, muted, false));
    }

    private void done() {
        button(sheetBody, tr("Selesai", "Done"), accent, onAccent, v -> sheet.dismiss());
    }

    private void fileRow(Source source, String detail, Runnable remove) {
        LinearLayout line = row();
        String ext = source.name.substring(source.name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
        TextView badge = label(ext.length() > 4 ? ext.substring(0, 4) : ext, 10, ink, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(rounded(soft, 9));
        line.addView(badge, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout names = column();
        names.setPadding(dp(10), 0, 0, 0);
        names.addView(label(source.name, 14, text, true));
        names.addView(label(detail, 12, muted, false));
        line.addView(names, weighted());
        line.addView(link("\u00D7", v -> remove.run()));
        sheetBody.addView(line, spaced(10));
    }

    private void openPair(Pair pair) {
        if (busy()) return;
        model.open = pair;
        openSheet(() -> {
            sheetHead(pair.name(), tr("Hanya berlaku untuk video ini", "Applies to this video only"));
            fileRow(pair.video, "Video", () -> {
                model.pairs.remove(pair);
                sheet.dismiss();
            });
            for (Source s : pair.extra) {
                String detail = s.kind == Core.CHAPTERS ? "Chapter"
                        : (Core.fileType(s.name) == Core.T_AUDIO ? "Audio" : "Subtitle") + " \u00B7 "
                        + (s.language.isEmpty() ? model.defaultLanguage : s.language);
                if (s.manual) detail += tr(" \u00B7 ditambahkan manual", " \u00B7 added manually");
                fileRow(s, detail, () -> {
                    pair.extra.remove(s);
                    refreshSheet();
                });
            }
            sheetBody.addView(label(tr("Bahasa file yang ditambahkan", "Language of added files"), 12, muted, false),
                    spaced(10));
            field(sheetBody, "ind", model.addLanguage, v -> model.addLanguage = v);
            button(sheetBody, tr("+ Tambah subtitle / chapter", "+ Add subtitle / chapter"), soft, ink,
                    v -> pickMany(PICK_PAIR));
            if (!model.notice.isEmpty()) sheetBody.addView(label(model.notice, 12, muted, false), spaced(6));
            done();
        });
    }

    private void openShared() {
        openSheet(() -> {
            sheetHead(tr("Font & lampiran bersama", "Shared fonts & attachments"),
                    tr("Disertakan ke setiap hasil kemasan", "Included in every output"));
            if (model.shared.isEmpty())
                sheetBody.addView(label(tr("Belum ada file. Biasanya dipakai untuk font subtitle (TTF/OTF).",
                        "No files yet. Usually used for subtitle fonts (TTF/OTF)."), 13, muted, false), spaced(16));
            for (Source s : model.shared)
                fileRow(s, (s.mime.contains("font") || s.mime.contains("opentype") ? "Font"
                        : tr("Lampiran", "Attachment")) + " \u00B7 " + size(s.size), () -> {
                    model.shared.remove(s);
                    refreshSheet();
                });
            button(sheetBody, tr("+ Tambah file", "+ Add file"), soft, ink, v -> pickMany(PICK_SHARED));
            if (!model.notice.isEmpty()) sheetBody.addView(label(model.notice, 12, muted, false), spaced(6));
            done();
        });
    }

    // ---------- menambah file batch ----------

    private interface Loaded {
        void accept(Uri uri, String name) throws Exception;
    }

    /** Membaca banyak file di latar belakang. */
    private void load(List<Uri> uris, Loaded each, Runnable after) {
        model.loading = true;
        model.notice = "";
        render();
        new Thread(() -> {
            for (Uri uri : uris) {
                String name = name(uri);
                try {
                    each.accept(uri, name);
                } catch (Exception e) {
                    complain(tr("Tidak bisa dibaca: ", "Cannot read: ") + name);
                }
            }
            runOnUiThread(() -> {
                model.loading = false;
                after.run();
                MainActivity a = current;
                if (a == null) return;
                a.render();
                a.refreshSheet();
            });
        }).start();
    }

    private void complain(String message) {
        runOnUiThread(() -> model.notice += message + "\n");
    }

    private Source readOrFail(Uri uri) throws Exception {
        Source source = read(uri);
        if (source == null) throw new java.io.IOException();
        return source;
    }

    private void addBatch(List<Uri> uris) {
        List<String> names = new ArrayList<>();
        for (Pair p : model.pairs) names.add(p.video.name);
        final int existing = names.size();
        for (Uri uri : uris) names.add(name(uri));
        int[] owner = Core.match(names);
        List<Source> read = new ArrayList<>(Collections.nCopies(names.size(), (Source) null));
        final int[] at = {existing};
        load(uris, (uri, name) -> {
            int i = at[0]++;
            int type = Core.fileType(name);
            if (type == Core.T_OTHER) {
                complain(name + tr(": tambahkan lewat Font & lampiran bersama", ": add it under shared attachments"));
            } else if (owner[i] < 0) {
                complain(name + tr(": tidak ada video yang namanya cocok", ": no video with a matching name"));
            } else {
                Source source = readOrFail(uri);
                if (type != Core.T_VIDEO) source.language = Core.languageFromName(name, names.get(owner[i]));
                read.set(i, source);
            }
        }, () -> {
            List<Pair> byIndex = new ArrayList<>(model.pairs);
            final int before = model.pairs.size();
            for (int i = existing; i < names.size(); i++) {
                Pair pair = null;
                if (owner[i] == i && read.get(i) != null) {
                    pair = new Pair();
                    pair.video = read.get(i);
                    model.pairs.add(pair);
                }
                byIndex.add(pair);
            }
            for (int i = existing; i < names.size(); i++) {
                if (owner[i] == i || read.get(i) == null) continue;
                Pair pair = byIndex.get(owner[i]);
                if (pair != null) pair.extra.add(read.get(i));
            }
            Collections.sort(model.pairs.subList(before, model.pairs.size()),
                    (a, b) -> a.video.name.compareToIgnoreCase(b.video.name));
            // pasangan tanpa subtitle tidak dicentang bila yang lain punya
            boolean any = false;
            for (Pair p : model.pairs) any |= hasSubtitle(p);
            for (Pair p : model.pairs) if (!p.touched) p.checked = !any || hasSubtitle(p);
        });
    }

    private static boolean hasSubtitle(Pair pair) {
        for (Source s : pair.extra) if (s.kind == Core.MEDIA && Core.fileType(s.name) == Core.T_SUBTITLE) return true;
        return false;
    }

    private void addToPair(Pair pair, List<Uri> uris) {
        String typed = model.addLanguage.trim();
        List<Source> added = new ArrayList<>();
        load(uris, (uri, name) -> {
            int type = Core.fileType(name);
            if (type == Core.T_VIDEO || type == Core.T_OTHER) {
                complain(name + tr(": bukan subtitle, audio, atau chapter", ": not a subtitle, audio, or chapter file"));
                return;
            }
            Source source = readOrFail(uri);
            source.manual = true;
            String found = Core.languageFromName(name, pair.video.name);
            source.language = found.isEmpty() ? typed : found;
            added.add(source);
        }, () -> pair.extra.addAll(added));
    }

    private void addShared(List<Uri> uris) {
        List<Source> added = new ArrayList<>();
        load(uris, (uri, name) -> {
            int type = Core.fileType(name);
            boolean chapters = false;
            if (type == Core.T_CHAPTER) {
                Source probe = read(uri);
                chapters = probe != null;
            }
            if (type == Core.T_VIDEO || type == Core.T_AUDIO || type == Core.T_SUBTITLE || chapters) {
                complain(name + tr(": tidak bisa dipakai bersama, tambahkan lewat pasangannya",
                        ": cannot be shared, add it to its pair"));
                return;
            }
            Source source = new Source();
            source.uri = uri;
            source.name = name;
            source.size = fileSize(uri);
            source.kind = Core.ATTACHMENT;
            String lower = name.toLowerCase(Locale.ROOT);
            String mime = getContentResolver().getType(uri);
            source.mime = lower.endsWith(".otf") ? "application/vnd.ms-opentype"
                    : lower.endsWith(".ttf") || lower.endsWith(".ttc") ? "application/x-truetype-font"
                    : mime == null ? "application/octet-stream" : mime;
            File folder = new File(getCacheDir(), "lampiran" + System.nanoTime());
            folder.mkdirs();
            source.filePath = copyToCache(uri, folder.getName() + "/" + name.replace('/', '_')).getAbsolutePath();
            added.add(source);
        }, () -> model.shared.addAll(added));
    }

    private void addVideos(List<Uri> uris) {
        List<Source> added = new ArrayList<>();
        load(uris, (uri, name) -> {
            Source source = readOrFail(uri);
            if (source.kind != Core.MEDIA) throw new java.io.IOException();
            added.add(source);
        }, () -> model.videos.addAll(added));
    }

    // ---------- gabung batch ----------

    private void askBatchPack() {
        model.notice = "";
        if (checkedPairs().isEmpty()) {
            notice(tr("Centang minimal satu pasangan.", "Tick at least one pair."));
            return;
        }
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), FOLDER_BATCH_PACK);
    }

    private void startBatchPack(Uri folder) {
        try {
            List<JobService.Job> jobs = new ArrayList<>();
            for (Pair pair : checkedPairs()) {
                List<Source> sources = new ArrayList<>();
                sources.add(pair.video);
                sources.addAll(pair.extra);
                // urutan track: sesuai file; bahasa dari nama file, lalu bahasa bawaan
                int order = 0;
                double duration = pair.video.duration;
                for (Source s : sources) {
                    for (Track t : s.tracks) {
                        t.order = order++;
                        if (s != pair.video) {
                            // dihitung dari tag asli, agar perubahan bahasa bawaan tetap berlaku saat diulang
                            String own = tag(t.tags, "language");
                            t.language = !own.isEmpty() && !own.equals("und") ? own
                                    : s.language.isEmpty() ? model.defaultLanguage : s.language;
                        }
                    }
                }
                sources.addAll(model.shared);
                Core.Info info = new Core.Info();
                info.title = tag(pair.video.tags, "title");
                info.tagline = tag(pair.video.tags, "SUBTITLE");
                info.description = tag(pair.video.tags, "DESCRIPTION");
                JobService.Step step = packStep(sources, info, false, Math.round(duration * 1000));
                step.folder = folder;
                step.fileName = pair.name() + ".mkv";
                JobService.Job job = new JobService.Job();
                job.label = step.fileName;
                job.steps.add(step);
                job.tag = pair;
                jobs.add(job);
            }
            review(jobs, true, folder, true, false, tr("Kemas", "Pack"),
                    tr("Mengemas", "Packing"), tr("Selesai", "Done"));
        } catch (Exception e) {
            notice(e.toString());
        }
    }

    private static double number(String value) {
        try {
            return Double.parseDouble(value.trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---------- ekstrak batch ----------

    private void buildBatchExtract() {
        button(body, tr("+  Tambah banyak video", "+  Add many videos"), soft, ink, v -> pickMany(PICK_VIDEOS));
        if (model.videos.isEmpty()) return;
        LinearLayout list = card(body);
        for (Source s : model.videos) {
            LinearLayout line = row();
            line.addView(check(s.name + "\n" + size(s.size), s.checked, on -> {
                s.checked = on;
                action.setText(tr("Ekstrak dari ", "Extract from ") + checkedVideos().size() + tr(" file", " files"));
            }), weighted());
            final int at = model.videos.indexOf(s);
            line.addView(link("\u25B2", v -> reorder(model.videos, at, at - 1)));
            line.addView(link("\u25BC", v -> reorder(model.videos, at, at + 1)));
            line.addView(link("\u00D7", v -> {
                if (busy()) return;
                model.videos.remove(s);
                render();
            }));
            list.addView(line);
        }
        LinearLayout box = card(side);
        box.addView(label(tr("Ekstrak dari file yang dicentang", "Extract from ticked files"), 15, text, true));
        String[] names = {"Video", "Audio", "Subtitle", "Chapter (OGM)", tr("Lampiran (font, cover)",
                "Attachments (fonts, cover)"), tr("Timestamp video (v2)", "Video timestamps (v2)"), "Tags (XML)",
                "Chapter (CUE)"};
        for (int i = 0; i < TYPES.length; i++) {
            final String type = TYPES[i];
            box.addView(check(names[i], model.types.contains(type), on -> {
                if (on) model.types.add(type);
                else model.types.remove(type);
            }));
        }
        box.addView(label(tr("Hanya bahasa ini untuk audio & subtitle (kosong = semua)",
                "Only this language for audio & subtitles (empty = all)"), 12, muted, false), spaced(8));
        field(box, "ind", model.filterLanguage, v -> model.filterLanguage = v);
        LinearLayout settings = card(side);
        queueOption(settings);
        option(settings, tr("Jika ada yang gagal", "If something fails"), policies()[model.policy],
                () -> new AlertDialog.Builder(this).setItems(policies(), (d, which) -> {
                    model.policy = which;
                    render();
                }).show());
    }

    private void askBatchExtract() {
        model.notice = "";
        if (checkedVideos().isEmpty() || model.types.isEmpty()) {
            notice(tr("Tambahkan video dan pilih yang mau diekstrak.", "Add videos and choose what to extract."));
            return;
        }
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), FOLDER_BATCH_EXTRACT);
    }

    private void startBatchExtract(Uri folder) {
        List<JobService.Job> jobs = new ArrayList<>();
        String only = model.filterLanguage.trim();
        Set<String> want = model.types;
        for (Source source : checkedVideos()) {
            String base = Core.baseName(source.name);
            JobService.Job job = new JobService.Job();
            job.label = source.name;
            for (Track t : source.tracks) {
                boolean attachment = t.isPicture() || t.type.equals("attachment");
                String kind = attachment ? "attachment" : t.type;
                boolean filtered = !only.isEmpty() && (kind.equals("audio") || kind.equals("subtitle"))
                        && !t.language.equalsIgnoreCase(only);
                if (want.contains(kind) && !filtered) {
                    String name = base + "_" + t.index + (t.language.isEmpty() || attachment ? "" : "." + t.language)
                            + "." + Core.extension(t);
                    if (attachment && !t.fileName.isEmpty()) name = base + "_" + t.fileName.replace('/', '_');
                    job.steps.add(trackStep(folder, source, t, name));
                }
                if (want.contains("timestamp") && t.type.equals("video") && !t.isPicture())
                    job.steps.add(timestampStep(folder, source, t, base + "_" + t.index + "_timestamps.txt"));
            }
            if (want.contains("chapter") && !source.chapters.isEmpty())
                job.steps.add(textStep(folder, base + "_chapter.txt", Core.toOgm(source.chapters)));
            if (want.contains("cue")) {
                String sheet = !source.chapters.isEmpty() ? Core.toCue(source.chapters, source.name)
                        : tag(source.tags, "CUESHEET");
                if (!sheet.isEmpty()) job.steps.add(textStep(folder, base + ".cue", sheet));
            }
            if (want.contains("tags") && !source.tags.isEmpty())
                job.steps.add(textStep(folder, base + "_tags.xml", Core.tagsXml(source)));
            if (job.steps.isEmpty()) job.reason = tr("tidak ada yang cocok", "nothing matched");
            job.tag = source;
            jobs.add(job);
        }
        review(jobs, true, folder, true, false, tr("Ekstrak", "Extract"), tr("Mengekstrak", "Extracting"),
                tr("Ekstrak selesai", "Extraction done"));
    }

    // ---------- gagal & ringkasan ----------

    private void showQuestion() {
        JobService.Job job = JobService.question;
        if (job == null) {
            if (asking != null) asking.dismiss();
            asking = null;
            return;
        }
        if (asking != null || isFinishing()) return;
        LinearLayout box = column();
        box.setPadding(dp(16), dp(20), dp(16), dp(16));
        box.addView(label(job.label + tr(" gagal diproses", " failed"), 17, text, true));
        box.addView(label(job.reason + "  \u00B7  " + (JobService.current + 1) + "/" + JobService.jobs.size(),
                12, muted, false));
        CheckBox remember = check(tr("Pakai pilihan ini untuk berikutnya", "Use this choice from now on"), false, on -> {
        });
        int[] codes = {JobService.RETRY, JobService.SKIP, JobService.WARN, JobService.STOP};
        String[] names = {tr("Ulangi", "Retry"), tr("Lewati", "Skip"),
                tr("Lanjutkan dengan peringatan", "Continue with warning"), tr("Berhenti", "Stop")};
        for (int i = 0; i < codes.length; i++) {
            final int code = codes[i];
            button(box, names[i], soft, code == JobService.STOP ? Color.parseColor(dark ? "#F2A097" : "#B3261E") : ink,
                    v -> {
                        // tutup dulu, supaya kegagalan berikutnya mendapat panel baru
                        Dialog open = asking;
                        asking = null;
                        if (open != null) open.dismiss();
                        JobService.answer(code, remember.isChecked());
                    });
        }
        box.addView(remember, spaced(8));
        asking = bottomDialog(box);
        asking.setCancelable(false);
        asking.show();
        asking.getWindow().setLayout(sheetWidth(), -2);
    }

    private void circle(LinearLayout parent, int count, String name, String color) {
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView n = label(String.valueOf(count), 22, Color.WHITE, true);
        n.setGravity(Gravity.CENTER);
        n.setBackground(rounded(Color.parseColor(color), 30));
        box.addView(n, new LinearLayout.LayoutParams(dp(60), dp(60)));
        TextView t = label(name, 12, muted, false);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        parent.addView(box, weighted());
    }

    private void buildSummary() {
        List<JobService.Job> jobs = JobService.jobs;
        int good = 0, failed = 0, skipped = 0;
        for (JobService.Job j : jobs) {
            if (j.status == JobService.OK || j.status == JobService.WARNED) good++;
            else if (j.status == JobService.FAILED) failed++;
            else skipped++;
        }
        LinearLayout box = card(body);
        box.addView(label(JobService.result, 16, text, true));
        LinearLayout circles = row();
        circle(circles, good, tr("berhasil", "succeeded"), "#1B6E3C");
        circle(circles, failed, tr("gagal", "failed"), "#B3261E");
        circle(circles, skipped, tr("dilewati", "skipped"), "#5F6370");
        box.addView(circles, spaced(10));
        if (JobService.waiting > 0) box.addView(label(JobService.waiting
                + tr(" file lagi menunggu giliran berikutnya", " more files wait for the next round"), 12, muted, false),
                spaced(8));
        if (JobService.usedTemp) box.addView(label(tempNote(), 12, muted, false), spaced(6));
        for (JobService.Job j : jobs) {
            String state = j.status == JobService.OK ? tr("Tersimpan", "Saved")
                    : j.status == JobService.WARNED ? tr("Tersimpan tidak lengkap", "Saved incomplete")
                    : j.status == JobService.FAILED ? tr("Gagal", "Failed")
                    : j.status == JobService.SKIPPED ? tr("Dilewati", "Skipped") : tr("Belum diproses", "Not processed");
            if (j.status != JobService.OK && !j.reason.isEmpty()) state += ": " + j.reason;
            JobService.Step saved = null;
            for (JobService.Step step : j.steps) if (step.done && !step.saved.isEmpty() && saved == null) saved = step;
            resultRow(box, (j.status == JobService.OK ? "\u2713  " : "!  ") + j.label, state, saved);
        }
        boolean again = false;
        for (JobService.Job j : jobs) again |= !j.steps.isEmpty() && !j.allDone();
        if (again)
            button(box, tr("Ulangi yang gagal / dilewati", "Retry failed / skipped"), accent, onAccent, v -> {
                if (busy()) return;
                run(JobService.jobs, true, JobService.runningText, JobService.doneText);
            });
        button(box, tr("Batch baru", "New batch"), soft, ink, v -> {
            if (busy()) return;
            model.pairs.clear();
            model.videos.clear();
            JobService.result = null;
            render();
        });
        button(box, tr("Tutup", "Close"), soft, ink, v -> {
            JobService.result = null;
            render();
        });
    }

    // ---------- cek penyimpanan ----------

    /** Ruang kosong di tempat tujuan (internal, kartu SD, atau USB), -1 bila tidak diketahui. */
    private long destinationFree(Uri target, boolean tree) {
        Uri probe = null;
        try {
            Uri file = target;
            if (tree) {
                Uri parent = DocumentsContract.buildDocumentUriUsingTree(target, DocumentsContract.getTreeDocumentId(target));
                file = probe = DocumentsContract.createDocument(getContentResolver(), parent,
                        "application/octet-stream", "mkvpacker.cek");
            }
            try (ParcelFileDescriptor p = getContentResolver().openFileDescriptor(file, "r")) {
                StructStatVfs s = Os.fstatvfs(p.getFileDescriptor());
                return s.f_bavail * (s.f_frsize > 0 ? s.f_frsize : s.f_bsize);
            }
        } catch (Exception e) {
            return -1;
        } finally {
            if (probe != null) discard(probe);
        }
    }

    private void discard(Uri uri) {
        try {
            DocumentsContract.deleteDocument(getContentResolver(), uri);
        } catch (Exception ignored) {
        }
    }

    /** 0 internal, 1 kartu SD atau USB, 2 lainnya. */
    private static int place(Uri target, boolean tree) {
        try {
            String authority = target.getAuthority();
            if ("com.android.providers.downloads.documents".equals(authority)) return 0;
            if (!"com.android.externalstorage.documents".equals(authority)) return 2;
            String id = tree ? DocumentsContract.getTreeDocumentId(target) : DocumentsContract.getDocumentId(target);
            return id.startsWith("primary:") || id.startsWith("home:") ? 0 : 1;
        } catch (Exception e) {
            return 2;
        }
    }

    private void pair(LinearLayout box, String name, String value) {
        LinearLayout line = row();
        line.addView(label(name, 13, muted, false), weighted());
        TextView v = label(value, 14, text, true);
        v.setPadding(dp(8), 0, 0, 0);
        line.addView(v);
        box.addView(line, spaced(4));
    }

    /** Popup ukuran hasil dan ruang tersedia; pekerjaan baru jalan setelah disetujui. */
    private void review(List<JobService.Job> all, boolean batch, Uri target, boolean tree, boolean split,
                        String verb, String running, String done) {
        long free = destinationFree(target, tree);
        int place = place(target, tree);
        List<Long> sizes = new ArrayList<>();
        for (JobService.Job j : all) sizes.add(j.bytes());
        int fits = free < 0 ? all.size() : Core.fit(sizes, free, split && place == 0);
        int cap = !batch || model.queueMode == 2 ? all.size()
                : model.queueMode == 1 ? model.queueMax : fits;
        int count = Math.max(0, Math.min(cap, all.size()));
        // bila tidak ada yang muat, tampilkan hitungan untuk semuanya
        List<JobService.Job> chosen = count == 0 ? all : all.subList(0, count);
        long total = 0, largest = 0;
        boolean exact = true;
        for (JobService.Job j : chosen) {
            total += j.bytes();
            largest = Math.max(largest, j.bytes());
            for (JobService.Step s : j.steps) exact &= s.exact;
        }
        boolean enough = free < 0 || total + (split && place == 0 ? largest : 0) <= free;
        if (split && place != 0) enough &= 2 * largest <= internalFree();

        LinearLayout box = column();
        box.setPadding(dp(16), dp(20), dp(16), dp(16));
        box.addView(label(tr("Cek penyimpanan", "Storage check"), 17, text, true));
        box.addView(label(batch ? count + tr(" dari ", " of ") + all.size() + tr(" file diproses", " files to process")
                : tr("Hanya yang dicentang", "Ticked items only"), 12, muted, false));
        LinearLayout rows = card(box);
        int shown = 0;
        if (batch) {
            for (JobService.Job j : chosen) {
                if (++shown > 5) break;
                pair(rows, j.label, size(j.bytes()));
            }
        } else {
            for (JobService.Step s : chosen.get(0).steps) {
                if (++shown > 5) break;
                pair(rows, s.fileName, (s.exact ? "" : "\u00B1 ") + size(s.estimate));
            }
        }
        int items = batch ? chosen.size() : chosen.get(0).steps.size();
        if (items > 5) rows.addView(label("+ " + (items - 5) + tr(" lainnya", " more"), 12, muted, false), spaced(4));
        LinearLayout sum = card(box);
        if (count < all.size()) {
            long everything = 0;
            for (long one : sizes) everything += one;
            pair(sum, tr("Semua file dicentang", "All ticked files"), size(everything));
        }
        pair(sum, tr("Ukuran hasil", "Output size"), (exact ? "" : "\u00B1 ") + size(total));
        if (split) pair(sum, tr("Ruang sementara (internal)", "Temporary space (internal)"), size(largest));
        String[] places = {"Internal", tr("Kartu SD / USB", "SD card / USB"), tr("Tujuan", "Destination")};
        pair(sum, tr("Tersedia \u00B7 ", "Available \u00B7 ") + places[place],
                free < 0 ? tr("tidak diketahui", "unknown") : size(free));
        if (free > 0) {
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setProgress((int) Math.min(100, total * 100 / free));
            bar.setProgressTintList(ColorStateList.valueOf(enough ? accent : Color.parseColor("#B3261E")));
            sum.addView(bar, spaced(6));
        }
        String verdict = free < 0 ? tr("Ruang tujuan tidak bisa dibaca", "Destination space cannot be read")
                : enough ? "\u2713 " + tr("Penyimpanan cukup", "Enough storage")
                : "! " + tr("Penyimpanan kurang", "Not enough storage");
        sum.addView(label(verdict, 14, free >= 0 && !enough ? Color.parseColor(dark ? "#F2A097" : "#B3261E") : ink, true),
                spaced(6));

        boolean[] started = {false};
        Dialog dialog = bottomDialog(box);
        if (count > 0) {
            String main = count < all.size() ? tr("Proses ", "Process ") + count + tr(" file saja", " files only")
                    : enough ? verb : tr("Tetap lanjut", "Continue anyway");
            button(box, main, accent, onAccent, v -> {
                started[0] = true;
                dialog.dismiss();
                begin(chosen, all.size() - chosen.size(), batch, running, done);
            });
        }
        if (count < all.size())
            button(box, tr("Tetap lanjut semua", "Continue with all"), soft, ink, v -> {
                started[0] = true;
                dialog.dismiss();
                begin(all, 0, batch, running, done);
            });
        button(box, tr("Batal", "Cancel"), soft, ink, v -> dialog.dismiss());
        dialog.setOnDismissListener(d -> {
            if (review == d) review = null;
            // file kosong yang baru dibuat pemilih tujuan ikut dihapus
            // hanya yang masih kosong; file lama yang mau ditimpa dibiarkan
            if (!started[0] && !tree && fileSize(target) == 0) discard(target);
        });
        review = dialog;
        dialog.show();
        dialog.getWindow().setLayout(sheetWidth(), -2);
    }

    private void begin(List<JobService.Job> jobs, int waiting, boolean batch, String running, String done) {
        if (busy()) return;
        JobService.waiting = waiting;
        run(new ArrayList<>(jobs), batch, running, done);
    }

    // ---------- komponen tampilan ----------

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams spaced(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, -2, 1);
    }

    private TextView label(String value, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private TextView link(String value, View.OnClickListener click) {
        TextView t = label(value, 16, ink, false);
        t.setPadding(dp(10), dp(8), dp(10), dp(8));
        t.setOnClickListener(click);
        return t;
    }

    private TextView chip(String value, boolean selected, View.OnClickListener click) {
        TextView t = label(value, 13, selected ? onAccent : text, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(8), dp(9), dp(8), dp(9));
        t.setBackground(rounded(selected ? accent : soft, 10));
        t.setOnClickListener(click);
        return t;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = column();
        c.setBackground(rounded(surface, 14));
        c.setPadding(dp(14), dp(10), dp(14), dp(10));
        c.setElevation(dp(1));
        parent.addView(c, spaced(8));
        return c;
    }

    private void tint(CompoundButton b) {
        ColorStateList colors = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ink, muted});
        if (b instanceof Switch) {
            ((Switch) b).setThumbTintList(colors);
            ((Switch) b).setTrackTintList(colors);
        } else {
            b.setButtonTintList(colors);
        }
    }

    private interface Toggle {
        void set(boolean on);
    }

    private interface Text {
        void set(String value);
    }

    private CheckBox check(String value, boolean checked, Toggle toggle) {
        CheckBox c = new CheckBox(this);
        c.setText(value);
        c.setTextSize(14);
        c.setTextColor(text);
        c.setChecked(checked);
        tint(c);
        c.setOnCheckedChangeListener((b, on) -> toggle.set(on));
        return c;
    }

    private EditText field(LinearLayout parent, String hint, String value, Text change) {
        EditText f = new EditText(this);
        f.setHint(hint);
        f.setSingleLine(true);
        f.setTextSize(15);
        f.setTextColor(text);
        f.setHintTextColor(muted);
        f.setBackgroundTintList(ColorStateList.valueOf(ink));
        f.setText(value);
        f.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                change.set(s.toString());
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        parent.addView(f, spaced(2));
        return f;
    }

    private Button button(LinearLayout parent, String value, int fill, int color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(value);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(color);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33808080), rounded(fill, 14),
                rounded(Color.WHITE, 14)));
        b.setMinHeight(dp(48));
        b.setOnClickListener(click);
        parent.addView(b, spaced(10));
        return b;
    }
}
