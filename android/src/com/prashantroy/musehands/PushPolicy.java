package com.prashantroy.musehands;

import java.util.Map;

/**
 * FCM wake-channel policy. Pure and JVM-testable.
 *
 * The push channel exists for exactly one job: reviving a dead
 * app process so the persistent connection reconnects. A push
 * carries NO command content and grants NO authority: the only
 * payload accepted is a bare {"type":"wake"} data message. Any
 * push carrying command-shaped keys is ignored whole, and every
 * real command still arrives over the signed Tailscale channel
 * and passes the full Policy validation (signature, session,
 * expiry, replay, whitelist, approval) before anything happens.
 * Waking the screen is likewise not done on push receipt; the
 * signed "wake" command does that after validation.
 */
public final class PushPolicy {
    private PushPolicy(){}
    public static final String STATE_NOT_CONFIGURED="not_configured";
    public static final String STATE_CONFIGURED="configured";

    /** True only for a bare wake ping with no command content. */
    public static boolean isWakeData(Map<String,String> data){
        if(data==null) return false;
        if(!"wake".equals(data.get("type"))) return false;
        for(String k:data.keySet()){
            if(!"type".equals(k)&&!"sent_at".equals(k)) return false;
        }
        return true;
    }

    /**
     * A wake push may only reconnect a connection Prashant left
     * live. After Stop/revoke it must do nothing: a stale token in
     * the sender must never resurrect a revoked connection.
     */
    public static boolean shouldReconnect(boolean connectionLive){
        return connectionLive;
    }

    /**
     * Firebase config state from the values baked at build time
     * (generated from google-services.json by build.sh, or the
     * checked-in placeholders when no file was supplied). Any
     * placeholder or missing value means the whole push channel
     * stays inert: Firebase is never initialised, so a placeholder
     * build behaves exactly like v0.3.5.
     */
    public static String configState(String appId,String senderId,
                                     String apiKey,String projectId){
        if(isPlaceholder(appId)||isPlaceholder(senderId)
                ||isPlaceholder(apiKey)||isPlaceholder(projectId))
            return STATE_NOT_CONFIGURED;
        return STATE_CONFIGURED;
    }
    private static boolean isPlaceholder(String v){
        return v==null||v.trim().isEmpty()
            ||v.contains("PLACEHOLDER")
            ||"000000000000".equals(v.trim());
    }
}
