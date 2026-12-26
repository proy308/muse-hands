package com.prashantroy.musehands;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
public final class State {
    public static final String PREFS="muse_hands";
    public static SharedPreferences prefs(Context c){return c.getSharedPreferences(PREFS,Context.MODE_PRIVATE);}
    public static String publicKey(Context c){return prefs(c).getString("public_key_b64","");}
    public static void setPublicKey(Context c,String v){prefs(c).edit().putString("public_key_b64",v).apply();}
    // --- Connection: persistent by default, optional timed lease ---
    // Session ID is stable while a connection is live, across process
    // death and reboot. Stop/revoke clears it; next start mints a new one.
    public static String leaseId(Context c){return prefs(c).getString("lease_id","");}
    public static String sessionId(Context c){return leaseId(c);}
    public static boolean connectionEnabled(Context c){
        return prefs(c).getBoolean("connection_enabled",false);}
    public static String connectionMode(Context c){
        return prefs(c).getString("connection_mode",
            ConnectionPolicy.MODE_PERSISTENT);}
    public static boolean isPersistent(Context c){
        return ConnectionPolicy.MODE_PERSISTENT.equals(connectionMode(c));}
    public static long leaseExpires(Context c){
        if(connectionEnabled(c)&&isPersistent(c))
            return ConnectionPolicy.PERSISTENT_EXPIRES;
        return prefs(c).getLong("lease_expires",0);}
    public static boolean connectionLive(Context c){
        return ConnectionPolicy.isLive(connectionEnabled(c),
            connectionMode(c),prefs(c).getLong("lease_expires",0),
            System.currentTimeMillis()/1000)
            &&!leaseId(c).isEmpty();}
    public static boolean keepAwakeDim(Context c){
        return prefs(c).getBoolean("keep_awake_dim",false);}
    public static void setKeepAwakeDim(Context c,boolean v){
        prefs(c).edit().putBoolean("keep_awake_dim",v).commit();
        audit(c,"keep_awake_dim","",v?"on":"off");}
    public static boolean relockAfterTask(Context c){
        return prefs(c).getBoolean("relock_after_task",false);}
    public static void setRelockAfterTask(Context c,boolean v){
        prefs(c).edit().putBoolean("relock_after_task",v).commit();
        audit(c,"relock_after_task","",v?"on":"off");}
    public static boolean loopback(Context c){return prefs(c).getBoolean("allow_loopback",false);}
    public static void setLoopback(Context c,boolean v){prefs(c).edit().putBoolean("allow_loopback",v).apply();}
    /**
     * Start or resume. Session invariant: any persisted session ID is
     * reused; only stopLease (Stop/revoke, including timed expiry)
     * clears it, so only the next start after that mints a new ID.
     * A redundant Start Persistent tap while already persistent/live
     * is a no-op for identity and mode. A timed request while
     * persistent is live never downgrades or rotates the session.
     * Timed-to-persistent upgrade keeps the same session ID.
     */
    public static synchronized String startConnection(Context c,
                                                      boolean persistent){
        long now=System.currentTimeMillis()/1000;
        boolean alreadyPersistentLive=connectionLive(c)&&isPersistent(c);
        boolean effectivePersistent=persistent||alreadyPersistentLive;
        String mode=effectivePersistent
            ?ConnectionPolicy.MODE_PERSISTENT
            :ConnectionPolicy.MODE_TIMED;
        String existing=leaseId(c);
        boolean reuse=ConnectionPolicy.reusesSession(existing);
        String id=ConnectionPolicy.chooseSessionId(existing,
            UUID.randomUUID().toString());
        long exp=effectivePersistent?0
            :now+ConnectionPolicy.TIMED_SECONDS;
        prefs(c).edit().putString("lease_id",id)
            .putLong("lease_expires",exp)
            .putBoolean("connection_enabled",true)
            .putString("connection_mode",mode).commit();
        audit(c,"connection_started",id,mode+(reuse?"_resumed":""));
        return id;
    }
    public static String startLease(Context c){
        return startConnection(c,false);
    }
    /** Stop/revoke: clears enabled flag and session ID permanently. */
    public static void stopLease(Context c,String why){
        String id=leaseId(c);
        prefs(c).edit().remove("lease_id").putLong("lease_expires",0)
            .putBoolean("connection_enabled",false).commit();
        audit(c,"connection_stopped",id,why);
    }

    // --- Phase 1 generic whitelist, persisted per package with level ---
    private static final String WHITELIST_KEY="whitelist_v1";
    private static final String SEEDED_KEY="whitelist_seeded_v1";
    private static final String SEED_REVISION_KEY="whitelist_seed_revision";
    private static final String REMOVED_KEY="whitelist_removed_v1";

    /** package -> stored permission level (Phase 2 cap: interact). */
    public static synchronized Map<String,Integer> whitelist(Context c){
        Map<String,Integer> out=new LinkedHashMap<>();
        String raw=prefs(c).getString(WHITELIST_KEY,"");
        if(raw==null||raw.isEmpty()) return out;
        for(String entry:raw.split("\n")){
            int eq=entry.lastIndexOf('=');
            if(eq<=0) continue;
            try{ out.put(entry.substring(0,eq),
                Integer.parseInt(entry.substring(eq+1))); }
            catch(NumberFormatException ignored){}
        }
        return out;
    }
    public static synchronized Set<String> whitelistPackages(Context c){
        return new HashSet<>(whitelist(c).keySet());
    }
    public static synchronized int permissionLevel(Context c,String pkg){
        if(Policy.SELF_PACKAGE.equals(pkg)) return AppPolicy.LEVEL_NONE;
        Integer v=whitelist(c).get(pkg);
        return v==null?AppPolicy.LEVEL_NONE:AppPolicy.effectiveLevel(v);
    }
    /** Packages Prashant removed; seed migration never resurrects them. */
    public static synchronized Set<String> removedPackages(Context c){
        Set<String> out=new HashSet<>();
        String raw=prefs(c).getString(REMOVED_KEY,"");
        if(raw==null||raw.isEmpty()) return out;
        for(String pkg:raw.split("\n"))
            if(!pkg.trim().isEmpty()) out.add(pkg.trim());
        return out;
    }
    private static void saveRemoved(Context c,Set<String> removed){
        List<String> keys=new ArrayList<>(removed);
        Collections.sort(keys);
        prefs(c).edit().putString(REMOVED_KEY,String.join("\n",keys))
            .commit();
    }
    public static synchronized void setWhitelisted(Context c,String pkg,
                                                   boolean on,int level){
        Map<String,Integer> map=whitelist(c);
        Set<String> removed=removedPackages(c);
        if(on&&!AppPolicy.isHardBlocked(pkg)
                &&!Policy.SELF_PACKAGE.equals(pkg)){
            map.put(pkg,Math.max(AppPolicy.LEVEL_OBSERVE,level));
            removed.remove(pkg);
        }else{
            map.remove(pkg);
            if(pkg!=null&&!pkg.isEmpty()) removed.add(pkg);
        }
        saveWhitelist(c,map);
        saveRemoved(c,removed);
        audit(c,on?"whitelist_add":"whitelist_remove",pkg,"ok");
    }
    private static void saveWhitelist(Context c,Map<String,Integer> map){
        StringBuilder b=new StringBuilder();
        List<String> keys=new ArrayList<>(map.keySet());
        Collections.sort(keys);
        for(String k:keys){
            if(b.length()>0) b.append("\n");
            b.append(k).append('=').append(map.get(k));
        }
        prefs(c).edit().putString(WHITELIST_KEY,b.toString()).commit();
    }
    public static Set<String> installedLaunchablePackages(Context c){
        Set<String> out=new HashSet<>();
        try{
            Intent q=new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
            for(ResolveInfo ri:c.getPackageManager()
                    .queryIntentActivities(q,PackageManager.MATCH_ALL))
                if(ri.activityInfo!=null) out.add(ri.activityInfo.packageName);
        }catch(Exception ignored){}
        return out;
    }
    /**
     * Versioned seed migration. Fresh installs seed every installed seed
     * app; existing installs gain only additions newer than their
     * revision (revision 2: The Northern, LinkedIn, Reddit, AliExpress;
     * revision 3: WhatsApp) if installed, so a removed seed stays
     * removed. Removals from v0.2.1 on
     * are tombstoned and never re-seeded. Runs once per revision; a
     * seed app installed after migration is added manually by package.
     */
    public static synchronized void seedWhitelist(Context c,
                                                  Set<String> installed){
        int previous=prefs(c).getInt(SEED_REVISION_KEY,
            prefs(c).getBoolean(SEEDED_KEY,false)?1:0);
        if(previous>=SeedMigration.CURRENT_REVISION) return;
        Map<String,Integer> map=whitelist(c);
        Set<String> add=SeedMigration.packagesToAdd(previous,installed,
            map.keySet(),removedPackages(c));
        for(String pkg:add) map.put(pkg,AppPolicy.LEVEL_OBSERVE);
        saveWhitelist(c,map);
        prefs(c).edit()
            .putInt(SEED_REVISION_KEY,SeedMigration.CURRENT_REVISION)
            .putBoolean(SEEDED_KEY,true).commit();
        audit(c,"whitelist_seed_migration",
            "rev"+previous+"->"+SeedMigration.CURRENT_REVISION,
            "added_"+add.size());
    }
    public static synchronized void seedWhitelist(Context c){
        seedWhitelist(c,installedLaunchablePackages(c));
    }
    /** Backwards-compatible name. */
    public static synchronized void seedWhitelistOnce(Context c,
                                                      Set<String> installed){
        seedWhitelist(c,installed);
    }
    // --- WhatsApp daily send cap (persisted, calendar day local) ---
    private static final String WA_SEND_DATE_KEY="whatsapp_send_date";
    private static final String WA_SEND_COUNT_KEY="whatsapp_send_count";
    public static String todayKey(){
        return new SimpleDateFormat("yyyy-MM-dd",Locale.UK)
            .format(new Date());
    }
    public static synchronized int whatsappSendsToday(Context c){
        return WhatsAppPolicy.effectiveCount(
            prefs(c).getString(WA_SEND_DATE_KEY,""),
            prefs(c).getInt(WA_SEND_COUNT_KEY,0),todayKey());
    }
    public static synchronized boolean whatsappCapReached(Context c){
        return WhatsAppPolicy.capReached(
            prefs(c).getString(WA_SEND_DATE_KEY,""),
            prefs(c).getInt(WA_SEND_COUNT_KEY,0),todayKey());
    }
    /** Increment only after a performed approved WhatsApp send tap. */
    public static synchronized int recordWhatsAppSend(Context c){
        String today=todayKey();
        int next=WhatsAppPolicy.countAfterSend(
            prefs(c).getString(WA_SEND_DATE_KEY,""),
            prefs(c).getInt(WA_SEND_COUNT_KEY,0),today);
        prefs(c).edit().putString(WA_SEND_DATE_KEY,today)
            .putInt(WA_SEND_COUNT_KEY,next).commit();
        audit(c,"whatsapp_send","count_"+next,"ok");
        return next;
    }

    // --- FCM wake channel (v0.4.0): token + state, phone-side only.
    // The token is a delivery address for wake pings, not a
    // credential: sending requires Prashant's Firebase service
    // account on the VM, and a ping grants no authority (PushPolicy).
    public static String pushToken(Context c){
        return prefs(c).getString("push_token","");}
    public static void setPushToken(Context c,String v){
        prefs(c).edit().putString("push_token",v==null?"":v).commit();
        audit(c,"push_token_updated","","stored");}
    public static String pushState(Context c){
        return prefs(c).getString("push_state",
            PushPolicy.STATE_NOT_CONFIGURED);}
    public static void setPushState(Context c,String v){
        prefs(c).edit().putString("push_state",v).apply();}
    public static String pushError(Context c){
        return prefs(c).getString("push_error","");}
    public static void setPushError(Context c,String v){
        prefs(c).edit().putString("push_error",v==null?"":v).apply();}

    // --- Stop pill position (v0.4.1): LayoutParams x/y under the
    // overlay's TOP|END gravity, written only when a drag ends so
    // the pill reappears where Prashant left it across service
    // restarts and reboots. Absent keys mean "never dragged":
    // LeaseService then uses OverlayDragPolicy defaults.
    public static boolean hasOverlayPosition(Context c){
        return prefs(c).contains("overlay_x")
            &&prefs(c).contains("overlay_y");}
    public static int overlayX(Context c){
        return prefs(c).getInt("overlay_x",
            OverlayDragPolicy.DEFAULT_X);}
    public static int overlayY(Context c){
        return prefs(c).getInt("overlay_y",
            OverlayDragPolicy.DEFAULT_Y);}
    public static void setOverlayPosition(Context c,int x,int y){
        prefs(c).edit().putInt("overlay_x",x)
            .putInt("overlay_y",y).commit();}

    public static String fingerprint(String b64){
        try{
            byte[] raw=android.util.Base64.decode(b64,android.util.Base64.DEFAULT);
            byte[] h=java.security.MessageDigest.getInstance("SHA-256").digest(raw);
            StringBuilder b=new StringBuilder();
            for(int i=0;i<8;i++) b.append(String.format("%02x%s",h[i],i==7?"":":"));
            return b.toString();
        }catch(Exception e){return "invalid";}
    }
    public static synchronized void audit(Context c,String event,String id,String result){
        try{
            File f=new File(c.getFilesDir(),"audit.log");
            if(f.exists()&&f.length()>262144){
                File old=new File(c.getFilesDir(),"audit.log.1"); old.delete(); f.renameTo(old);
            }
            String ts=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ",Locale.UK).format(new Date());
            String line=ts+" "+sanitize(event)+" id="+sanitize(id)+" result="+sanitize(result)+"\n";
            try(FileOutputStream out=c.openFileOutput("audit.log",Context.MODE_APPEND)){
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        }catch(Exception ignored){}
    }
    /** One audit entry is always one line, whatever a signed envelope held. */
    static String sanitize(String v){
        if(v==null) return "";
        StringBuilder b=new StringBuilder();
        for(int i=0;i<v.length()&&i<200;i++){
            char c=v.charAt(i);
            boolean ok=(c>='a'&&c<='z')||(c>='A'&&c<='Z')||(c>='0'&&c<='9')
                ||c=='-'||c=='_'||c=='.'||c==':'||c=='+'||c=='=';
            b.append(ok?c:'_');
        }
        return b.toString();
    }
    public static String auditTail(Context c,int maxLines){
        try{
            File f=new File(c.getFilesDir(),"audit.log"); if(!f.exists()) return "No audit entries.";
            List<String> lines=new ArrayList<>();
            try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(f),StandardCharsets.UTF_8))){
                String l; while((l=r.readLine())!=null) lines.add(l);
            }
            int from=Math.max(0,lines.size()-maxLines);
            return String.join("\n",lines.subList(from,lines.size()));
        }catch(Exception e){return "Audit read failed: "+e.getMessage();}
    }
}
