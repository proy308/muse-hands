package com.prashantroy.musehands;

/**
 * Reconnect watchdog logic for the persistent connection.
 * Pure and JVM-testable; LeaseService owns the Handler and the
 * actual server/VPN calls.
 *
 * Why this exists: recovery of a dead listener previously
 * depended solely on VPN callbacks and on bind failure retries
 * capped at 5 attempts. If the accept thread died, or the retry
 * budget was exhausted, nothing retried again until the service
 * restarted. The watchdog polls while the connection is enabled
 * and re-ensures the listener with capped exponential backoff,
 * so a transient failure self-heals and a permanent one does
 * not spin. (The 26 Dec 2026 unreachability incident was in the
 * separate Muse device-pairing channel, not this bridge; this
 * watchdog hardens the bridge's own lifecycle regardless.)
 */
public final class WatchdogPolicy {
    private WatchdogPolicy(){}
    public static final long BASE_DELAY_MS=30000L;
    public static final long MAX_DELAY_MS=300000L;

    /**
     * Delay before the next watchdog tick. failures is the count of
     * consecutive ticks that found the server down (0 while healthy,
     * so a healthy connection is re-checked every BASE_DELAY_MS).
     * Backoff doubles per failure and caps at MAX_DELAY_MS.
     */
    public static long nextDelayMs(int consecutiveFailures){
        if(consecutiveFailures<=0) return BASE_DELAY_MS;
        int shift=Math.min(consecutiveFailures,10);
        long delay=BASE_DELAY_MS<<shift;
        return delay>MAX_DELAY_MS||delay<0?MAX_DELAY_MS:delay;
    }

    /**
     * A recovery attempt is due only when the connection is meant
     * to be live and the listener is not running. When the VPN
     * address is unknown the caller re-scans VPN networks first;
     * that is still an attempt, so it counts here too.
     */
    public static boolean shouldAttempt(boolean accepting,
                                        boolean connectionLive,
                                        boolean serverRunning){
        return accepting&&connectionLive&&!serverRunning;
    }

    /** Failure counter transition after one watchdog tick. */
    public static int nextFailures(int failures,boolean serverRunning){
        return serverRunning?0:failures+1;
    }
}
