package com.prashantroy.musehands;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Phone-side defence in depth: labels or resource IDs that look like a
 * consequential action require the signed approval flag, which Muse
 * sets only after Prashant approves in chat. Verb lists are bypassable
 * (icons, "Continue"), so this complements, never replaces, chat approval.
 * False positives (Save, Order, Share, Proceed) fail safe: they need
 * --approved, they are not banned outright.
 */
public final class Consequential {
    private Consequential(){}

    private static final Pattern VERB=Pattern.compile(
        "\\b(buy|pay|book|booking|cancel|delete|send|submit|checkout|"
        +"purchase|reserve|remove|unsubscribe|transfer|place\\s+order|"
        +"confirm|order|subscribe|clip|redeem|proceed|accept|agree|"
        +"authorise|authorize|donate|post|reply|save|share|upload|"
        +"follow|unfollow|block|report|pay\\s+now|book\\s+now|"
        +"buy\\s+now|add\\s+to\\s+(?:basket|cart))\\b",
        Pattern.CASE_INSENSITIVE);
    /**
     * Resource-ID tokens, matched per token (split on separators and
     * camelCase), so id/postcode_input is not "post" and
     * id/cartoon is not "cart", while id/add_to_basket,
     * id/confirmBooking and id/btnShare all match.
     */
    private static final Set<String> RESOURCE_TOKENS=new HashSet<>();
    static {
        String[] tokens={
            "buy","pay","book","booking","cancel","delete","send",
            "submit","checkout","purchase","reserve","confirm","order",
            "subscribe","clip","redeem","proceed","accept","agree",
            "authorise","authorize","donate","post","reply","save",
            "share","upload","follow","unfollow","block","report",
            "basket","cart","transfer","unsubscribe","remove"
        };
        for(String t:tokens) RESOURCE_TOKENS.add(t);
    }
    private static final Pattern SECRET_FIELD=Pattern.compile(
        "\\b(password|passphrase|passcode|pin|otp|totp|2fa|mfa|"
        +"one[\\s\\-]?time|verification\\s*code|security\\s*code|"
        +"cvv|cvc|cv2|card\\s*number|iban|sort\\s*code|"
        +"account\\s*number|expiry|secret)\\b",
        Pattern.CASE_INSENSITIVE);

    /**
     * Narrow service-name exemption (Northern, 24 Dec 2026):
     * "40 Minute Squash Court Booking" is selecting a service, not
     * booking anything. A label containing "court booking" or
     * ending in "booking" is exempt only when no other consequential
     * verb is present, so "Confirm booking", "Cancel booking" and
     * "Pay for booking" still gate. Resource tokens book/booking
     * alone are likewise ignored under an exempt label; any other
     * consequential token still gates.
     */
    static boolean isBookingServiceLabel(String label){
        if(label==null) return false;
        String l=label.trim().toLowerCase(Locale.ROOT);
        if(!(l.contains("court booking")||l.endsWith("booking")))
            return false;
        java.util.regex.Matcher m=VERB.matcher(label);
        while(m.find()){
            String hit=m.group().toLowerCase(Locale.ROOT);
            if(!hit.equals("booking")&&!hit.equals("book"))
                return false;
        }
        return true;
    }

    public static boolean isConsequential(String label,String viewId){
        boolean serviceLabel=isBookingServiceLabel(label);
        if(label!=null&&!serviceLabel
                &&VERB.matcher(label).find()) return true;
        if(viewId!=null){
            for(String token:tokens(viewId)){
                if(!RESOURCE_TOKENS.contains(token)) continue;
                if(serviceLabel&&(token.equals("book")
                        ||token.equals("booking"))) continue;
                return true;
            }
        }
        return false;
    }

    public static boolean isSecretField(String label,String hint,String viewId){
        return matchesSecret(label)||matchesSecret(hint)
            ||matchesSecret(viewId);
    }

    private static boolean matchesSecret(String value){
        if(value==null) return false;
        // Normalise camelCase and separators so sortCode,
        // account_number and card-number all match.
        String spaced=value.replaceAll("([a-z0-9])([A-Z])","$1 $2")
            .replace('_',' ').replace('/',' ').replace('-',' ');
        return SECRET_FIELD.matcher(spaced).find()
            ||SECRET_FIELD.matcher(value).find();
    }

    private static Set<String> tokens(String viewId){
        String spaced=viewId.replaceAll("([a-z0-9])([A-Z])","$1 $2")
            .toLowerCase(Locale.ROOT);
        Set<String> out=new HashSet<>();
        for(String t:spaced.split("[^a-z0-9]+"))
            if(!t.isEmpty()) out.add(t);
        return out;
    }
}
