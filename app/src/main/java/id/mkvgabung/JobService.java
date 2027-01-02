package id.mkvgabung;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.system.Os;
import android.system.OsConstants;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.FFprobeSession;
import com.arthenica.ffmpegkit.MediaInformation;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Menjalankan pekerjaan di latar depan supaya tetap jalan saat aplikasi ditinggal. */
public class JobService extends Service {
    /** Perintah dibuat tepat sebelum dijalankan, karena alamat saf: hanya bisa dipakai sekali. */
    interface Command {
        String[] make(String output) throws Exception;
    }

    static class Step {
        Command command;      // perintah FFmpeg
        String text;          // atau isi teks yang langsung ditulis
        Command probe;        // atau perintah ffprobe untuk timestamp
        File temp;
        Uri destination;      // tujuan yang sudah dipilih pengguna
        Uri folder;           // atau folder, file dibuat saat dijalankan
        String fileName;
        long durationMs;
        // split: hasil perintah di atas (temp) dipotong lagi ke dalam folder
        File splitDir;
        double splitSeconds;
        boolean keepChapters;
        boolean done;
        Maker maker;          // teks yang dibuat sendiri (VTT)
        boolean direct;       // hasil ditulis langsung ke tujuan
        Uri partial;          // file tujuan yang sedang ditulis
        boolean keepDestination; // menimpa file yang sudah berisi: jangan ditulis langsung atau dihapus
        String title = "", reason = "";
        boolean incomplete;
        long estimate;
        boolean exact;
        final List<Uri> saved = new ArrayList<>();
    }

    interface Maker {
        String make() throws Exception;
    }

    /** Satu baris di ringkasan: satu pasangan, atau satu video pada ekstrak batch. */
    static class Job {
        String label = "", reason = "", detail;
        int status = PENDING;
        final List<Step> steps = new ArrayList<>();
        Object tag;           // pasangan atau video asalnya
        boolean warned;

        boolean allDone() {
            for (Step s : steps) if (!s.done) return false;
            return !steps.isEmpty();
        }

        long bytes() {
            long sum = 0;
            for (Step s : steps) sum += s.estimate;
            return sum;
        }
    }

    static final int PENDING = 0, OK = 1, WARNED = 2, SKIPPED = 3, FAILED = 4;
    static final int ASK = 0, STOP = 1, RETRY = 2, SKIP = 3, WARN = 4;

    static final String CANCEL = "id.mkvgabung.CANCEL";
    private static final String CHANNEL = "proses", ALERT = "perlu_pilihan";
    private static final int PROGRESS = 1, DONE = 2, QUESTION = 3;

    // keadaan yang dibaca oleh layar
    static volatile boolean running, cancelled, visible;
    static volatile int percent = -1, current;
    static volatile long bytes, eta = -1;
    static volatile boolean usedTemp;
    static int waiting;
    static String etaText = "";
    static String[] units = {"sec", "min", "h"};
    private long startedAt, pausedFor;
    private int startPercent = -1;
    static volatile String result, error;
    static String runningText = "", doneText = "", notesText = "", failText = "", cancelText = "", askText = "";
    static String cancelLabel = "Batal";
    static List<Job> jobs = new ArrayList<>();
    static boolean batch;
    static int policy = STOP;
    static volatile Job question;
    private static volatile int answer = -1;
    static Runnable listener;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Object wait = new Object();
    private long lastNotify;

    static void changed() {
        main.post(() -> {
            if (listener != null) listener.run();
        });
    }

    static void cancel() {
        cancelled = true;
        FFmpegKit.cancel();
        synchronized (wait) {
            wait.notifyAll();
        }
        changed();
    }

    static void answer(int choice, boolean remember) {
        synchronized (wait) {
            if (question == null) return;
            if (remember) policy = choice;
            answer = choice;
            question = null;
            wait.notifyAll();
        }
        changed();
    }

    static String title() {
        String s = runningText;
        if (batch && jobs.size() > 1) s += " " + (current + 1) + "/" + jobs.size();
        return percent >= 0 ? s + " " + percent + "%" : s;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && CANCEL.equals(intent.getAction())) {
            cancel();
            if (!running) stopSelf();
            return START_NOT_STICKY;
        }
        createChannels();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(PROGRESS, progressNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else
            startForeground(PROGRESS, progressNotification());
        startedAt = System.currentTimeMillis();
        pausedFor = 0;
        startPercent = -1;
        new Thread(this::work).start();
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId, int type) {
        cancel();
        stopSelf();
    }

    private void work() {
        PowerManager.WakeLock lock = ((PowerManager) getSystemService(POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mkvpacker:job");
        lock.acquire(6 * 60 * 60 * 1000L);
        boolean halted = false;
        try {
            for (int i = 0; i < jobs.size() && !cancelled && !halted; i++) {
                current = i;
                Job job = jobs.get(i);
                if (job.allDone()) continue;
                halted = process(job, i);
            }
        } finally {
            if (lock.isHeld()) lock.release();
        }
        boolean clean = true;
        String failure = null;
        for (Job job : jobs) {
            if (job.status != OK) clean = false;
            if (job.status == FAILED && failure == null) failure = job.detail;
        }
        error = cancelled || batch ? null : failure;
        result = cancelled ? cancelText : clean ? doneText : batch ? notesText : failText;
        running = false;
        stopForeground(true);
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.cancel(QUESTION);
        if (!cancelled) {
            Notification.Builder done = builder(CHANNEL).setContentTitle("MKV Packer").setContentText(result)
                    .setAutoCancel(true).setContentIntent(open());
            manager.notify(DONE, done.build());
        }
        changed();
        stopSelf();
    }

    /** Mengembalikan true bila seluruh antrean harus berhenti. */
    private boolean process(Job job, int number) {
        int retries = 0;
        job.detail = null;
        if (job.steps.isEmpty()) {
            job.status = SKIPPED;   // alasannya sudah diisi saat antrean dibuat
            return false;
        }
        job.status = PENDING;
        job.reason = "";
        for (int i = 0; i < job.steps.size(); i++) {
            Step step = job.steps.get(i);
            step.reason = "";
            while (!step.done) {
                String failure = attempt(step, number, i, job.steps.size());
                if (cancelled) {
                    clean(step);
                    return true;
                }
                if (failure == null) {
                    step.done = true;
                    break;
                }
                job.detail = failure.substring(Math.max(0, failure.length() - 1500));
                job.reason = step.reason = Core.shortReason(failure);
                int choice = policy == ASK ? ask(job) : policy;
                if (cancelled) {
                    clean(step);
                    return true;
                }
                if (choice == RETRY && (policy != RETRY || ++retries <= 2)) continue;
                if (choice == WARN) {
                    if (salvage(step)) {
                        job.warned = step.incomplete = step.done = true;
                    }
                    break;          // lanjut ke langkah berikutnya
                }
                job.status = choice == STOP ? FAILED : SKIPPED;
                clean(step);
                return choice == STOP;
            }
            clean(step);
        }
        boolean any = false;
        for (Step step : job.steps) any |= step.done;
        job.status = !any ? FAILED : job.allDone() && !job.warned ? OK : WARNED;
        return false;
    }

    private void clean(Step step) {
        if (step.temp != null) step.temp.delete();
        if (step.splitDir != null) {
            File[] files = step.splitDir.listFiles();
            if (files != null) for (File f : files) f.delete();
        }
        if (!step.done) {
            if (step.partial != null) delete(step.partial);
            else if (step.destination != null && !step.keepDestination) delete(step.destination);
            step.partial = null;
        }
    }

    private int ask(Job job) {
        long asked = System.currentTimeMillis();
        synchronized (wait) {
            answer = -1;
            question = job;
        }
        changed();
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (!visible)
            manager.notify(QUESTION, builder(ALERT).setContentTitle(job.label + " " + askText)
                    .setContentText(job.reason).setAutoCancel(true).setContentIntent(open()).build());
        synchronized (wait) {
            while (answer < 0 && !cancelled) {
                try {
                    wait.wait(1000);
                } catch (InterruptedException e) {
                    cancelled = true;
                }
            }
            question = null;
        }
        manager.cancel(QUESTION);
        pausedFor += System.currentTimeMillis() - asked;
        changed();
        return answer < 0 ? STOP : answer;
    }

    /** Menyimpan hasil yang tidak lengkap dengan akhiran _peringatan. */
    private boolean salvage(Step step) {
        if (step.fileName == null) return false;
        int dot = step.fileName.lastIndexOf('.');
        String name = dot < 0 ? step.fileName + "_peringatan"
                : step.fileName.substring(0, dot) + "_peringatan" + step.fileName.substring(dot);
        if (step.partial != null && length(step.partial) > 0) {
            Uri kept = step.partial;
            try {
                Uri renamed = DocumentsContract.renameDocument(getContentResolver(), kept, name);
                if (renamed != null) kept = renamed;
            } catch (Exception ignored) {
            }
            step.saved.add(kept);
            step.partial = null;
            return true;
        }
        if (step.folder == null || step.temp == null || step.temp.length() == 0) return false;
        Uri to = null;
        try {
            to = create(step.folder, name);
            copy(step.temp, to);
            if (cancelled) return false;
            if (step.partial != null) delete(step.partial);
            step.partial = null;
            step.saved.add(to);
            return true;
        } catch (Exception e) {
            if (to != null) delete(to);
            return false;
        }
    }

    private long length(Uri uri) {
        try (ParcelFileDescriptor p = getContentResolver().openFileDescriptor(uri, "r")) {
            return p.getStatSize();
        } catch (Exception e) {
            return 0;
        }
    }

    /** MKV harus bisa mundur saat ditulis; sebagian penyedia hanya memberi aliran satu arah. */
    private boolean seekable(Uri uri) {
        try (ParcelFileDescriptor p = getContentResolver().openFileDescriptor(uri, "rw")) {
            Os.lseek(p.getFileDescriptor(), 0, OsConstants.SEEK_CUR);
            return OsConstants.S_ISREG(Os.fstat(p.getFileDescriptor()).st_mode);
        } catch (Exception e) {
            return false;
        }
    }

    private Uri create(Uri folder, String name) throws Exception {
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder));
        Uri made = DocumentsContract.createDocument(getContentResolver(), parent, "application/octet-stream", name);
        if (made == null) throw new java.io.IOException("Cannot create " + name);
        return made;
    }

    private void delete(Uri uri) {
        try {
            DocumentsContract.deleteDocument(getContentResolver(), uri);
        } catch (Exception ignored) {
        }
    }

    private void write(Uri to, String text) throws Exception {
        try (OutputStream out = getContentResolver().openOutputStream(to, "wt")) {
            out.write(text.getBytes("UTF-8"));
        }
    }

    /** Satu kali percobaan. Null berarti berhasil, selain itu berisi alasannya. */
    private String attempt(Step step, int number, int index, int count) {
        List<Uri> made = new ArrayList<>();
        boolean success = false;
        try {
            if (step.temp != null) step.temp.delete();
            update(number, index, count, 0, 0, true);
            if (step.text != null || step.probe != null || step.maker != null) {
                String text = step.text;
                if (step.maker != null) {
                    text = step.maker.make();
                    if (text == null) return "WebVTT: no subtitle found";
                } else if (text == null) {
                    FFprobeSession session = FFprobeKit.executeWithArguments(step.probe.make(null));
                    text = Core.timestamps(session.getOutput());
                    if (text.isEmpty()) return "Cannot read timestamps. " + session.getOutput();
                }
                Uri to = step.destination;
                if (to == null) made.add(to = create(step.folder, step.fileName));
                write(to, text);
                step.saved.clear();
                step.saved.add(to);
            } else {
                Uri direct = null;
                String output = step.temp.getAbsolutePath();
                // tujuan yang sudah berisi bisa saja file sumber: baru ditimpa setelah hasil jadi
                if (step.partial == null && step.destination != null && length(step.destination) > 0)
                    step.keepDestination = true;
                if (step.direct && step.splitDir == null && !step.keepDestination) {
                    if (step.partial != null && step.destination == null) delete(step.partial);
                    step.partial = null;
                    Uri to = step.destination != null ? step.destination : create(step.folder, step.fileName);
                    step.partial = to;
                    if (seekable(to)) {
                        direct = to;
                        output = FFmpegKitConfig.getSafParameter(getApplicationContext(), to, "rw");
                    } else {
                        usedTemp = true;
                    }
                }
                CountDownLatch latch = new CountDownLatch(1);
                FFmpegSession[] finished = new FFmpegSession[1];
                FFmpegKit.executeWithArgumentsAsync(step.command.make(output), session -> {
                    finished[0] = session;
                    latch.countDown();
                }, null, statistics -> {
                    int p = step.durationMs > 0
                            ? (int) Math.max(0, Math.min(99, statistics.getTime() * 100 / step.durationMs)) : -1;
                    update(number, index, count, p, statistics.getSize(), false);
                });
                // pembatalan bisa datang sebelum sesi terdaftar
                while (!latch.await(500, TimeUnit.MILLISECONDS))
                    if (cancelled) FFmpegKit.cancel();
                if (cancelled) return null;
                if (!ReturnCode.isSuccess(finished[0].getReturnCode())) return finished[0].getAllLogsAsString();
                if (step.splitDir != null) {
                    String failure = split(step, made);
                    if (failure != null) return failure;
                } else {
                    Uri to = direct;
                    if (to == null) {
                        // cadangan: lewat file sementara, atau hasil kecil (cover, lampiran)
                        to = step.partial != null ? step.partial : step.destination;
                        if (to == null) made.add(to = create(step.folder, step.fileName));
                        copy(step.temp, to);
                    }
                    step.saved.clear();
                    step.saved.add(to);
                    if (!cancelled) step.partial = null;
                }
            }
            success = !cancelled;
            return null;
        } catch (Throwable e) {
            return e.toString();
        } finally {
            if (!success) for (Uri uri : made) delete(uri);
        }
    }

    private void copy(File from, Uri to) throws Exception {
        try (InputStream in = new FileInputStream(from);
             OutputStream out = getContentResolver().openOutputStream(to, "wt")) {
            byte[] buffer = new byte[1 << 20];
            int n;
            while (!cancelled && (n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }

    private List<Core.Chapter> chapters(File file) {
        List<Core.Chapter> list = new ArrayList<>();
        MediaInformation info = FFprobeKit.getMediaInformation(file.getAbsolutePath()).getMediaInformation();
        if (info == null || info.getChapters() == null) return list;
        for (com.arthenica.ffmpegkit.Chapter c : info.getChapters()) {
            org.json.JSONObject tags = c.getTags();
            list.add(new Core.Chapter(Math.round(Double.parseDouble(c.getStartTime()) * 1000),
                    Math.round(Double.parseDouble(c.getEndTime()) * 1000),
                    tags == null ? "" : tags.optString("title", "")));
        }
        return list;
    }

    private String split(Step step, List<Uri> made) throws Exception {
        step.splitDir.mkdirs();
        step.saved.clear();
        File[] old = step.splitDir.listFiles();
        if (old != null) for (File f : old) f.delete();
        List<Core.Chapter> chapters = step.keepChapters ? chapters(step.temp) : new ArrayList<>();
        File list = new File(step.splitDir, "daftar.csv");
        FFmpegSession session = FFmpegKit.executeWithArguments(Core.split(step.temp.getAbsolutePath(),
                step.splitSeconds, new File(step.splitDir, "bagian_%03d.mkv").getAbsolutePath(),
                list.getAbsolutePath()));
        if (cancelled) return null;
        if (!ReturnCode.isSuccess(session.getReturnCode()) || !list.exists()) return session.getAllLogsAsString();
        List<String[]> parts = new ArrayList<>();   // nama, mulai, selesai
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(list))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                if (p.length >= 3) parts.add(p);
            }
        }
        if (parts.isEmpty()) return session.getAllLogsAsString();
        String base = Core.baseName(step.fileName);
        for (String[] p : parts) {
            if (cancelled) break;
            File part = new File(step.splitDir, p[0]);
            if (!chapters.isEmpty()) {
                long from = Math.round(Double.parseDouble(p[1]) * 1000);
                long to = Math.round(Double.parseDouble(p[2]) * 1000);
                List<Core.Chapter> mine = Core.slice(chapters, from, to);
                if (!mine.isEmpty()) {
                    File meta = new File(step.splitDir, "chapter.txt");
                    try (OutputStream out = new java.io.FileOutputStream(meta)) {
                        out.write(Core.toFfmetadata(mine, to - from).getBytes("UTF-8"));
                    }
                    File with = new File(step.splitDir, "dengan_chapter.mkv");
                    FFmpegSession added = FFmpegKit.executeWithArguments(Core.addChapters(part.getAbsolutePath(),
                            meta.getAbsolutePath(), with.getAbsolutePath()));
                    if (cancelled) break;
                    if (!ReturnCode.isSuccess(added.getReturnCode())) return added.getAllLogsAsString();
                    part.delete();
                    part = with;
                }
            }
            Uri to = create(step.folder, base + p[0].substring(p[0].indexOf('_'), p[0].length()));
            made.add(to);
            copy(part, to);
            part.delete();
            step.saved.add(to);
        }
        return null;
    }

    private void update(int number, int index, int count, int stepPercent, long size, boolean force) {
        int inJob = (index * 100 + Math.max(0, stepPercent)) / count;
        int total = jobs.size();
        percent = stepPercent < 0 && count == 1 && total == 1 ? -1 : (number * 100 + inJob) / total;
        bytes = size;
        long now = System.currentTimeMillis();
        long elapsed = now - startedAt - pausedFor;
        if (percent >= 0 && startPercent < 0) startPercent = percent;
        eta = percent > startPercent + 1 && elapsed > 3000
                ? elapsed * (100 - percent) / (percent - startPercent) / 1000 : -1;
        if (now - lastNotify < 700 && !force) return;
        lastNotify = now;
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(PROGRESS, progressNotification());
        changed();
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "MKV Packer",
                    NotificationManager.IMPORTANCE_LOW));
            manager.createNotificationChannel(new NotificationChannel(ALERT, "MKV Packer !",
                    NotificationManager.IMPORTANCE_HIGH));
        }
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder builder(String channel) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, channel) : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_notification);
    }

    private PendingIntent open() {
        Intent intent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    @SuppressWarnings("deprecation")
    private Notification progressNotification() {
        Intent stop = new Intent(this, JobService.class).setAction(CANCEL);
        PendingIntent cancelIntent = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        return builder(CHANNEL)
                .setContentTitle(title())
                .setContentText(eta >= 0 ? etaText + " " + Core.remaining(eta, units) : null)
                .setProgress(100, Math.max(0, percent), percent < 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open())
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, cancelLabel, cancelIntent)
                .build();
    }

    static void start(Context context) {
        running = true;
        cancelled = false;
        percent = -1;
        current = 0;
        bytes = 0;
        eta = -1;
        usedTemp = false;
        result = null;
        error = null;
        question = null;
        Intent intent = new Intent(context, JobService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
        changed();
    }
}
