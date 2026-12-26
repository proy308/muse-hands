package com.prashantroy.musehands;

import java.util.*;
import java.util.regex.*;

/**
 * Phase 1 text redaction for observed accessibility trees.
 *
 * Deliberately conservative about secrets, deliberately permissive about
 * shopping and booking facts: prices (£12.50), unit prices, UK postcodes
 * on their own (M20 2TH), ASINs (B0C...), aisle numbers, court numbers
 * and times (18:30) must survive. Emails, phone numbers, payment cards
 * (Luhn-checked), labelled account/sort-code/Clubcard numbers, OTP-like
 * codes in a code context, and full postal addresses are redacted.
 */
public final class Redactor {
    private Redactor(){}

    public static final class Result {
        public final String text;
        public final List<String> reasons;
        Result(String t,List<String> r){text=t;reasons=r;}
        public boolean redacted(){return !reasons.isEmpty();}
    }

    private static final Pattern EMAIL=Pattern.compile(
        "[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");
    // UK and international phone numbers with separators, or bare UK mobile.
    private static final Pattern PHONE=Pattern.compile(
        "(\\+44[\\s\\-]?|0044[\\s\\-]?|0)(7\\d{3}|2\\d|1\\d{2,3})[\\s\\-]?\\d{3,4}[\\s\\-]?\\d{3,4}\\b"
        +"|\\+\\d{1,3}[\\s\\-]\\d{2,4}[\\s\\-]\\d{3,4}[\\s\\-]\\d{3,4}\\b");
    // 13-19 digit card candidates, grouped or bare; Luhn decides.
    private static final Pattern CARD_CANDIDATE=Pattern.compile(
        "\\b(?:\\d[ \\-]?){12,18}\\d\\b");
    private static final Pattern SORT_CODE=Pattern.compile(
        "(?i)(sort\\s*code[^0-9]{0,12})(\\d{2}[\\s\\-]\\d{2}[\\s\\-]\\d{2})");
    private static final Pattern LABELLED_NUMBER=Pattern.compile(
        "(?i)(account\\s*(?:number|no\\.?)?|clubcard\\s*(?:number|no\\.?)?|membership\\s*(?:number|no\\.?)?|member\\s*(?:number|no\\.?|id))"
        +"([^0-9]{0,12})(\\d[\\d\\s\\-]{5,}\\d)");
    // OTP: a 4-8 digit code only when a code word is nearby.
    private static final Pattern OTP_CONTEXT=Pattern.compile(
        "(?i)\\b(otp|one[\\s\\-]?time\\s*(?:code|passcode|password)|verification\\s*code|security\\s*code|passcode|auth(?:entication)?\\s*code)\\b([^0-9]{0,24})(\\d{4,8})\\b");
    private static final Pattern OTP_CONTEXT_AFTER=Pattern.compile(
        "\\b(\\d{4,8})\\b([^0-9]{0,24})\\b(otp|one[\\s\\-]?time\\s*(?:code|passcode|password)|verification\\s*code|security\\s*code|passcode)\\b",
        Pattern.CASE_INSENSITIVE);
    // Full postal address: house number + street suffix, optionally with
    // town/postcode following. A postcode alone is not redacted.
    private static final Pattern ADDRESS=Pattern.compile(
        "\\b\\d{1,4}[A-Za-z]?\\s+(?:[A-Z][A-Za-z'\\-]+\\s+){0,3}"
        +"(?:Road|Street|Avenue|Lane|Drive|Close|Court|Place|Square|Terrace|Gardens|Way|Hill|Row|Walk|Crescent|Boulevard)\\b"
        +"(?:\\s*,\\s*[A-Z][A-Za-z'\\-]+(?:\\s+[A-Z][A-Za-z'\\-]+){0,2})?"
        +"(?:\\s*,?\\s*[A-Z]{1,2}\\d[A-Z\\d]?\\s*\\d[A-Z]{2})?",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern DELIVER_TO=Pattern.compile(
        "(?i)\\b(deliver(?:y)?\\s+to|ship\\s+to|billing\\s+address|home\\s+address)\\b\\s*[:\\-]?\\s*[^\\n]{4,}");

    public static Result redact(String input,boolean passwordField){
        if(input==null) return new Result("",Collections.emptyList());
        if(passwordField){
            if(input.isEmpty()) return new Result("",Collections.emptyList());
            return new Result("[REDACTED password]",
                new ArrayList<>(Arrays.asList("password")));
        }
        String s=input;
        List<String> reasons=new ArrayList<>();

        s=replace(s,EMAIL,"[REDACTED email]","email",reasons);
        s=replaceGroup(s,OTP_CONTEXT,3,"[REDACTED code]","otp",reasons);
        s=replaceGroup(s,OTP_CONTEXT_AFTER,1,"[REDACTED code]","otp",reasons);
        s=replaceGroup(s,SORT_CODE,2,"[REDACTED sort code]","sort_code",reasons);
        s=replaceGroup(s,LABELLED_NUMBER,3,"[REDACTED number]","labelled_number",reasons);
        s=redactCards(s,reasons);
        s=replace(s,PHONE,"[REDACTED phone]","phone",reasons);
        s=replace(s,DELIVER_TO,"[REDACTED address]","address",reasons);
        s=replace(s,ADDRESS,"[REDACTED address]","address",reasons);
        return new Result(s,reasons);
    }

    private static String replace(String s,Pattern p,String replacement,
                                  String reason,List<String> reasons){
        Matcher m=p.matcher(s);
        if(!m.find()) return s;
        reasons.add(reason);
        return m.replaceAll(Matcher.quoteReplacement(replacement));
    }

    private static String replaceGroup(String s,Pattern p,int group,
                                       String replacement,String reason,
                                       List<String> reasons){
        Matcher m=p.matcher(s);
        StringBuffer out=new StringBuffer();
        boolean hit=false;
        while(m.find()){
            hit=true;
            String whole=m.group();
            int start=m.start(group)-m.start();
            int end=m.end(group)-m.start();
            String rebuilt=whole.substring(0,start)+replacement+whole.substring(end);
            m.appendReplacement(out,Matcher.quoteReplacement(rebuilt));
        }
        m.appendTail(out);
        if(hit) reasons.add(reason);
        return out.toString();
    }

    private static String redactCards(String s,List<String> reasons){
        Matcher m=CARD_CANDIDATE.matcher(s);
        StringBuffer out=new StringBuffer();
        boolean hit=false;
        while(m.find()){
            String digits=m.group().replaceAll("[^0-9]","");
            if(digits.length()>=13&&digits.length()<=19&&luhn(digits)){
                hit=true;
                m.appendReplacement(out,Matcher.quoteReplacement("[REDACTED card]"));
            }else{
                m.appendReplacement(out,Matcher.quoteReplacement(m.group()));
            }
        }
        m.appendTail(out);
        if(hit) reasons.add("card");
        return out.toString();
    }

    static boolean luhn(String digits){
        int sum=0; boolean alt=false;
        for(int i=digits.length()-1;i>=0;i--){
            int d=digits.charAt(i)-'0';
            if(alt){ d*=2; if(d>9) d-=9; }
            sum+=d; alt=!alt;
        }
        return sum%10==0;
    }
}
