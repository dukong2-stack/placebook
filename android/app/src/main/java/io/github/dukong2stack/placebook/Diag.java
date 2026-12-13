package io.github.dukong2stack.placebook;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 진단 기록: 앱이 죽은 이유(crash.log)와 공항 알림·서비스 등 주요 사건(diag.log). 설정 → 진단 정보에서 봄 */
final class Diag {

    static final String LOG = "diag.log";
    static final String CRASH = "crash.log";
    private static boolean installed = false;

    private Diag() {}

    static synchronized void install(Context c) {
        if (installed) return;
        installed = true;
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String s = sw.toString();
                if (s.length() > 6000) s = s.substring(0, 6000);
                write(app, CRASH, "=== " + now() + " (" + t.getName() + ")\n" + s + "\n", 20_000);
            } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    static void log(Context c, String msg) {
        write(c.getApplicationContext(), LOG, now() + "  " + msg + "\n", 30_000);
    }

    static String read(Context c, String name) {
        try {
            File f = new File(c.getFilesDir(), name);
            if (!f.exists()) return "";
            return new String(bytes(f), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] bytes(File f) throws java.io.IOException {
        try (FileInputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    static synchronized void clear(Context c) {
        new File(c.getFilesDir(), LOG).delete();
        new File(c.getFilesDir(), CRASH).delete();
    }

    private static synchronized void write(Context c, String name, String text, int cap) {
        try {
            File f = new File(c.getFilesDir(), name);
            if (f.exists() && f.length() > cap) {
                String old = new String(bytes(f), StandardCharsets.UTF_8);
                old = old.substring(old.length() / 2);
                try (FileOutputStream o = new FileOutputStream(f, false)) {
                    o.write(old.getBytes(StandardCharsets.UTF_8));
                }
            }
            try (FileOutputStream o = new FileOutputStream(f, true)) {
                o.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    private static String now() {
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
    }

    /** 한국 안인지 (웹앱 inKorea와 같은 기준: 일본 규슈·쓰시마·주고쿠는 제외) */
    static boolean inKorea(double lat, double lng) {
        if (!(lat > 32.5 && lat < 39.5 && lng > 123.5 && lng < 132.5)) return false;
        if (lat < 34.8 && lng > 129.0) return false;
        if (lat < 35.0 && lng > 129.35) return false;
        if (lat < 35.6 && lng > 130.5) return false;
        return true;
    }
}
