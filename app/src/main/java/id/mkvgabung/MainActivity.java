package id.mkvgabung;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.StatFs;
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
    private static final String[] TYPES = {"video", "audio", "subtitle", "chapter", "attachment", "timestamp", "tags"};

    /** Satu video beserta file yang hanya miliknya (mode batch). */
    private static final class Pair {
        Source video;
        final List<Source> extra = new ArrayList<>();
        boolean checked = true, touched;

        String name() {
            return Core.baseName(video.name);
        }
    }
    private static final int GABUNG = 0, EKSTRAK = 1, INFO = 2;

    /** Isi layar disimpan di luar Activity agar tidak hilang saat tema, bahasa, atau orientasi berubah. */
    private static final class Model {
        final List<Source> sources = new ArrayList<>();
        final Core.Info info = new Core.Info();
        final Set<String> picked = new HashSet<>();
        int tab = GABUNG, extractSource, splitMode; // 0 mati, 1 durasi, 2 ukuran
        String splitValue = "";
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
        int policy;         // JobService.ASK
    }

    private static final Model model = new Model();
    private static MainActivity current;

    private String language, theme;
    private boolean dark;
    private int background, surface, text, muted, accent, onAccent, soft;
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
        theme = getPreferences(MODE_PRIVATE).getString("theme", "auto");
        boolean phoneDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        dark = theme.equals("dark") || (theme.equals("auto") && phoneDark);
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        background = Color.parseColor(dark ? "#101114" : "#F4F5FA");
        surface = Color.parseColor(dark ? "#1C1E24" : "#FFFFFF");
        text = Color.parseColor(dark ? "#ECEDF2" : "#1B1C22");
        muted = Color.parseColor(dark ? "#A0A3AF" : "#666A78");
        accent = Color.parseColor(dark ? "#A5B4FC" : "#4F46E5");
        onAccent = Color.parseColor(dark ? "#1E1B4B" : "#FFFFFF");
        soft = Color.parseColor(dark ? "#2C2F45" : "#E8E7FD");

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
        if (current == this) {
            current = null;
            JobService.listener = null;
        }
        super.onDestroy();
    }

    private String tr(String indonesian, String english) {
        boolean id = language.equals("id");
        if (language.equals("auto")) {
            String phone = Locale.getDefault().getLanguage();
            id = phone.equals("in") || phone.equals("id");
        }
        return id ? indonesian : english;
    }

    private boolean busy() {
        return JobService.running || model.loading;
    }

    // ---------- layar ----------

    private void render() {
        int position = scroll == null ? 0 : scroll.getScrollY();
        LinearLayout root = column();
        root.setBackgroundColor(background);
        root.setFitsSystemWindows(true);

        LinearLayout header = column();
        header.setPadding(dp(16), dp(12), dp(16), dp(4));
        LinearLayout top = row();
        top.addView(label("MKV Packer", 22, text, true), weighted());
        top.addView(link("\u263E", v -> chooseTheme()));
        top.addView(link("ID/EN", v -> chooseLanguage()));
        top.addView(link("\u24D8", v -> showAbout()));
        header.addView(top);
        LinearLayout tabs = row();
        tabs.setBackground(rounded(surface, 14));
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        String[] names = {tr("Gabung", "Pack"), tr("Ekstrak", "Extract"), "Info"};
        for (int i = 0; i < names.length; i++) {
            final int tab = i;
            TextView t = label(names[i], 14, model.tab == i ? accent : muted, model.tab == i);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(10), 0, dp(10));
            if (model.tab == i) t.setBackground(rounded(soft, 11));
            t.setOnClickListener(v -> {
                model.tab = tab;
                scroll = null;
                render();
            });
            tabs.addView(t, weighted());
        }
        header.addView(tabs, spaced(8));
        root.addView(header);

        body = column();
        body.setPadding(dp(16), 0, dp(16), dp(16));
        progressBar = null;
        if (model.tab == GABUNG) {
            modeSwitch(model.batchPack, on -> model.batchPack = on);
            if (model.batchPack) buildBatchPack();
            else buildPack();
        } else if (model.tab == EKSTRAK) {
            modeSwitch(model.batchExtract, on -> model.batchExtract = on);
            if (model.batchExtract) buildBatchExtract();
            else buildExtract();
        } else {
            buildInfo();
        }
        if (model.loading) body.addView(label(tr("Membaca file...", "Reading files..."), 14, muted, false), spaced(12));
        if (JobService.running) {
            lock(body);
            buildProgress();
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
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = column();
        bottom.setBackgroundColor(surface);
        bottom.setPadding(dp(16), 0, dp(16), dp(12));
        String caption = tr("Simpan MKV", "Save MKV");
        if (model.tab == GABUNG) caption = !model.batchPack ? tr("Gabung", "Pack")
                : tr("Gabung ", "Pack ") + checkedPairs().size() + tr(" file", " files");
        if (model.tab == EKSTRAK) caption = model.batchExtract
                ? tr("Ekstrak dari ", "Extract from ") + model.videos.size() + tr(" file", " files")
                : tr("Ekstrak", "Extract") + (model.picked.isEmpty() ? "" : " (" + model.picked.size() + ")");
        action = button(bottom, caption, accent, onAccent, v -> {
            if (busy()) return;
            if (model.tab == EKSTRAK && model.batchExtract) askBatchExtract();
            else if (model.tab == EKSTRAK) askExtract();
            else if (model.tab == GABUNG && model.batchPack) askBatchPack();
            else askPack();
        });
        action.setAlpha(busy() ? 0.4f : 1f);
        root.addView(bottom);
        setContentView(root);
        final ScrollView s = scroll;
        s.post(() -> s.scrollTo(0, position));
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

        LinearLayout join = card(body);
        Switch s = new Switch(this);
        s.setText(tr("Sambung video berurutan", "Join videos in sequence"));
        s.setTextColor(text);
        s.setChecked(model.join);
        tint(s);
        s.setOnCheckedChangeListener((b, on) -> model.join = on);
        join.addView(s);
        join.addView(label(tr("Untuk video berformat sama. Urutan track, nama, dan delay tidak berlaku.",
                "For videos with the same format. Track order, names, and delay are ignored."), 12, muted, false));

        splitControls(card(body), this::render);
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
        LinearLayout box = card(body);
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
        if (!source.chapters.isEmpty())
            pick("chapter", "Chapter (" + source.chapters.size() + ")", "OGM \u2192 .txt");
        if (!source.tags.isEmpty()) pick("tags", "Tags", "XML \u2192 .xml");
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
        LinearLayout box = card(body);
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

        box.addView(label("Cover", 12, muted, false), spaced(8));
        String state = model.info.coverPath != null ? tr("Gambar baru dipilih", "New image selected")
                : model.info.removeCover ? tr("Cover akan dihapus", "Cover will be removed")
                : hasCover() ? tr("Memakai cover dari video", "Keeping the video's cover")
                : tr("Belum ada cover", "No cover");
        box.addView(label(state, 14, text, false));
        if (model.info.coverPath != null) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 4;
            ImageView image = new ImageView(this);
            image.setImageBitmap(BitmapFactory.decodeFile(model.info.coverPath, options));
            image.setAdjustViewBounds(true);
            image.setMaxHeight(dp(160));
            box.addView(image, spaced(6));
        }
        button(box, tr("Pilih gambar", "Choose image"), soft, accent, v -> {
            if (busy()) return;
            Intent i = openDocument("image/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/jpeg", "image/png"});
            startActivityForResult(i, COVER);
        });
        button(box, tr("Hapus cover", "Remove cover"), soft, accent, v -> {
            model.info.coverPath = null;
            model.info.removeCover = true;
            render();
        });
    }

    private boolean hasCover() {
        for (Source s : model.sources) for (Track t : s.tracks) if (t.isCover()) return true;
        return false;
    }

    private void buildProgress() {
        LinearLayout box = card(body);
        progressTitle = label("", 16, text, true);
        box.addView(progressTitle);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setProgressTintList(ColorStateList.valueOf(accent));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(accent));
        box.addView(progressBar, spaced(8));
        progressDetail = label("", 12, muted, false);
        box.addView(progressDetail);
        button(box, tr("Batal", "Cancel"), soft, accent, v -> JobService.cancel());
        updateProgress();
    }

    private void updateProgress() {
        int p = JobService.percent;
        progressTitle.setText(JobService.title());
        progressBar.setIndeterminate(p < 0);
        progressBar.setProgress(Math.max(0, p));
        progressDetail.setText((JobService.bytes > 0 ? size(JobService.bytes) + "  \u00B7  " : "")
                + tr("boleh ditinggal", "you can leave the app"));
    }

    private void buildResult() {
        if (JobService.batch && JobService.result != null) {
            buildSummary();
            return;
        }
        LinearLayout box = card(body);
        box.addView(label(JobService.result, 16, text, true));
        if (JobService.error != null) {
            TextView e = label(JobService.error, 12, muted, false);
            e.setTextIsSelectable(true);
            box.addView(e, spaced(6));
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

    private void choose(String[] names, String[] codes, String preference) {
        if (busy()) return;
        new AlertDialog.Builder(this).setItems(names, (dialog, which) -> {
            getPreferences(MODE_PRIVATE).edit().putString(preference, codes[which]).apply();
            recreate();
        }).show();
    }

    private void chooseTheme() {
        choose(new String[]{tr("Otomatis (ikut HP)", "Automatic (follow phone)"), tr("Terang", "Light"), tr("Gelap", "Dark")},
                new String[]{"auto", "light", "dark"}, "theme");
    }

    private void chooseLanguage() {
        choose(new String[]{tr("Otomatis (ikut HP)", "Automatic (follow phone)"), "Indonesia", "English"},
                new String[]{"auto", "id", "en"}, "language");
    }

    private void showAbout() {
        StringBuilder about = new StringBuilder("MKV Packer 3\n" + tr("Tim developer", "Developer team") + ": Alharobi\n\n");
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
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(type);
        return i;
    }

    private void addFilesButton() {
        button(body, tr("+  Tambah file", "+  Add files"), soft, accent, v -> {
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
        JobService.result = null;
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

        if ((lower.endsWith(".txt") || lower.endsWith(".xml")) && source.size < 2_000_000) {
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
        return source;
    }

    private String name(Uri uri) {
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
                if (column >= 0) return c.getLong(column);
            }
        }
        return 0;
    }

    private static String size(long bytes) {
        return bytes >= 1L << 30 ? String.format(Locale.ROOT, "%.1f GB", bytes / (double) (1L << 30))
                : String.format(Locale.ROOT, "%.1f MB", bytes / (double) (1L << 20));
    }

    // ---------- menjalankan ----------

    private File work() {
        File dir = getExternalCacheDir();
        return dir != null ? dir : getCacheDir();
    }

    private double splitSeconds() {
        double value;
        try {
            value = Double.parseDouble(model.splitValue.trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return 0;
        }
        if (value <= 0) return 0;
        if (model.splitMode == 1) return value * 60;
        long total = 0;
        for (Source s : media()) total += s.size;
        double duration = totalDuration();
        return total > 0 && duration > 0 ? Math.max(1, duration * value * (1 << 20) / total) : 0;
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
        boolean split = model.tab == GABUNG && model.splitMode > 0;
        if (split && splitSeconds() <= 0) {
            notice(tr("Isi nilai split dengan angka lebih dari 0.", "Enter a split value greater than 0."));
            return;
        }
        long needed = 0;
        for (Source s : model.sources) needed += s.size;
        needed *= split ? 3 : 2;
        long free = new StatFs(work().getAbsolutePath()).getAvailableBytes();
        Runnable proceed = () -> {
            if (split) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), FOLDER_SPLIT);
            else create("hasil.mkv", "video/x-matroska");
        };
        if (needed > free) {
            new AlertDialog.Builder(this)
                    .setTitle(tr("Ruang penyimpanan kurang", "Not enough storage"))
                    .setMessage(tr("Butuh sekitar ", "Needs about ") + size(needed) + tr(", tersedia ", ", available ") + size(free))
                    .setPositiveButton(tr("Tetap lanjut", "Continue anyway"), (d, w) -> proceed.run())
                    .setNegativeButton(tr("Batal", "Cancel"), null)
                    .show();
        } else {
            proceed.run();
        }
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
        android.content.Context app = getApplicationContext();
        File cache = getCacheDir();
        File output = step.temp;
        step.command = () -> {
            String chapterFile = null;
            for (Source s : sources) {
                if (s.kind == Core.CHAPTERS && s.useChapters) {
                    chapterFile = writeText(new File(cache, "chapter.txt"), Core.toFfmetadata(s.chapters, durationMs))
                            .getAbsolutePath();
                    break;
                }
            }
            Core.Paths paths = s -> FFmpegKitConfig.getSafParameterForRead(app, (Uri) s.uri);
            if (join) {
                StringBuilder list = new StringBuilder();
                for (Source s : sources) if (s.kind == Core.MEDIA) list.append("file '").append(paths.input(s)).append("'\n");
                File file = writeText(new File(cache, "daftar.txt"), list.toString());
                return Core.join(sources, info, file.getAbsolutePath(), chapterFile, output.getAbsolutePath());
            }
            return Core.mux(sources, info, paths, chapterFile, output.getAbsolutePath());
        };
        return step;
    }

    private static boolean hasTrack(List<Source> sources) {
        for (Source s : sources) if (s.kind == Core.MEDIA) for (Track t : s.tracks) if (t.use) return true;
        return false;
    }

    private void run(List<JobService.Job> jobs, boolean batch, String running, String done) {
        JobService.jobs = jobs;
        JobService.batch = batch;
        JobService.policy = batch ? model.policy : JobService.STOP;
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

    private void startPack(Uri file, Uri folder) {
        try {
            if (!hasTrack(model.sources)) {
                notice(tr("Pilih minimal satu track.", "Select at least one track."));
                return;
            }
            JobService.Step step = packStep(model.sources, model.info, model.join, Math.round(totalDuration() * 1000));
            if (folder != null) {
                step.folder = folder;
                step.splitDir = new File(work(), "split");
                step.splitSeconds = splitSeconds();
                step.keepChapters = model.keepChapters;
                step.fileName = outputName(media().get(0));
            } else {
                step.destination = file;
            }
            JobService.Job job = new JobService.Job();
            job.label = step.fileName;
            job.steps.add(step);
            run(Collections.singletonList(job), false, tr("Menggabungkan", "Packing"), tr("Selesai", "Done"));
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
        return step;
    }

    private JobService.Step trackStep(Uri folder, Source source, Track t, String fileName) {
        JobService.Step step = new JobService.Step();
        step.folder = folder;
        step.fileName = fileName;
        step.temp = new File(work(), "ekstrak" + t.index + "." + Core.extension(t));
        step.durationMs = Math.round(source.duration * 1000);
        android.content.Context app = getApplicationContext();
        File output = step.temp;
        step.command = () -> Core.extract(t, FFmpegKitConfig.getSafParameterForRead(app, (Uri) source.uri),
                output.getAbsolutePath());
        return step;
    }

    private JobService.Step timestampStep(Uri folder, Source source, Track t, String fileName) {
        JobService.Step step = new JobService.Step();
        step.folder = folder;
        step.fileName = fileName;
        android.content.Context app = getApplicationContext();
        step.probe = () -> new String[]{"-v", "error", "-select_streams", String.valueOf(t.index), "-show_entries",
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
        if (model.picked.contains("chapter"))
            job.steps.add(textStep(folder, base + "_chapter.txt", Core.toOgm(source.chapters)));
        if (model.picked.contains("tags"))
            job.steps.add(textStep(folder, base + "_tags.xml", Core.tagsXml(source)));
        if (!job.steps.isEmpty())
            run(Collections.singletonList(job), false, tr("Mengekstrak", "Extracting"),
                    tr("Ekstrak selesai", "Extraction done"));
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
            startPack(data.getData(), null);
        } else if (request == FOLDER_SPLIT) {
            startPack(null, data.getData());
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

    private void modeSwitch(boolean batch, Toggle set) {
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
                JobService.result = null;
                model.notice = "";
                scroll = null;
                render();
            });
            box.addView(t, weighted());
        }
        body.addView(box, spaced(4));
    }

    /** Selama proses berjalan isian tidak bisa diubah. */
    private static void lock(View view) {
        view.setEnabled(false);
        view.setClickable(false);
        if (view instanceof ViewGroup)
            for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) lock(((ViewGroup) view).getChildAt(i));
    }

    private void splitControls(LinearLayout box, Runnable refresh) {
        box.addView(label("Split", 15, text, true));
        String[] modes = {tr("Mati", "Off"), tr("Durasi", "Duration"), tr("Ukuran", "Size")};
        LinearLayout choices = row();
        for (int i = 0; i < modes.length; i++) {
            final int mode = i;
            choices.addView(chip(modes[i], model.splitMode == i, v -> {
                if (busy()) return;
                model.splitMode = mode;
                model.splitValue = "";
                refresh.run();
            }), weighted());
        }
        box.addView(choices, spaced(6));
        if (model.splitMode == 0) return;
        EditText value = field(box, model.splitMode == 1
                ? tr("Menit per bagian, mis. 10", "Minutes per part, e.g. 10")
                : tr("MB per bagian, mis. 700", "MB per part, e.g. 700"), model.splitValue, v -> model.splitValue = v);
        value.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        box.addView(check(tr("Bawa chapter", "Carry chapters"), model.keepChapters, on -> model.keepChapters = on));
        box.addView(label(tr("Potongan mengikuti keyframe, ukuran hanya perkiraan.",
                "Cuts follow keyframes; sizes are approximate."), 12, muted, false));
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
        line.addView(label(value + "  \u203A", 14, accent, false));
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
            button(body, tr("+  Tambah banyak file", "+  Add many files"), soft, accent, v -> pickMany(PICK_BATCH));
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
                    action.setText(tr("Gabung ", "Pack ") + checkedPairs().size() + tr(" file", " files"));
                }), new LinearLayout.LayoutParams(-2, -2));
                LinearLayout names = column();
                names.addView(label(pair.name(), 14, text, true));
                names.addView(label(summary(pair), 12, muted, false));
                names.setPadding(0, dp(6), 0, dp(6));
                names.setOnClickListener(v -> openPair(pair));
                line.addView(names, weighted());
                line.addView(link("\u203A", v -> openPair(pair)));
                box.addView(line);
            }
            body.addView(label(tr("Ketuk pasangan untuk mengubah isinya", "Tap a pair to change its files"),
                    12, muted, false), spaced(6));
        }
        LinearLayout settings = card(body);
        option(settings, tr("Font & lampiran bersama", "Shared fonts & attachments"), model.shared.size() + " file",
                this::openShared);
        option(settings, tr("Bahasa bawaan", "Default language"), model.defaultLanguage, this::chooseDefaultLanguage);
        option(settings, "Split", model.splitMode == 0 ? tr("Mati", "Off")
                : model.splitValue + (model.splitMode == 1 ? tr(" menit", " min") : " MB"), this::openSplit);
        option(settings, tr("Jika ada yang gagal", "If something fails"), policies()[model.policy],
                () -> new AlertDialog.Builder(this).setItems(policies(), (d, which) -> {
                    model.policy = which;
                    render();
                }).show());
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
        w.setLayout(-1, -2);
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
        sheet.getWindow().setLayout(-1, -2);
    }

    private void refreshSheet() {
        if (sheet == null) return;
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
        TextView badge = label(ext.length() > 4 ? ext.substring(0, 4) : ext, 10, accent, true);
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
            button(sheetBody, tr("+ Tambah subtitle / chapter", "+ Add subtitle / chapter"), soft, accent,
                    v -> pickMany(PICK_PAIR));
            if (!model.notice.isEmpty()) sheetBody.addView(label(model.notice, 12, muted, false), spaced(6));
            done();
        });
    }

    private void openShared() {
        openSheet(() -> {
            sheetHead(tr("Font & lampiran bersama", "Shared fonts & attachments"),
                    tr("Disertakan ke setiap hasil gabungan", "Included in every output"));
            if (model.shared.isEmpty())
                sheetBody.addView(label(tr("Belum ada file. Biasanya dipakai untuk font subtitle (TTF/OTF).",
                        "No files yet. Usually used for subtitle fonts (TTF/OTF)."), 13, muted, false), spaced(16));
            for (Source s : model.shared)
                fileRow(s, (s.mime.contains("font") || s.mime.contains("opentype") ? "Font"
                        : tr("Lampiran", "Attachment")) + " \u00B7 " + size(s.size), () -> {
                    model.shared.remove(s);
                    refreshSheet();
                });
            button(sheetBody, tr("+ Tambah file", "+ Add file"), soft, accent, v -> pickMany(PICK_SHARED));
            if (!model.notice.isEmpty()) sheetBody.addView(label(model.notice, 12, muted, false), spaced(6));
            done();
        });
    }

    private void openSplit() {
        openSheet(() -> {
            sheetHead(tr("Split untuk semua", "Split all"),
                    tr("Aturan yang sama untuk setiap video", "The same rule for every video"));
            splitControls(sheetBody, this::refreshSheet);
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
        JobService.result = null;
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
            Collections.sort(model.pairs, (a, b) -> a.video.name.compareToIgnoreCase(b.video.name));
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

    private boolean enoughSpace(long needed, Runnable proceed) {
        long free = new StatFs(work().getAbsolutePath()).getAvailableBytes();
        if (needed <= free) return true;
        new AlertDialog.Builder(this)
                .setTitle(tr("Ruang penyimpanan kurang", "Not enough storage"))
                .setMessage(tr("Butuh sekitar ", "Needs about ") + size(needed) + tr(", tersedia ", ", available ") + size(free))
                .setPositiveButton(tr("Tetap lanjut", "Continue anyway"), (d, w) -> proceed.run())
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .show();
        return false;
    }

    private void askBatchPack() {
        model.notice = "";
        if (checkedPairs().isEmpty()) {
            notice(tr("Centang minimal satu pasangan.", "Tick at least one pair."));
            return;
        }
        if (model.splitMode > 0 && number(model.splitValue) <= 0) {
            notice(tr("Isi nilai split dengan angka lebih dari 0.", "Enter a split value greater than 0."));
            return;
        }
        long total = 0, largest = 0;
        for (Pair p : checkedPairs()) {
            long one = p.video.size;
            for (Source s : p.extra) one += s.size;
            total += one;
            largest = Math.max(largest, one);
        }
        Runnable proceed = () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), FOLDER_BATCH_PACK);
        if (enoughSpace(total + largest * (model.splitMode > 0 ? 2 : 1), proceed)) proceed.run();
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
                long bytes = pair.video.size;
                double duration = pair.video.duration;
                for (Source s : sources) {
                    if (s != pair.video) bytes += s.size;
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
                if (model.splitMode > 0) {
                    double value = number(model.splitValue);
                    step.splitDir = new File(work(), "split");
                    step.splitSeconds = model.splitMode == 1 ? value * 60
                            : bytes > 0 && duration > 0 ? Math.max(1, duration * value * (1 << 20) / bytes) : 0;
                    step.keepChapters = model.keepChapters;
                    // tanpa durasi, ukuran tidak bisa dihitung: disimpan utuh
                    if (step.splitSeconds <= 0) step.splitDir = null;
                }
                JobService.Job job = new JobService.Job();
                job.label = step.fileName;
                job.steps.add(step);
                jobs.add(job);
            }
            run(jobs, true, tr("Menggabungkan", "Packing"), tr("Selesai", "Done"));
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
        button(body, tr("+  Tambah banyak video", "+  Add many videos"), soft, accent, v -> pickMany(PICK_VIDEOS));
        if (model.videos.isEmpty()) return;
        LinearLayout list = card(body);
        for (Source s : model.videos) {
            LinearLayout line = row();
            line.addView(label(s.name, 13, text, false), weighted());
            line.addView(link("\u00D7", v -> {
                if (busy()) return;
                model.videos.remove(s);
                render();
            }));
            list.addView(line);
        }
        LinearLayout box = card(body);
        box.addView(label(tr("Ekstrak dari semua file", "Extract from all files"), 15, text, true));
        String[] names = {"Video", "Audio", "Subtitle", "Chapter (OGM)", tr("Lampiran (font, cover)",
                "Attachments (fonts, cover)"), tr("Timestamp video (v2)", "Video timestamps (v2)"), "Tags (XML)"};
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
        LinearLayout settings = card(body);
        option(settings, tr("Jika ada yang gagal", "If something fails"), policies()[model.policy],
                () -> new AlertDialog.Builder(this).setItems(policies(), (d, which) -> {
                    model.policy = which;
                    render();
                }).show());
    }

    private void askBatchExtract() {
        model.notice = "";
        if (model.videos.isEmpty() || model.types.isEmpty()) {
            notice(tr("Tambahkan video dan pilih yang mau diekstrak.", "Add videos and choose what to extract."));
            return;
        }
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), FOLDER_BATCH_EXTRACT);
    }

    private void startBatchExtract(Uri folder) {
        List<JobService.Job> jobs = new ArrayList<>();
        String only = model.filterLanguage.trim();
        Set<String> want = model.types;
        for (Source source : model.videos) {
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
            if (want.contains("tags") && !source.tags.isEmpty())
                job.steps.add(textStep(folder, base + "_tags.xml", Core.tagsXml(source)));
            if (job.steps.isEmpty()) job.reason = tr("tidak ada yang cocok", "nothing matched");
            jobs.add(job);
        }
        run(jobs, true, tr("Mengekstrak", "Extracting"), tr("Ekstrak selesai", "Extraction done"));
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
            button(box, names[i], soft, code == JobService.STOP ? Color.parseColor(dark ? "#F2A097" : "#C0362C") : accent,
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
        asking.getWindow().setLayout(-1, -2);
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
        box.addView(label(good + tr(" berhasil  \u00B7  ", " succeeded  \u00B7  ") + failed
                + tr(" gagal  \u00B7  ", " failed  \u00B7  ") + skipped + tr(" dilewati", " skipped"), 13, muted, false),
                spaced(4));
        for (JobService.Job j : jobs) {
            String state = j.status == JobService.OK ? tr("Tersimpan", "Saved")
                    : j.status == JobService.WARNED ? tr("Tersimpan tidak lengkap (_peringatan)", "Saved incomplete (_peringatan)")
                    : j.status == JobService.FAILED ? tr("Gagal", "Failed")
                    : j.status == JobService.SKIPPED ? tr("Dilewati", "Skipped") : tr("Belum diproses", "Not processed");
            if (j.status != JobService.OK && !j.reason.isEmpty()) state += ": " + j.reason;
            box.addView(label((j.status == JobService.OK ? "\u2713  " : "!  ") + j.label, 14, text, true), spaced(10));
            TextView detail = label(state, 12, muted, false);
            detail.setTextIsSelectable(true);
            box.addView(detail);
        }
        boolean again = false;
        for (JobService.Job j : jobs)
            again |= !j.steps.isEmpty() && j.status != JobService.OK && j.status != JobService.WARNED;
        if (again)
            button(box, tr("Ulangi yang gagal / dilewati", "Retry failed / skipped"), soft, accent, v -> {
                if (busy()) return;
                run(JobService.jobs, true, JobService.runningText, JobService.doneText);
            });
        button(box, tr("Batch baru", "New batch"), soft, accent, v -> {
            if (busy()) return;
            model.pairs.clear();
            model.videos.clear();
            JobService.result = null;
            render();
        });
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
        TextView t = label(value, 16, accent, false);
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
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{accent, muted});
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
        f.setBackgroundTintList(ColorStateList.valueOf(accent));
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
