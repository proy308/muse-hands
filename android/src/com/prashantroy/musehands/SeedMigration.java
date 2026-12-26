package com.prashantroy.musehands;

import java.util.*;

/**
 * Pure seed-whitelist migration logic, unit-testable without Android.
 *
 * Revision 1 was v0.2.0 first-run seeding (Amazon, Tesco, Mindbody,
 * Better). Revision 2 adds The Northern, LinkedIn, Reddit and
 * AliExpress. Revision 3 adds WhatsApp (approved 24 Dec 2026 with
 * WhatsAppPolicy guardrails). On an existing install only additions
 * newer than its revision are candidates, so a seed Prashant removed
 * is not resurrected.
 * Packages removed after this build are tombstoned in State and are
 * never re-seeded. A revision-2 package manually added and removed
 * before v0.2.1 left no tombstone, so that one case cannot be told
 * apart from never-seeded and may be added once if installed.
 */
public final class SeedMigration {
    private SeedMigration(){}

    public static final int CURRENT_REVISION=3;

    public static final Set<String> ADDED_IN_REVISION_2=
        Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.fitnessmobileapps.thenorthernlawntennisclub",
            "com.linkedin.android",
            "com.reddit.frontpage",
            "com.alibaba.aliexpresshd")));

    public static final Set<String> ADDED_IN_REVISION_3=
        Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.whatsapp")));

    public static Set<String> packagesToAdd(int previousRevision,
                                            Set<String> installed,
                                            Set<String> currentWhitelist,
                                            Set<String> removed){
        Set<String> out=new LinkedHashSet<>();
        if(previousRevision>=CURRENT_REVISION) return out;
        if(installed==null) return out;
        for(String pkg:AppPolicy.SEED_APPS.keySet()){
            if(previousRevision>=2&&!ADDED_IN_REVISION_3.contains(pkg))
                continue;
            if(previousRevision==1
                    &&!ADDED_IN_REVISION_2.contains(pkg)
                    &&!ADDED_IN_REVISION_3.contains(pkg))
                continue;
            if(!installed.contains(pkg)) continue;
            if(currentWhitelist!=null&&currentWhitelist.contains(pkg))
                continue;
            if(removed!=null&&removed.contains(pkg)) continue;
            if(AppPolicy.isHardBlocked(pkg)) continue;
            out.add(pkg);
        }
        return out;
    }
}
