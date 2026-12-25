package io.github.sfour1977.honorwalletgpay;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** 跑一条 shell 命令（可选 root）。不抛异常，结果都放在 Result 里。 */
public final class Shell {

    private static final int TIMEOUT_SECONDS = 20;

    public static final class Result {
        public final boolean ok;
        public final int code;
        public final String output;

        Result(boolean ok, int code, String output) {
            this.ok = ok;
            this.code = code;
            this.output = output;
        }

        @Override
        public String toString() {
            return "ok=" + ok + " code=" + code + " out=" + output;
        }
    }

    private Shell() {
    }

    /**
     * 可执行文件不一定在 PATH 里：KernelSU 是按「授权过的进程」才把 su 挂进命名空间的，
     * 一旦授权失效就是 {@code error=2, No such file or directory}；Magisk/其它 root 方案的路径也不统一。
     * 这里按候选路径逐个试，找到能跑的就记下来。
     */
    private static final String[] SU_CANDIDATES = {
            "su",
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/magisk/su",
    };

    private static volatile String sSuPath;

    public static Result su(String command) {
        String cached = sSuPath;
        if (cached != null) {
            Result r = exec(new String[]{cached, "-c", command});
            if (!notFound(r)) {
                return r;
            }
            sSuPath = null;
        }
        for (String path : SU_CANDIDATES) {
            Result r = exec(new String[]{path, "-c", command});
            if (notFound(r)) {
                continue;
            }
            sSuPath = path;
            return r;
        }
        return new Result(false, -1,
                "root 不可用：找不到 su（请在 KernelSU/Magisk 里给「荣耀钱包 GPay」授权后重试）");
    }

    private static boolean notFound(Result r) {
        if (r == null || r.output == null) {
            return false;
        }
        String s = r.output;
        return s.contains("No such file or directory") || s.contains("error=2")
                || s.contains("ENOENT");
    }

    public static Result sh(String command) {
        return exec(new String[]{"sh", "-c", command});
    }

    private static Result exec(final String[] argv) {
        Process p = null;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(true).start();
            final Process proc = p;
            // 边跑边读：如果等进程退出后再读，输出超过管道缓冲（约 64 KB）子进程会阻塞在 write 上直到超时
            final StringBuffer sb = new StringBuffer();
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader r = new BufferedReader(
                            new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = r.readLine()) != null) {
                            if (sb.length() > 0) {
                                sb.append('\n');
                            }
                            sb.append(line);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "hwg-shell-reader");
            reader.setDaemon(true);
            reader.start();

            boolean finished = p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                reader.join(300);
                return new Result(false, -1, "timeout after " + TIMEOUT_SECONDS + "s"
                        + (sb.length() == 0 ? "" : ": " + sb));
            }
            // 进程退出后流里可能还有没读完的输出，稍等 reader 收尾（不无限等：子进程可能留下了占着管道的孤儿）
            reader.join(1000);
            int code = p.exitValue();
            return new Result(code == 0, code, sb.toString().trim());
        } catch (IOException e) {
            return new Result(false, -1, e.getClass().getSimpleName() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (p != null) {
                p.destroyForcibly();
            }
            return new Result(false, -1, "interrupted");
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
    }
}
