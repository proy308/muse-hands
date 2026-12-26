package com.prashantroy.musehands;
import java.util.*;
import java.util.regex.Pattern;
public final class Policy {
    public static final String SELF_PACKAGE="com.prashantroy.musehands";
    public static final Set<String> ALLOWED_ACTIONS=new HashSet<>(Arrays.asList(
        "status","observe_self","wake","observe","open_app","tap_element",
        "long_press_element","set_text","ime_action","scroll","swipe",
        "back","home","wait_for_text","screenshot","tap_at",
        "long_press_at","type_text"));
    /** Actions that act on a whitelisted foreground app. */
    public static final Set<String> APP_ACTIONS=new HashSet<>(Arrays.asList(
        "observe","open_app","tap_element","long_press_element","set_text",
        "ime_action","scroll","swipe","back","home","wait_for_text",
        "screenshot","tap_at","long_press_at","type_text"));
    private static final Pattern UUID_RE=Pattern.compile(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern ELEMENT_RE=Pattern.compile("^e[1-9][0-9]{0,5}$");
    private static final Pattern PACKAGE_RE=Pattern.compile(
        "^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$");
    public interface Replay { boolean checkAndAdd(String id,long expiresAt,long now); }
    public static final class Envelope {
        public int v; public String id,session,expectedPackage,action;
        public long issuedAt,expiresAt;
        public int offset=0,limit=TreePruner.DEFAULT_LIMIT;
        public String snapshotId="",element="",text="",direction="";
        public boolean approved=false;
        public int x1=-1,y1=-1,x2=-1,y2=-1,durationMs=300,timeoutMs=5000;
        public int x=-1,y=-1;
        public String label="",coordinateSpace="normalized";
        public boolean consequential=false;
    }
    private static long reqLong(Map<?,?> am,String key,long min,long max)
            throws Exception{
        if(!(am.get(key) instanceof Long)) throw new Exception("bad "+key);
        long v=(Long)am.get(key);
        if(v<min||v>max) throw new Exception("bad "+key);
        return v;
    }
    private static String reqString(Map<?,?> am,String key,int maxLen)
            throws Exception{
        if(!(am.get(key) instanceof String)) throw new Exception("bad "+key);
        String v=(String)am.get(key);
        if(v.length()>maxLen) throw new Exception("bad "+key);
        return v;
    }
    public static Envelope fromParsed(Object parsed) throws Exception{
        if(!(parsed instanceof Map)) throw new Exception("not object");
        Map<?,?> m=(Map<?,?>)parsed;
        Set<String> allowed=new HashSet<>(Arrays.asList(
            "v","id","issued_at","expires_at","session","expected_package","action"));
        for(Object k:m.keySet()) if(!allowed.contains(k))
            throw new Exception("unknown field "+k);
        if(m.size()!=allowed.size()) throw new Exception("missing field");
        Envelope e=new Envelope();
        if(!(m.get("v") instanceof Long)) throw new Exception("bad v");
        long v=(Long)m.get("v");
        if(v!=(int)v) throw new Exception("bad v");
        e.v=(int)v;
        if(!(m.get("id") instanceof String)||!(m.get("session") instanceof String)
                ||!(m.get("expected_package") instanceof String))
            throw new Exception("bad string field");
        e.id=(String)m.get("id"); e.session=(String)m.get("session");
        e.expectedPackage=(String)m.get("expected_package");
        if(!PACKAGE_RE.matcher(e.expectedPackage).matches())
            throw new Exception("bad expected_package");
        if(!(m.get("issued_at") instanceof Long)
                ||!(m.get("expires_at") instanceof Long))
            throw new Exception("bad timestamp");
        e.issuedAt=(Long)m.get("issued_at");
        e.expiresAt=(Long)m.get("expires_at");
        Object a=m.get("action"); if(!(a instanceof Map))
            throw new Exception("bad action");
        Map<?,?> am=(Map<?,?>)a;
        Set<String> actionKeys=new HashSet<>(Arrays.asList(
            "type","offset","limit","snapshot_id","element","text",
            "direction","approved","x1","y1","x2","y2","duration_ms",
            "timeout_ms","x","y","label","consequential",
            "coordinate_space"));
        for(Object k:am.keySet()) if(!actionKeys.contains(k))
            throw new Exception("unknown action field "+k);
        if(!(am.get("type") instanceof String))
            throw new Exception("bad action type");
        e.action=(String)am.get("type");
        if(am.containsKey("approved")){
            if(!(am.get("approved") instanceof Boolean))
                throw new Exception("bad approved");
            e.approved=(Boolean)am.get("approved");
        }
        if(am.containsKey("snapshot_id")){
            e.snapshotId=reqString(am,"snapshot_id",64);
            if(!e.snapshotId.isEmpty()&&!UUID_RE.matcher(e.snapshotId).matches())
                throw new Exception("bad snapshot_id");
        }
        if(am.containsKey("element")){
            e.element=reqString(am,"element",16);
            if(!ELEMENT_RE.matcher(e.element).matches())
                throw new Exception("bad element");
        }
        switch(e.action){
            case "status": case "observe_self": case "wake":
            case "open_app":
            case "back": case "home":
                if(am.size()>(am.containsKey("approved")?2:1))
                    throw new Exception("unexpected action params");
                break;
            case "observe":
                if(am.containsKey("offset"))
                    e.offset=(int)reqLong(am,"offset",0,TreePruner.MAX_OFFSET);
                if(am.containsKey("limit"))
                    e.limit=(int)reqLong(am,"limit",1,TreePruner.MAX_LIMIT);
                break;
            case "tap_element": case "long_press_element": case "ime_action":
                if(e.element.isEmpty()||e.snapshotId.isEmpty())
                    throw new Exception("element and snapshot_id required");
                break;
            case "set_text":
                if(e.element.isEmpty()||e.snapshotId.isEmpty())
                    throw new Exception("element and snapshot_id required");
                e.text=reqString(am,"text",500);
                break;
            case "scroll":
                if(e.snapshotId.isEmpty())
                    throw new Exception("snapshot_id required");
                e.direction=reqString(am,"direction",16);
                if(!Arrays.asList("forward","backward","up","down","left","right")
                        .contains(e.direction))
                    throw new Exception("bad direction");
                break;
            case "swipe":
                if(e.snapshotId.isEmpty())
                    throw new Exception("snapshot_id required");
                e.x1=(int)reqLong(am,"x1",0,1000);
                e.y1=(int)reqLong(am,"y1",0,1000);
                e.x2=(int)reqLong(am,"x2",0,1000);
                e.y2=(int)reqLong(am,"y2",0,1000);
                if(am.containsKey("duration_ms"))
                    e.durationMs=(int)reqLong(am,"duration_ms",100,1000);
                break;
            case "wait_for_text":
                e.text=reqString(am,"text",200);
                if(e.text.isEmpty()) throw new Exception("bad text");
                if(am.containsKey("timeout_ms"))
                    e.timeoutMs=(int)reqLong(am,"timeout_ms",100,10000);
                break;
            case "screenshot":
                if(am.size()>(am.containsKey("approved")?2:1))
                    throw new Exception("unexpected action params");
                break;
            case "tap_at": case "long_press_at": {
                if(e.snapshotId.isEmpty())
                    throw new Exception("snapshot_id required");
                if(am.containsKey("coordinate_space")){
                    e.coordinateSpace=reqString(am,"coordinate_space",16);
                    if(!e.coordinateSpace.equals("normalized")
                            &&!e.coordinateSpace.equals("pixel"))
                        throw new Exception("bad coordinate_space");
                }
                int maxCoord=e.coordinateSpace.equals("pixel")?10000:1000;
                e.x=(int)reqLong(am,"x",0,maxCoord);
                e.y=(int)reqLong(am,"y",0,maxCoord);
                // Non-empty label is mandatory: it is the caller's
                // signed description of what is at the coordinates
                // and drives the consequential approval gate.
                e.label=reqString(am,"label",120);
                if(e.label.trim().isEmpty())
                    throw new Exception("label required");
                if(am.containsKey("consequential")){
                    if(!(am.get("consequential") instanceof Boolean))
                        throw new Exception("bad consequential");
                    e.consequential=(Boolean)am.get("consequential");
                }
                if(am.containsKey("duration_ms"))
                    e.durationMs=(int)reqLong(am,"duration_ms",50,2000);
                else
                    e.durationMs="long_press_at".equals(e.action)
                        ?Phase2Policy.LONG_PRESS_DEFAULT_MS
                        :Phase2Policy.TAP_DURATION_MS;
                break;
            }
            case "type_text":
                e.text=reqString(am,"text",500);
                if(e.text.isEmpty()) throw new Exception("bad text");
                break;
            default:
                break; // unknown action denied in validate
        }
        return e;
    }
    public static String validate(Envelope e,long now,String leaseId,
            long leaseExpiresAt,boolean signatureValid,Replay replay,
            boolean keyguardLocked){
        return validate(e,now,leaseId,leaseExpiresAt,signatureValid,replay,
            keyguardLocked,Collections.emptySet());
    }
    /**
     * Full validation including replay, without keyguard rejection.
     * LeaseService runs this before waking the phone, so replayed or
     * denied commands never wake/unlock it. After wake it rechecks
     * generation/accepting/keyguard itself (replay is already spent).
     */
    public static String validateBeforeWake(Envelope e,long now,
            String leaseId,long leaseExpiresAt,boolean signatureValid,
            Replay replay,Set<String> whitelist){
        return validateInternal(e,now,leaseId,leaseExpiresAt,
            signatureValid,replay,false,false,whitelist);
    }
    public static String validate(Envelope e,long now,String leaseId,
            long leaseExpiresAt,boolean signatureValid,Replay replay,
            boolean keyguardLocked,Set<String> whitelist){
        return validateInternal(e,now,leaseId,leaseExpiresAt,
            signatureValid,replay,keyguardLocked,true,whitelist);
    }
    private static String validateInternal(Envelope e,long now,
            String leaseId,long leaseExpiresAt,boolean signatureValid,
            Replay replay,boolean keyguardLocked,
            boolean enforceKeyguard,Set<String> whitelist){
        if(e==null||e.v!=1||e.id==null||!UUID_RE.matcher(e.id).matches())
            return "bad_envelope";
        if(!signatureValid) return "bad_signature";
        if(leaseId==null||leaseId.isEmpty()||leaseExpiresAt<=now)
            return "lease_expired";
        if(!leaseId.equals(e.session)) return "wrong_session";
        if(e.issuedAt<=0) return "bad_expiry_window";
        if(e.issuedAt>now+5) return "issued_in_future";
        if(e.expiresAt<=now) return "command_expired";
        if(e.expiresAt<=e.issuedAt||e.expiresAt-e.issuedAt>30)
            return "bad_expiry_window";
        if(!ALLOWED_ACTIONS.contains(e.action)) return "action_denied";
        if(("tap_at".equals(e.action)||"long_press_at".equals(e.action))
                &&(e.label==null||e.label.trim().isEmpty()))
            return "label_required";
        if(("tap_at".equals(e.action)||"long_press_at".equals(e.action))
                &&Phase2Policy.requiresApproval(e.label,e.consequential)
                &&!e.approved)
            return "approval_required";
        if(APP_ACTIONS.contains(e.action)){
            // Self is never controllable: status/observe_self only.
            // Otherwise a signed command could drive MainActivity to
            // whitelist apps or replace the pairing key.
            if(SELF_PACKAGE.equals(e.expectedPackage))
                return "package_denied";
            if(AppPolicy.isHardBlocked(e.expectedPackage))
                return "package_blocked";
            if(!AppPolicy.isWhitelisted(e.expectedPackage,whitelist))
                return "package_not_whitelisted";
            // WhatsApp group-admin/bulk actions blocked outright,
            // approved flag or not (coordinate label is the signed
            // description of the target).
            if(WhatsAppPolicy.isWhatsApp(e.expectedPackage)
                    &&("tap_at".equals(e.action)
                        ||"long_press_at".equals(e.action))
                    &&WhatsAppPolicy.isGroupAdminAction(e.label,""))
                return WhatsAppPolicy.ERROR_GUARDRAIL;
            // Keyguard rejection applies to app actions only, and
            // only when enforced (post-wake). Status/observe_self
            // report lock state without waking and must succeed
            // while locked.
            if(enforceKeyguard&&keyguardLocked)
                return "keyguard_locked";
        }else if(!SELF_PACKAGE.equals(e.expectedPackage)){
            return "package_denied";
        }
        if(!replay.checkAndAdd(e.id,e.expiresAt,now)) return "replay";
        return null;
    }
}
