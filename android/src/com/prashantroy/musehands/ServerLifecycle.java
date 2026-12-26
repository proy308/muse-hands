package com.prashantroy.musehands;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * Owns the single Phase 0 listener.
 *
 * Android may deliver onAvailable and onLinkPropertiesChanged for the same
 * VPN in quick succession. Binding synchronously here, before starting the
 * accept thread, prevents two callbacks from racing to bind the same port.
 * All mutable lifecycle state is guarded by this object's monitor. The
 * accept loop itself runs outside the monitor.
 */
public final class ServerLifecycle {
    public interface Listener {
        boolean shouldRun();
        void onAccept(Socket socket) throws Exception;
    }

    public static final int STARTED = 1;
    public static final int ALREADY_RUNNING = 0;
    public static final int FAILED = -1;

    private ServerSocket server;
    private Thread thread;
    private String bindAddress = "";
    private int bindPort = -1;
    private String lastError = "";
    private int generation = 0;
    private int bindAttempts = 0;

    /**
     * Ensure one listener is bound to address:port. Repeated calls for the
     * same live listener are no-ops and do not close or restart it.
     */
    public synchronized int ensure(String address, int port, Listener listener) {
        if (address == null || address.isEmpty()) {
            lastError = "No TRANSPORT_VPN tailnet address";
            return FAILED;
        }
        if (address.equals(bindAddress) && port == bindPort && server != null && !server.isClosed()
                && thread != null && thread.isAlive()) {
            lastError = "";
            return ALREADY_RUNNING;
        }

        closeLocked();
        ServerSocket candidate = null;
        try {
            candidate = new ServerSocket();
            candidate.setReuseAddress(true);
            candidate.bind(new InetSocketAddress(InetAddress.getByName(address), port), 4);
            candidate.setSoTimeout(1000);

            server = candidate;
            bindAddress = address;
            bindPort = port;
            lastError = "";
            bindAttempts = 0;
            final ServerSocket listening = candidate;
            final int gen = ++generation;
            thread = new Thread(() -> serve(listening, gen, listener), "muse-hands-server");
            thread.setDaemon(true);
            thread.start();
            return STARTED;
        } catch (Exception e) {
            if (candidate != null) {
                try { candidate.close(); } catch (IOException ignored) {}
            }
            server = null;
            thread = null;
            bindAddress = "";
            bindPort = -1;
            lastError = e.toString();
            bindAttempts++;
            return FAILED;
        }
    }

    private void serve(ServerSocket listening, int gen, Listener listener) {
        try {
            while (isCurrent(listening, gen) && listener.shouldRun()) {
                Socket socket;
                try {
                    socket = listening.accept();
                } catch (SocketTimeoutException ignored) {
                    // Re-check lease and generation once a second.
                    continue;
                }
                dispatch(listener, socket);
            }
        } catch (Exception e) {
            synchronized (this) {
                if (server == listening && generation == gen && listener.shouldRun()) {
                    lastError = e.toString();
                }
            }
        } finally {
            synchronized (this) {
                if (server == listening) {
                    server = null;
                    thread = null;
                    bindAddress = "";
                    bindPort = -1;
                }
            }
            try { listening.close(); } catch (IOException ignored) {}
        }
    }

    /**
     * Isolate per-connection failures: one malformed request, dropped
     * client or parser stack overflow must not kill the listener for
     * the rest of the lease. Public for tests, because desktop
     * JDK loopback in the build VM is intercepted and cannot drive a
     * real accept loop.
     */
    public static void dispatch(Listener listener, Socket socket) {
        try (Socket accepted = socket) {
            listener.onAccept(accepted);
        } catch (Exception | StackOverflowError perConnection) {
            // Deliberately swallowed; LeaseService audits/answers what
            // it can, and the accept loop re-checks currency.
        }
    }

    private synchronized boolean isCurrent(ServerSocket listening, int gen) {
        return server == listening && generation == gen && !listening.isClosed();
    }

    private void closeLocked() {
        generation++;
        if (server != null) {
            try { server.close(); } catch (IOException ignored) {}
        }
        server = null;
        thread = null;
        bindAddress = "";
        bindPort = -1;
    }

    /** Close the listener. A null error leaves the previous error unchanged. */
    public synchronized void stop(String error) {
        closeLocked();
        bindAttempts = 0;
        if (error != null) lastError = error;
    }

    public synchronized boolean isRunning() {
        return server != null && !server.isClosed() && thread != null && thread.isAlive();
    }

    public synchronized String bindAddress() {
        return isRunning() ? bindAddress : "";
    }

    public synchronized String lastError() {
        return lastError;
    }

    public synchronized int bindAttempts() {
        return bindAttempts;
    }
}
