package com.prashantroy.musehands;
import java.util.Locale;
/**
 * Replay decision logic, separated from Android SQLite so it is unit-testable.
 * The caller must run checkAndAdd inside one database transaction and must
 * serialize callers. Existence is queried explicitly. Note the physical
 * replay failures in v0.1.1/v0.1.2 were caused by the prune predicate's
 * TEXT-bound comparison wiping rows (see ReplayDb), not by insert return
 * values.
 */
public final class ReplayGate {
    public interface Store {
        void pruneExpired(long now) throws Exception;
        boolean exists(String canonicalId) throws Exception;
        void insert(String canonicalId,long expiresAt) throws Exception;
    }
    private ReplayGate(){}
    public static String canonicalId(String id){
        return id==null?"":id.toLowerCase(Locale.ROOT);
    }
    /** True only for a newly recorded command. Any store failure fails closed. */
    public static boolean checkAndAdd(Store store,String id,long expiresAt,long now){
        String canonical=canonicalId(id);
        if(canonical.isEmpty()) return false;
        try{
            store.pruneExpired(now);
            if(store.exists(canonical)) return false;
            store.insert(canonical,expiresAt);
            return true;
        }catch(Exception e){
            return false;
        }
    }
}
