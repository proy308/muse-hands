import com.prashantroy.musehands.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
public class PolicyTest {
    static int passed=0;
    static void check(String name,Object actual,Object expected){
        if(expected==null?actual!=null:!expected.equals(actual))
            throw new AssertionError(name+": expected "+expected+" got "+actual);
        passed++; System.out.println("PASS "+name);
    }
    static Policy.Envelope env(String id,String action){
        Policy.Envelope e=new Policy.Envelope(); e.v=1;e.id=id;e.issuedAt=1000;e.expiresAt=1030;
        e.session="lease-1"; e.id="11111111-1111-4111-8111-111111111111";e.expectedPackage=Policy.SELF_PACKAGE;e.action=action; if(id.length()==1)e.id=e.id.substring(0,35)+id; return e;
    }
    static byte[] hex(String s){byte[] b=new byte[s.length()/2];for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);return b;}
    static void expectReject(String name,String json){
        try{
            Policy.fromParsed(StrictJson.parse(json.getBytes(StandardCharsets.UTF_8)));
            throw new AssertionError(name+": accepted");
        }catch(Exception e){passed++;System.out.println("PASS "+name);}
    }
    public static void main(String[] args){
        // RFC 8032 test vector 1, empty message
        byte[] pub=hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
        byte[] sig=hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b");
        check("rfc8032 signature",Ed25519.verify(pub,new byte[0],sig),true);
        check("wrong key rejected",Ed25519.verify(hex("0000000000000000000000000000000000000000000000000000000000000000"),new byte[0],sig),false);
        byte[] bad=sig.clone(); bad[10]^=1;
        check("tampered signature rejected",Ed25519.verify(pub,new byte[0],bad),false);

        java.util.Set<String> seen=new java.util.HashSet<>();
        Policy.Replay replay=(id,exp,now)->seen.add(id);
        check("valid status",Policy.validate(env("1","status"),1010,"lease-1",1600,true,replay,false),null);
        check("replay rejected",Policy.validate(env("1","status"),1011,"lease-1",1600,true,replay,false),"replay");
        check("bad signature policy",Policy.validate(env("2","status"),1010,"lease-1",1600,false,replay,false),"bad_signature");
        check("expired lease",Policy.validate(env("3","status"),1010,"lease-1",1009,true,replay,false),"lease_expired");
        check("wrong session",Policy.validate(env("4","status"),1010,"other",1600,true,replay,false),"wrong_session");
        check("expired command",Policy.validate(env("5","status"),1031,"lease-1",1600,true,replay,false),"command_expired");
        check("action denied",Policy.validate(env("6","tap"),1010,"lease-1",1600,true,replay,false),"action_denied");
        Policy.Envelope p=env("7","status"); p.expectedPackage="com.whatsapp";
        check("package denied",Policy.validate(p,1010,"lease-1",1600,true,replay,false),"package_denied");
        Policy.Envelope f=env("8","status"); f.issuedAt=2000; f.expiresAt=2030;
        check("future issued",Policy.validate(f,1010,"lease-1",2600,true,replay,false),"issued_in_future");
        // Status reports lock state without waking: succeeds locked.
        check("status while keyguard locked ok",Policy.validate(env("9","status"),1010,"lease-1",1600,true,replay,true),null);
        // v0.4.0 wake command: first-class, self-package only,
        // validated (incl. replay) before any wake, and allowed
        // while keyguard locked because waking is its job; secure
        // lock handling stays in WakeController at dispatch time.
        check("valid wake before wake validation",
            Policy.validateBeforeWake(env("d","wake"),1010,"lease-1",
                1600,true,replay,java.util.Collections.emptySet()),null);
        check("wake replay rejected",
            Policy.validateBeforeWake(env("d","wake"),1011,"lease-1",
                1600,true,replay,java.util.Collections.emptySet()),
            "replay");
        Policy.Envelope wakeWrongPkg=env("e","wake");
        wakeWrongPkg.expectedPackage="com.example.app";
        check("wake non-self package denied",
            Policy.validate(wakeWrongPkg,1010,"lease-1",1600,true,
                replay,false),"package_denied");
        check("wake while keyguard locked ok",
            Policy.validate(env("f","wake"),1010,"lease-1",1600,true,
                replay,true),null);
        try{
            Policy.Envelope w=Policy.fromParsed(StrictJson.parse(
                ("{\"v\":1,\"id\":\"11111111-1111-4111-8111-111111111111\","
                +"\"issued_at\":1000,\"expires_at\":1030,"
                +"\"session\":\"lease-1\",\"expected_package\":"
                +"\"com.prashantroy.musehands\",\"action\":"
                +"{\"type\":\"wake\"}}")
                .getBytes(StandardCharsets.UTF_8)));
            check("wake envelope parses",w.action,"wake");
        }catch(Exception e){
            throw new AssertionError("wake envelope rejected: "+e);
        }
        expectReject("wake extra params rejected",
            "{\"v\":1,\"id\":\"11111111-1111-4111-8111-111111111111\",\"issued_at\":1000,\"expires_at\":1030,\"session\":\"lease-1\",\"expected_package\":\"com.prashantroy.musehands\",\"action\":{\"type\":\"wake\",\"text\":\"x\"}}");
        Policy.Envelope lockedApp=env("c","observe");
        lockedApp.expectedPackage="com.example.app";
        check("app action keyguard locked",Policy.validate(lockedApp,1010,"lease-1",1600,true,replay,true,
              new java.util.HashSet<>(java.util.Arrays.asList("com.example.app"))),"keyguard_locked");
        Policy.Envelope ttl=env("a","status"); ttl.expiresAt=ttl.issuedAt+31;
        check("ttl over 30",Policy.validate(ttl,1010,"lease-1",1600,true,replay,false),"bad_expiry_window");
        try{
            StrictJson.parse("{\"v\":1,\"v\":1}".getBytes(StandardCharsets.UTF_8));
            throw new AssertionError("duplicate key accepted");
        }catch(Exception e){passed++;System.out.println("PASS duplicate key rejected");}
        // Gemini parser negatives.
        Policy.Envelope overflow=env("b","status");
        overflow.issuedAt=Long.MIN_VALUE; overflow.expiresAt=1030;
        check("issuedAt overflow rejected",
              Policy.validate(overflow,1010,"lease-1",1600,true,replay,false),"bad_expiry_window");
        expectReject("float v rejected",
            "{\"v\":1.5,\"id\":\"11111111-1111-4111-8111-111111111111\",\"issued_at\":1000,\"expires_at\":1030,\"session\":\"lease-1\",\"expected_package\":\"com.prashantroy.musehands\",\"action\":{\"type\":\"status\"}}");
        expectReject("float issued_at rejected",
            "{\"v\":1,\"id\":\"11111111-1111-4111-8111-111111111111\",\"issued_at\":1000.9,\"expires_at\":1030,\"session\":\"lease-1\",\"expected_package\":\"com.prashantroy.musehands\",\"action\":{\"type\":\"status\"}}");
        expectReject("exponent issued_at rejected",
            "{\"v\":1,\"id\":\"11111111-1111-4111-8111-111111111111\",\"issued_at\":1e999,\"expires_at\":1030,\"session\":\"lease-1\",\"expected_package\":\"com.prashantroy.musehands\",\"action\":{\"type\":\"status\"}}");
        StringBuilder deep=new StringBuilder();
        for(int i=0;i<2000;i++)deep.append('[');
        try{
            StrictJson.parse(deep.toString().getBytes(StandardCharsets.UTF_8));
            throw new AssertionError("deep nesting accepted");
        }catch(Exception e){passed++;System.out.println("PASS deep nesting rejected");}
        try{
            StrictJson.parse(new byte[]{(byte)0x7b,(byte)0x22,(byte)0x61,(byte)0x22,(byte)0x3a,(byte)0x22,(byte)0xff,(byte)0x22,(byte)0x7d});
            throw new AssertionError("invalid UTF-8 accepted");
        }catch(Exception e){passed++;System.out.println("PASS invalid UTF-8 rejected");}
        try{
            StrictJson.parse("{\"a\":\"\\u+001\"}".getBytes(StandardCharsets.UTF_8));
            throw new AssertionError("bad unicode escape accepted");
        }catch(Exception e){passed++;System.out.println("PASS bad unicode escape rejected");}
        System.out.println(passed+" Java tests passed");
    }
}
