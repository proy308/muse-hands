package com.prashantroy.musehands;

import java.util.*;

/**
 * Package policy. Default deny: only user-whitelisted apps may be
 * observed, screenshotted or acted in, and the hard-block list wins
 * even if a package were ever added to the allowlist by mistake.
 *
 * Allowlist package names verified 23 December 2026 from Google Play
 * listing URLs (the id= parameter):
 *   Amazon Shopping          com.amazon.mShop.android.shopping
 *   Tesco Grocery & Clubcard com.tesco.grocery.view
 *   The Northern             com.fitnessmobileapps.thenorthernlawntennisclub
 *   Mindbody                 com.mindbodyonline.connect
 *   Better UK                com.innovatise.bettergll
 *   LinkedIn                 com.linkedin.android
 *   Reddit                   com.reddit.frontpage
 *   AliExpress               com.alibaba.aliexpresshd
 *   WhatsApp                 com.whatsapp
 * If Prashant's installed build differs, observe fails closed with
 * package_mismatch and the installed package must be confirmed on the
 * phone before this list changes. Never widen by guessing.
 */
public final class AppPolicy {
    private AppPolicy(){}

    /** Permission levels. Phase 2 caps every app at INTERACT;
     *  consequential actions additionally need chat approval per action. */
    public static final int LEVEL_NONE=0;
    public static final int LEVEL_OBSERVE=1;
    public static final int LEVEL_INTERACT=2;
    public static final int LEVEL_CONSEQUENTIAL=3; // approval-gated
    public static final int PHASE_CAP=LEVEL_INTERACT;

    /**
     * Seed apps, whitelisted by seed migration only if installed.
     * Any other app becomes observable by adding its package in-app;
     * no code change needed per app.
     */
    public static final Map<String,String> SEED_APPS;
    static {
        Map<String,String> m=new LinkedHashMap<>();
        m.put("com.amazon.mShop.android.shopping","Amazon Shopping");
        m.put("com.tesco.grocery.view","Tesco Grocery & Clubcard");
        m.put("com.fitnessmobileapps.thenorthernlawntennisclub",
            "The Northern");
        m.put("com.mindbodyonline.connect","Mindbody");
        m.put("com.innovatise.bettergll","Better UK");
        m.put("com.linkedin.android","LinkedIn");
        m.put("com.reddit.frontpage","Reddit");
        m.put("com.alibaba.aliexpresshd","AliExpress");
        m.put("com.whatsapp","WhatsApp");
        SEED_APPS=Collections.unmodifiableMap(m);
    }

    /** Exact hard-blocked packages: other messaging, email, VPN control,
     *  stores, installer, system. Email/SMS/messaging carry OTPs and
     *  reset links; Tailscale control could cut or widen the only
     *  network boundary; Device Care can kill/sleep the service. */
    private static final Set<String> HARD_BLOCK_EXACT=new HashSet<>(Arrays.asList(
        "com.whatsapp.w4b",
        "com.tailscale.ipn",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging","com.android.mms",
        "com.samsung.android.mms",
        "com.google.android.gm","com.microsoft.office.outlook",
        "com.samsung.android.email.provider",
        "com.samsung.android.email.composer",
        "com.yahoo.mobile.client.android.mail","com.fsck.k9",
        "eu.faircode.email","com.protonmail.android","me.proton.mail",
        "ch.protonmail.android",
        "org.telegram.messenger","org.telegram.messenger.web",
        "org.thoughtcrime.securesms","com.discord",
        "com.samsung.android.lool",
        "com.android.settings","com.samsung.android.settings",
        "com.android.packageinstaller","com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.android.vending","com.sec.android.app.samsungapps",
        "com.android.permissioncontroller","com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.android.systemui","com.samsung.android.systemui",
        "com.google.android.gms","com.google.android.gsf",
        "com.samsung.android.samsungpass","com.samsung.android.spay",
        "com.samsung.android.spayfw","com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.files",
        "com.samsung.android.authfw","com.samsung.android.samsungaccount"
    ));

    /**
     * Package-name fragments that mark banking, authenticator and
     * password-manager apps. Default deny already excludes every one of
     * these; the fragments exist so an overlay or foreground window from
     * such an app is classified blocked (fail closed) rather than merely
     * unknown, and so a future allowlist edit cannot quietly admit one.
     */
    private static final String[] HARD_BLOCK_FRAGMENTS={
        "bank","banking","hsbc","barclays","lloyds","natwest","santander",
        "halifax","nationwide","monzo","starling","revolut","wise",
        "authenticator","authy","bitwarden","1password","lastpass",
        "dashlane","keepass","password","vault","wallet","paytm",
        "gpay","samsungpay","applepay",
        // Missing UK banks/fintech (Gemini M10). Dot-anchored chase/
        // tsb avoid matching purchase/itsbetter style packages.
        // None matches a seed
        // app: amazon/tesco/northern/mindbody/bettergll/linkedin/
        // reddit/aliexpress contain none of these fragments.
        ".chase","firstdirect",".tsb.","virginmoney","paypal","klarna",
        "amex","curve","trading212","vanguard",
        // Messaging/email/VPN clones and variants.
        "tailscale","telegram","discord","outlook","gmail",
        "messaging","securesms"
    };

    /** Generic whitelist check: user-whitelisted, not hard-blocked.
     *  Self is never whitelisted for app actions (C1): status and
     *  observe_self are the only self paths. */
    public static boolean isWhitelisted(String pkg,Set<String> whitelist){
        if(pkg==null||isHardBlocked(pkg)) return false;
        if(Policy.SELF_PACKAGE.equals(pkg)) return false;
        return whitelist!=null&&whitelist.contains(pkg);
    }

    public static boolean isSeedApp(String pkg){
        return pkg!=null&&SEED_APPS.containsKey(pkg);
    }

    /** Effective level this build will honour, whatever is stored. */
    public static int effectiveLevel(int storedLevel){
        return Math.max(LEVEL_NONE,Math.min(storedLevel,PHASE_CAP));
    }

    public static boolean isHardBlocked(String pkg){
        if(pkg==null||pkg.isEmpty()) return true;
        String p=pkg.toLowerCase(Locale.ROOT);
        if(HARD_BLOCK_EXACT.contains(p)) return true;
        // Self is never hard-blocked by fragment matching.
        if(Policy.SELF_PACKAGE.equals(p)) return false;
        for(String f:HARD_BLOCK_FRAGMENTS) if(p.contains(f)) return true;
        return false;
    }

    /** Human reason a package is hard-blocked, or "" if it is not.
     *  Shown disabled in the app manager; never whitelistable. */
    public static String blockReason(String pkg){
        if(pkg==null||pkg.isEmpty()) return "Hard-blocked";
        String p=pkg.toLowerCase(Locale.ROOT);
        if(Policy.SELF_PACKAGE.equals(p))
            return "Self: control denied, status/observe_self only";
        if(!isHardBlocked(pkg)) return "";
        if(p.equals("com.tailscale.ipn")||p.contains("tailscale"))
            return "Hard-blocked: VPN control";
        if(p.equals("com.samsung.android.lool"))
            return "Hard-blocked: Device Care";
        if(p.contains("whatsapp")||p.contains("telegram")
                ||p.contains("discord")||p.contains("securesms")
                ||p.contains("messaging")||p.endsWith(".mms"))
            return "Hard-blocked: messaging";
        if(p.equals("com.google.android.gm")||p.contains("outlook")
                ||p.contains("gmail")||p.contains("email")
                ||p.equals("com.fsck.k9")||p.contains("protonmail")
                ||p.equals("me.proton.mail"))
            return "Hard-blocked: email";
        if(p.equals("com.android.settings")
                ||p.equals("com.samsung.android.settings"))
            return "Hard-blocked: system settings";
        if(p.contains("packageinstaller"))
            return "Hard-blocked: package installer";
        if(p.equals("com.android.vending")
                ||p.equals("com.sec.android.app.samsungapps"))
            return "Hard-blocked: app store";
        if(p.contains("permissioncontroller"))
            return "Hard-blocked: permission controller";
        if(p.contains("systemui")) return "Hard-blocked: system UI";
        if(p.contains("wallet")||p.contains("samsungpay")
                ||p.contains("spay")||p.contains("gpay")
                ||p.contains("applepay")||p.contains("paytm")
                ||p.contains("paypal")||p.contains("klarna")
                ||p.contains("amex")||p.contains("curve"))
            return "Hard-blocked: wallet/payment";
        if(p.contains("authenticator")||p.contains("authy")
                ||p.contains("authfw"))
            return "Hard-blocked: authenticator";
        if(p.contains("bitwarden")||p.contains("1password")
                ||p.contains("lastpass")||p.contains("dashlane")
                ||p.contains("keepass")||p.contains("password")
                ||p.contains("vault"))
            return "Hard-blocked: password manager";
        return "Hard-blocked: banking/finance";
    }

    public static String seedSummary(){
        StringBuilder b=new StringBuilder();
        for(Map.Entry<String,String> e:SEED_APPS.entrySet()){
            if(b.length()>0) b.append("\n");
            b.append(e.getValue()).append(" (").append(e.getKey()).append(")");
        }
        return b.toString();
    }
}
