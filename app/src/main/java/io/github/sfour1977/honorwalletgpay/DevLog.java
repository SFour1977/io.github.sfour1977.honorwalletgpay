package io.github.sfour1977.honorwalletgpay;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedBridge;

/**
 * 统一日志：logcat（XposedBridge.log）+ 后台线程异步写文件，方便用户直接贴回来。
 *
 * <p>写文件不能放在调用线程上：onResume 等主线程热路径也在打日志，同步落盘会掉帧；
 * 队列满时直接丢弃，绝不阻塞调用方。日志文件按大小轮转（保留一份 .old），不会无限增长。
 */
public final class DevLog {

    public static final String TAG = "HWG";

    /** 单个日志文件上限，超过就轮转为 .old（只保留一份备份） */
    private static final long MAX_BYTES = 256 * 1024L;
    private static final int QUEUE_CAPACITY = 512;

    /** java.time 的 DateTimeFormatter 不可变、线程安全（静态 SimpleDateFormat 跨线程会串格式） */
    private static final DateTimeFormatter FMT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.US);

    private static final BlockingQueue<String> QUEUE = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private static final AtomicBoolean WRITER_STARTED = new AtomicBoolean(false);

    /** 以下状态只在写线程里访问 */
    private static String sFile;
    private static boolean sFileResolved;

    private DevLog() {
    }

    public static void i(String msg) {
        log("I", msg, null);
    }

    public static void e(String msg) {
        log("E", msg, null);
    }

    public static void e(String msg, Throwable t) {
        log("E", msg, t);
    }

    private static void log(String level, String msg, Throwable t) {
        try {
            XposedBridge.log(TAG + "/" + level + ": " + msg);
        } catch (Throwable ignored) {
        }
        if (t != null) {
            try {
                XposedBridge.log(t);
            } catch (Throwable ignored) {
            }
        }
        String line = format(level, msg, t);
        if (line == null) {
            return;
        }
        startWriter();
        // 写不过来就丢，不阻塞调用线程
        QUEUE.offer(line);
    }

    private static String format(String level, String msg, Throwable t) {
        try {
            StringBuilder sb = new StringBuilder(FMT.format(LocalDateTime.now()))
                    .append(' ').append(level).append(' ').append(msg).append('\n');
            if (t != null) {
                sb.append("    ").append(t.getClass().getName()).append(": ")
                        .append(t.getMessage()).append('\n');
                StackTraceElement[] st = t.getStackTrace();
                for (int k = 0; k < st.length && k < 12; k++) {
                    sb.append("      at ").append(st[k]).append('\n');
                }
            }
            return sb.toString();
        } catch (Throwable e) {
            return null;
        }
    }

    private static void startWriter() {
        if (WRITER_STARTED.compareAndSet(false, true)) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    drainLoop();
                }
            }, "hwg-log");
            t.setDaemon(true);
            t.start();
        }
    }

    /** 写线程：一次取空队列、合并成一批再追加，减少 open/close 次数。 */
    private static void drainLoop() {
        ArrayList<String> extra = new ArrayList<>();
        StringBuilder batch = new StringBuilder();
        while (true) {
            String first;
            try {
                first = QUEUE.take();
            } catch (InterruptedException e) {
                return;
            }
            extra.clear();
            QUEUE.drainTo(extra);
            batch.setLength(0);
            batch.append(first);
            for (String s : extra) {
                batch.append(s);
            }
            appendToFile(batch.toString());
        }
    }

    private static void appendToFile(String text) {
        if (!sFileResolved) {
            sFile = resolveFile();
            sFileResolved = true;
        }
        if (sFile == null) {
            return;
        }
        try {
            File f = new File(sFile);
            if (f.length() > MAX_BYTES) {
                rotate(f);
            }
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 轮转：当前文件改名为 .old（覆盖上一份备份），下次写入自然新建。 */
    private static void rotate(File f) {
        File old = new File(f.getPath() + ".old");
        //noinspection ResultOfMethodCallIgnored
        old.delete();
        //noinspection ResultOfMethodCallIgnored
        f.renameTo(old);
    }

    private static String resolveFile() {
        for (String p : Conf.LOG_PATHS) {
            try {
                File f = new File(p);
                File dir = f.getParentFile();
                if (dir != null && !dir.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }
                if (f.exists() || f.createNewFile()) {
                    if (f.canWrite()) {
                        return p;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}