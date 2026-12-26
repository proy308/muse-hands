import com.prashantroy.musehands.ServerLifecycle;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

public class ServerLifecycleTest {
    static int passed = 0;

    static void check(String name, Object actual, Object expected) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(name + ": expected " + expected + " got " + actual);
        }
        passed++;
        System.out.println("PASS " + name);
    }

    static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    public static void main(String[] args) throws Exception {
        AtomicBoolean shouldRun = new AtomicBoolean(true);
        ServerLifecycle.Listener listener = new ServerLifecycle.Listener() {
            @Override public boolean shouldRun() { return shouldRun.get(); }
            @Override public void onAccept(Socket socket) {}
        };

        int port = freePort();
        ServerLifecycle lifecycle = new ServerLifecycle();

        // Regression test for duplicate Android VPN callbacks: many
        // simultaneous ensure calls for one address must produce exactly
        // one STARTED result, with the rest ALREADY_RUNNING and no bind race.
        int callers = 16;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return lifecycle.ensure("127.0.0.1", port, listener);
            }));
        }
        ready.await();
        go.countDown();
        int started = 0;
        int already = 0;
        int failed = 0;
        for (Future<Integer> future : futures) {
            int result = future.get();
            if (result == ServerLifecycle.STARTED) started++;
            else if (result == ServerLifecycle.ALREADY_RUNNING) already++;
            else failed++;
        }
        pool.shutdown();
        check("duplicate ensure starts once", started, 1);
        check("duplicate ensure rest already running", already, callers - 1);
        check("duplicate ensure none failed", failed, 0);
        check("running after duplicate ensure", lifecycle.isRunning(), true);
        check("bind address accurate", lifecycle.bindAddress(), "127.0.0.1");
        check("error cleared after start", lifecycle.lastError(), "");
        lifecycle.stop("");
        check("not running after stop", lifecycle.isRunning(), false);
        check("bind address cleared after stop", lifecycle.bindAddress(), "");
        int restart = ServerLifecycle.FAILED;
        for (int i = 0; i < 20 && restart == ServerLifecycle.FAILED; i++) {
            restart = lifecycle.ensure("127.0.0.1", port, listener);
            if (restart == ServerLifecycle.FAILED) Thread.sleep(100);
        }
        check("restart same address and port (" + lifecycle.lastError() + ")", restart, ServerLifecycle.STARTED);
        check("running after restart", lifecycle.isRunning(), true);
        lifecycle.stop("");

        // A genuine bind conflict must be reported accurately, then the
        // same lifecycle must recover once the port is free.
        int conflictPort = freePort();
        ServerSocket occupier = new ServerSocket();
        occupier.setReuseAddress(false);
        occupier.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), conflictPort));
        check("bind conflict fails", lifecycle.ensure("127.0.0.1", conflictPort, listener), ServerLifecycle.FAILED);
        check("not running after bind conflict", lifecycle.isRunning(), false);
        check("bind conflict error recorded", lifecycle.lastError().contains("BindException"), true);
        check("bind attempts recorded", lifecycle.bindAttempts(), 1);
        occupier.close();
        check("recover after bind conflict", lifecycle.ensure("127.0.0.1", conflictPort, listener), ServerLifecycle.STARTED);
        check("error cleared after recovery", lifecycle.lastError(), "");
        check("attempts reset after recovery", lifecycle.bindAttempts(), 0);
        lifecycle.stop("");

        // Gemini critical: a per-connection exception (malformed request,
        // dropped client, parser stack overflow) must not kill the
        // listener. Desktop JDK loopback is intercepted in this VM, so
        // drive dispatch() directly with stub sockets: throw, overflow,
        // then a valid connection must still be served.
        java.util.concurrent.atomic.AtomicInteger accepts =
            new java.util.concurrent.atomic.AtomicInteger();
        java.io.ByteArrayOutputStream served = new java.io.ByteArrayOutputStream();
        ServerLifecycle.Listener flaky = new ServerLifecycle.Listener() {
            @Override public boolean shouldRun() { return true; }
            @Override public void onAccept(Socket socket) throws Exception {
                int n = accepts.incrementAndGet();
                if (n == 1) throw new NumberFormatException("Content-Length: abc");
                if (n == 2) throw new StackOverflowError("deep nesting");
                socket.getOutputStream().write("ok".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        };
        for (int i = 0; i < 3; i++) {
            Socket stub = new Socket() {
                @Override public java.io.OutputStream getOutputStream() { return served; }
                @Override public synchronized void close() {}
            };
            ServerLifecycle.dispatch(flaky, stub);
        }
        check("valid connection after malformed ones",
              served.toString(java.nio.charset.StandardCharsets.UTF_8), "ok");
        check("all three connections dispatched", accepts.get(), 3);

        System.out.println(passed + " ServerLifecycle tests passed");
    }
}
