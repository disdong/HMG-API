package kr.hscan.recorder;

import android.os.IBinder;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The head unit's telematics CAN service (tm_hscan_service), reached the way the car's
 * own apps reach it: its interface comes from the car's framework library
 * (/system/framework/com.hkmc.ext.hcan.jar, loaded here, never copied), the binder from
 * ServiceManager, then Stub.asInterface. Nothing is sent on the bus: these are the
 * service's getters, which answer from what it already received.
 */
final class Hscan {
    static final String JAR = "/system/framework/com.hkmc.ext.hcan.jar";
    static final String PKG = "com.hkmc.telematics.hscan.tm_interface.";
    static final String IFACE = PKG + "ITM_HSCANService";
    static final String ADAPTER = PKG + "TM_HSCANAdapter";
    static final long CALL_TIMEOUT_MS = 500;

    /** one method of the interface, and whether it may be read */
    static final class Fn {
        final Method m;
        final String why;        // "" when readable
        final int code;          // Stub's TRANSACTION_ number, -1 when unknown
        Fn(Method m, String why, int code) { this.m = m; this.why = why; this.code = code; }
        boolean readable() { return why.isEmpty(); }
        String name() { return m.getName(); }
        String signature() {
            StringBuilder s = new StringBuilder(m.getReturnType().getSimpleName()).append(' ').append(m.getName()).append('(');
            Class<?>[] p = m.getParameterTypes();
            for (int i = 0; i < p.length; i++) s.append(i > 0 ? ", " : "").append(p[i].getSimpleName());
            return s.append(')').toString();
        }
    }

    /** a value read, or why not */
    static final class Read {
        final String value, error;
        final long ms;
        Read(String value, String error, long ms) { this.value = value; this.error = error; this.ms = ms; }
    }

    final String serviceName;
    final Object service;            // the interface's proxy
    final List<Fn> fns;
    private ExecutorService pool = Executors.newSingleThreadExecutor();

    private Hscan(String serviceName, Object service, List<Fn> fns) {
        this.serviceName = serviceName;
        this.service = service;
        this.fns = fns;
    }

    /** throws with a Korean reason when the car has no such service */
    static Hscan open(ClassLoader parent) throws Exception {
        if (!new java.io.File(JAR).exists()) throw new Exception("이 차에는 " + JAR + " 가 없습니다");
        ClassLoader cl = new dalvik.system.PathClassLoader(JAR, parent);
        Class<?> iface = cl.loadClass(IFACE);
        String name = "tm_hscan_service";
        try {
            Field f = cl.loadClass(ADAPTER).getDeclaredField("TM_HSCAN_SERVICE");
            f.setAccessible(true);
            Object v = f.get(null);
            if (v instanceof String && !((String) v).isEmpty()) name = (String) v;
        } catch (Throwable ignored) {
            // older builds: the usual name
        }
        IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, name);
        if (b == null) throw new Exception("서비스 " + name + " 가 실행 중이 아닙니다");
        Class<?> stub = cl.loadClass(IFACE + "$Stub");
        Object proxy = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
        if (proxy == null) throw new Exception("서비스에 연결하지 못했습니다");

        Map<String, Integer> codes = new LinkedHashMap<String, Integer>();
        for (Field f : stub.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != int.class || !f.getName().startsWith("TRANSACTION_")) continue;
            f.setAccessible(true);
            codes.put(f.getName().substring("TRANSACTION_".length()), f.getInt(null));
        }
        List<Fn> fns = new ArrayList<Fn>();
        for (Method m : iface.getDeclaredMethods()) {
            Integer code = codes.get(m.getName());
            fns.add(new Fn(m, SafeFilter.whyNot(m.getName(), m.getParameterTypes(), m.getReturnType()), code == null ? -1 : code));
        }
        Collections.sort(fns, new Comparator<Fn>() {
            public int compare(Fn a, Fn b) { return a.name().compareTo(b.name()) != 0 ? a.name().compareTo(b.name()) : a.signature().compareTo(b.signature()); }
        });
        return new Hscan(name, proxy, fns);
    }

    /** one getter, at most CALL_TIMEOUT_MS: a stuck call gets its own thread dropped */
    Read read(final Fn fn) {
        if (!fn.readable()) return new Read(null, fn.why, 0);
        long t0 = System.nanoTime();
        Future<Object> f = pool.submit(new Callable<Object>() {
            public Object call() throws Exception {
                return fn.m.getParameterTypes().length == 1 ? fn.m.invoke(service, (byte) 0) : fn.m.invoke(service);
            }
        });
        try {
            Object v = f.get(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return new Read(Values.text(v), null, (System.nanoTime() - t0) / 1000000);
        } catch (TimeoutException e) {
            f.cancel(true);
            pool.shutdownNow();
            pool = Executors.newSingleThreadExecutor();
            return new Read(null, "응답 없음(" + CALL_TIMEOUT_MS + "ms 초과)", CALL_TIMEOUT_MS);
        } catch (Exception e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            if (c instanceof java.lang.reflect.InvocationTargetException && c.getCause() != null) c = c.getCause();
            return new Read(null, c.getClass().getSimpleName() + (c.getMessage() == null ? "" : ": " + c.getMessage()), (System.nanoTime() - t0) / 1000000);
        }
    }

    void close() { pool.shutdownNow(); }

    /** is the hscan_mux socket there (abstract sockets show as @name in /proc/net/unix) */
    static boolean muxPresent() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/net/unix"));
            try {
                for (String l; (l = r.readLine()) != null; ) if (l.endsWith("@hscan_mux")) return true;
            } finally {
                r.close();
            }
        } catch (Exception ignored) {
            // unreadable: unknown
        }
        return false;
    }

    static String prop(String name) {
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, name);
            return v == null ? "" : (String) v;
        } catch (Throwable t) {
            return "";
        }
    }

    static String args(Method m) { return Arrays.toString(m.getParameterTypes()); }
}
