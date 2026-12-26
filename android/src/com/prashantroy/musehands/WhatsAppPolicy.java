package com.prashantroy.musehands;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * WhatsApp-specific guardrails (approved 24 Dec 2026). Official app
 * only, companion mode on the S22. Sends need chat approval (existing
 * consequential gate) and are capped per calendar day; group-admin
 * and bulk actions are blocked outright, approved flag or not, after
 * the 23 Dec 2026 account review triggered by bulk-adding 96 people.
 * Labels/resource IDs are what the phone can see; icon-only controls
 * with no label remain a chat-approval responsibility.
 */
public final class WhatsAppPolicy {
    private WhatsAppPolicy(){}

    public static final String PACKAGE="com.whatsapp";
    public static final int DAILY_SEND_CAP=10;
    public static final String ERROR_GUARDRAIL="whatsapp_guardrail_blocked";
    public static final String ERROR_DAILY_CAP="whatsapp_daily_cap";

    private static final Pattern GROUP_ADMIN=Pattern.compile(
        "\\b(create|new)\\s+(a\\s+)?group\\b"
        +"|\\b(add|invite)\\s+(participants?|members?)\\b"
        +"|\\b(remove|dismiss)\\s+(participants?|members?|admin)\\b"
        +"|\\bmake\\s+(group\\s+)?admin\\b"
        +"|\\b(create|new)\\s+broadcast\\b"
        +"|\\bbroadcast\\s+list\\b"
        +"|\\binvite\\s+(via|by|with)\\s+link\\b"
        +"|\\b(copy|share|reset|revoke)\\s+(invite\\s+)?link\\b",
        Pattern.CASE_INSENSITIVE);

    public static boolean isWhatsApp(String pkg){
        return PACKAGE.equals(pkg);
    }

    /** Normalise resource IDs: com.whatsapp:id/menuitem_new_group
     *  becomes "menuitem new group" so label patterns match. */
    static String normalize(String label,String viewId){
        StringBuilder b=new StringBuilder();
        if(label!=null) b.append(label);
        if(viewId!=null){
            String spaced=viewId
                .replaceAll("([a-z0-9])([A-Z])","$1 $2")
                .replaceAll("[^A-Za-z0-9]+"," ");
            b.append(' ').append(spaced);
        }
        return b.toString().trim();
    }

    public static boolean isGroupAdminAction(String label,String viewId){
        return GROUP_ADMIN.matcher(normalize(label,viewId)).find();
    }

    /** Send button: label "Send" (alone or leading) or resource id
     *  token send, e.g. com.whatsapp:id/send. "Send message" counts;
     *  a chat titled "Senders" does not. */
    public static boolean isSendAction(String label,String viewId){
        if(label!=null){
            String l=label.trim().toLowerCase(Locale.ROOT);
            if(l.equals("send")||l.startsWith("send ")
                    ||l.startsWith("send\t"))
                return true;
        }
        if(viewId!=null){
            String spaced=viewId
                .replaceAll("([a-z0-9])([A-Z])","$1 $2")
                .toLowerCase(Locale.ROOT);
            for(String token:spaced.split("[^a-z0-9]+"))
                if(token.equals("send")) return true;
        }
        return false;
    }

    /** Pure daily-cap transition: stored date/count vs today. */
    public static int effectiveCount(String storedDate,int storedCount,
                                     String today){
        if(today==null||!today.equals(storedDate)) return 0;
        return Math.max(0,storedCount);
    }

    public static boolean capReached(String storedDate,int storedCount,
                                     String today){
        return effectiveCount(storedDate,storedCount,today)
            >=DAILY_SEND_CAP;
    }

    public static int countAfterSend(String storedDate,int storedCount,
                                     String today){
        return effectiveCount(storedDate,storedCount,today)+1;
    }
}
