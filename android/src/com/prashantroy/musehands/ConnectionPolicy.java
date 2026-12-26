package com.prashantroy.musehands;

/** Pure persistent-connection logic. JVM-testable.
 *  Persistent mode: session stays live until Stop/revoke, across
 *  process death and reboot. Timed mode: 10-minute lease expiry. */
public final class ConnectionPolicy {
    private ConnectionPolicy(){}
    public static final String MODE_PERSISTENT="persistent";
    public static final String MODE_TIMED="timed";
    public static final long TIMED_SECONDS=600L;
    /** Far-future expiry passed to Policy.validate in persistent mode. */
    public static final long PERSISTENT_EXPIRES=4102444800L; // 2100-01-01

    public static long expiresAt(String mode,long nowSeconds){
        return MODE_PERSISTENT.equals(mode)
            ?PERSISTENT_EXPIRES:nowSeconds+TIMED_SECONDS;
    }
    public static boolean isLive(boolean enabled,String mode,
                                 long expiresAt,long nowSeconds){
        if(!enabled) return false;
        if(MODE_PERSISTENT.equals(mode)) return true;
        return expiresAt>nowSeconds;
    }
    /**
     * Tailscale CGNAT range 100.64.0.0/10, strict dotted quad:
     * exactly four decimal octets, each 0..255, no signs, spaces or
     * leading zeros. Caller must still restrict to VPN networks:
     * carriers also use this range on cellular interfaces.
     */
    public static boolean isTailnetAddress(String ip){
        if(ip==null) return false;
        String[] p=ip.split("\\.",-1);
        if(p.length!=4) return false;
        int[] octet=new int[4];
        for(int i=0;i<4;i++){
            String part=p[i];
            if(part.isEmpty()||part.length()>3) return false;
            if(part.length()>1&&part.charAt(0)=='0') return false;
            for(int j=0;j<part.length();j++){
                char c=part.charAt(j);
                if(c<'0'||c>'9') return false;
            }
            octet[i]=Integer.parseInt(part);
            if(octet[i]>255) return false;
        }
        return octet[0]==100&&octet[1]>=64&&octet[1]<=127;
    }

    /** Boot/process restart should resume only a live connection. */
    public static boolean shouldRestart(boolean enabled,String mode,
                                        long expiresAt,long nowSeconds){
        return isLive(enabled,mode,expiresAt,nowSeconds);
    }

    /**
     * Session identity invariant (v0.3.3): a persisted session ID is
     * reused on every start/resume/upgrade. Only Stop/revoke clears
     * it (State.stopLease), so only the first start after Stop/revoke
     * (or a fresh install) mints. This covers Start Persistent tapped
     * while already persistent/live, timed-to-persistent upgrade,
     * service death, boot and app-update resume: helper config never
     * breaks from a redundant Start tap.
     */
    public static String chooseSessionId(String existingId,
                                         String generatedId){
        return existingId!=null&&!existingId.trim().isEmpty()
            ?existingId:generatedId;
    }
    public static boolean reusesSession(String existingId){
        return existingId!=null&&!existingId.trim().isEmpty();
    }

    /** Start-button presentation. Pure so UI state is JVM-testable. */
    public static final class StartButtonState {
        public final String label; public final boolean enabled;
        StartButtonState(String label,boolean enabled){
            this.label=label; this.enabled=enabled;
        }
    }
    public static StartButtonState persistentButton(boolean live,
            boolean persistent,boolean serverRunning){
        if(live&&persistent)
            return serverRunning
                ?new StartButtonState(
                    "Persistent connection already live",false)
                :new StartButtonState(
                    "Persistent connection live, resume server "
                    +"(same session)",true);
        if(live)
            return new StartButtonState(
                "Upgrade to persistent connection (same session)",true);
        return new StartButtonState(
            "Start persistent connection (unattended)",true);
    }
    public static StartButtonState timedButton(boolean live,
            boolean persistent){
        if(live&&persistent)
            return new StartButtonState(
                "Timed lease unavailable while persistent is live",
                false);
        if(live)
            return new StartButtonState(
                "Timed lease already live",false);
        return new StartButtonState(
            "Start 10-minute timed lease",true);
    }

    /** PackageInfo versionName, never a hardcoded literal. */
    public static String resolveVersion(String packageVersionName){
        return packageVersionName!=null
            &&!packageVersionName.trim().isEmpty()
            ?packageVersionName.trim():"unknown";
    }

    /**
     * Battery-exemption button presentation (v0.4.0). The exemption
     * request intent existed since Phase 2, but the button always
     * read the same whether or not the exemption was already held,
     * so its state was invisible at a glance. Pure so it is
     * JVM-testable; MainActivity supplies the live PowerManager
     * answer for this package.
     */
    public static String batteryButtonLabel(boolean exempt){
        return exempt
            ?"Battery: unrestricted (exemption held)"
            :"Battery: allow unrestricted (ignore optimisation)";
    }
    public static boolean batteryButtonEnabled(boolean exempt){
        return !exempt;
    }
    /**
     * Status vocabulary shared by status JSON and the UI, so the
     * helper and the phone never describe exemption differently.
     */
    public static String batteryState(boolean exempt){
        return exempt?"exempt":"not_exempt";
    }
}
