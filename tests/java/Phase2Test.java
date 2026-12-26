import com.prashantroy.musehands.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class Phase2Test {
    static int passed=0;
    static void check(String name,Object actual,Object expected){
        if(expected==null?actual!=null:!expected.equals(actual))
            throw new AssertionError(name+": expected "+expected
                +" got "+actual);
        passed++; System.out.println("PASS "+name);
    }
    static void checkTrue(String name,boolean v){
        if(!v) throw new AssertionError(name+": expected true");
        passed++; System.out.println("PASS "+name);
    }
    static Policy.Envelope parsed(String actionJson,String pkg)
            throws Exception{
        String json="{\"v\":1,\"id\":\"22222222-2222-4222-8222-222222222222\","
            +"\"issued_at\":1000,\"expires_at\":1030,\"session\":\"lease-1\","
            +"\"expected_package\":\""+pkg+"\",\"action\":"+actionJson+"}";
        return Policy.fromParsed(StrictJson.parse(
            json.getBytes(StandardCharsets.UTF_8)));
    }
    public static void main(String[] args) throws Exception{
        Set<String> wl=new HashSet<>(Arrays.asList(
            "com.tesco.grocery.view","com.example.app"));
        Policy.Replay replay=(id,exp,now)->true;

        // Screenshot scaling and response cap.
        check("scale 1440 wide",
            Arrays.toString(Phase2Policy.scaledDimensions(1440,3120,1080)),
            "[1080, 2340]");
        check("no upscale 1080",
            Arrays.toString(Phase2Policy.scaledDimensions(1080,2340,1080)),
            "[1080, 2340]");
        check("scale invalid",
            Arrays.toString(Phase2Policy.scaledDimensions(0,100,1080)),
            "[0, 0]");
        checkTrue("base64 cap fits",
            Phase2Policy.screenshotResponseFits(
                Phase2Policy.SCREENSHOT_MAX_BASE64));
        checkTrue("base64 cap rejects over",
            !Phase2Policy.screenshotResponseFits(
                Phase2Policy.SCREENSHOT_MAX_BASE64+1));

        // Coordinate mapping.
        check("normalized centre",
            Arrays.toString(Phase2Policy.normalizedToPixel(
                500,500,1080,2340)),"[540, 1170]");
        check("normalized origin",
            Arrays.toString(Phase2Policy.normalizedToPixel(
                0,0,1080,2340)),"[0, 0]");
        check("normalized corner",
            Arrays.toString(Phase2Policy.normalizedToPixel(
                1000,1000,1080,2340)),"[1079, 2339]");
        check("normalized out of range",
            Phase2Policy.normalizedToPixel(1001,0,1080,2340),null);
        checkTrue("pixel in bounds",
            Phase2Policy.pixelInBounds(1079,2339,1080,2340));
        checkTrue("pixel out of bounds",
            !Phase2Policy.pixelInBounds(1080,0,1080,2340));

        // Screenshot snapshot freshness (30s).
        checkTrue("shot fresh",
            Phase2Policy.screenshotSnapshotFresh(100000,129000));
        checkTrue("shot stale",
            !Phase2Policy.screenshotSnapshotFresh(100000,131000));

        // Approval requirement for coordinate actions.
        checkTrue("consequential flag needs approval",
            Phase2Policy.requiresApproval("Search",true));
        checkTrue("buy label needs approval",
            Phase2Policy.requiresApproval("Buy now",false));
        checkTrue("checkout label needs approval",
            Phase2Policy.requiresApproval("Checkout",false));
        checkTrue("in-store label no approval",
            !Phase2Policy.requiresApproval("In-store tab",false));
        checkTrue("search label no approval",
            !Phase2Policy.requiresApproval("Search",false));

        // Policy parsing/validation: screenshot, tap_at, type_text.
        Policy.Envelope shot=parsed("{\"type\":\"screenshot\"}",
            "com.tesco.grocery.view");
        check("screenshot whitelisted",
            Policy.validate(shot,1010,"lease-1",1600,true,replay,
                false,wl),null);
        check("screenshot unlisted denied",
            Policy.validate(parsed("{\"type\":\"screenshot\"}",
                "com.other.app"),1010,"lease-1",1600,true,replay,
                false,wl),"package_not_whitelisted");
        check("screenshot whatsapp whitelisted v0.3.5",
            Policy.validate(parsed("{\"type\":\"screenshot\"}",
                "com.whatsapp"),1010,"lease-1",1600,true,replay,false,
                new HashSet<>(Arrays.asList("com.whatsapp"))),
            null);
        Policy.Envelope tapAt=parsed(
            "{\"type\":\"tap_at\",\"snapshot_id\":"
            +"\"11111111-1111-4111-8111-111111111111\",\"x\":320,"
            +"\"y\":45,\"label\":\"In-store tab\"}",
            "com.tesco.grocery.view");
        check("tap_at parsed x",tapAt.x,320);
        check("tap_at default duration 120",tapAt.durationMs,
            Phase2Policy.TAP_DURATION_MS);
        check("tap_at harmless ok",
            Policy.validate(tapAt,1010,"lease-1",1600,true,replay,
                false,wl),null);
        Policy.Envelope buyAt=parsed(
            "{\"type\":\"tap_at\",\"snapshot_id\":"
            +"\"11111111-1111-4111-8111-111111111111\",\"x\":500,"
            +"\"y\":900,\"label\":\"Checkout\",\"consequential\":true}",
            "com.tesco.grocery.view");
        check("tap_at consequential needs approval",
            Policy.validate(buyAt,1010,"lease-1",1600,true,replay,
                false,wl),"approval_required");
        Policy.Envelope buyApproved=parsed(
            "{\"type\":\"tap_at\",\"snapshot_id\":"
            +"\"11111111-1111-4111-8111-111111111111\",\"x\":500,"
            +"\"y\":900,\"label\":\"Checkout\",\"consequential\":true,"
            +"\"approved\":true}","com.tesco.grocery.view");
        check("tap_at consequential approved ok",
            Policy.validate(buyApproved,1010,"lease-1",1600,true,replay,
                false,wl),null);
        Policy.Envelope longAt=parsed(
            "{\"type\":\"long_press_at\",\"snapshot_id\":"
            +"\"11111111-1111-4111-8111-111111111111\",\"x\":10,"
            +"\"y\":10,\"coordinate_space\":\"pixel\",\"label\":\"product card\"}",
            "com.example.app");
        check("long_press_at default duration",longAt.durationMs,
            Phase2Policy.LONG_PRESS_DEFAULT_MS);
        Policy.Envelope typeText=parsed(
            "{\"type\":\"type_text\",\"text\":\"oats\"}",
            "com.tesco.grocery.view");
        check("type_text parsed",typeText.text,"oats");
        String[] bad={
            "{\"type\":\"tap_at\",\"x\":1,\"y\":1}",
            "{\"type\":\"tap_at\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\","
                +"\"x\":1001,\"y\":1}",
            "{\"type\":\"tap_at\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\","
                +"\"x\":1,\"y\":1,\"coordinate_space\":\"percent\"}",
            "{\"type\":\"screenshot\",\"x\":1}",
            "{\"type\":\"type_text\"}",
            "{\"type\":\"type_text\",\"text\":\"\"}",
            "{\"type\":\"tap_at\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\",\"x\":1,\"y\":1}",
            "{\"type\":\"long_press_at\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\",\"x\":1,\"y\":1,\"label\":\"  \"}"
        };
        for(int i=0;i<bad.length;i++){
            try{
                parsed(bad[i],"com.example.app");
                throw new AssertionError("bad phase2 action accepted "+i);
            }catch(Exception ex){ passed++;
                System.out.println("PASS bad phase2 action rejected "+i); }
        }

        // Locked screen: blanket rejection only when still locked
        // after wake/dismiss (secure lock path). Unlocked passes.
        check("still locked rejected",
            Policy.validate(parsed("{\"type\":\"screenshot\"}",
                "com.tesco.grocery.view"),1010,"lease-1",1600,true,
                replay,true,wl),"keyguard_locked");

        // Persistent connection logic.
        check("persistent expiry far future",
            ConnectionPolicy.expiresAt(
                ConnectionPolicy.MODE_PERSISTENT,1000),
            ConnectionPolicy.PERSISTENT_EXPIRES);
        check("timed expiry 600s",
            ConnectionPolicy.expiresAt(ConnectionPolicy.MODE_TIMED,1000),
            1600L);
        checkTrue("persistent live indefinitely",
            ConnectionPolicy.isLive(true,
                ConnectionPolicy.MODE_PERSISTENT,0,999999999L));
        checkTrue("persistent disabled not live",
            !ConnectionPolicy.isLive(false,
                ConnectionPolicy.MODE_PERSISTENT,0,1000));
        checkTrue("timed live before expiry",
            ConnectionPolicy.isLive(true,ConnectionPolicy.MODE_TIMED,
                1600,1599));
        checkTrue("timed dead after expiry",
            !ConnectionPolicy.isLive(true,ConnectionPolicy.MODE_TIMED,
                1600,1600));
        checkTrue("boot restart persistent",
            ConnectionPolicy.shouldRestart(true,
                ConnectionPolicy.MODE_PERSISTENT,0,999999999L));
        checkTrue("boot no restart stopped",
            !ConnectionPolicy.shouldRestart(false,
                ConnectionPolicy.MODE_PERSISTENT,0,1000));
        // Persistent validate with far-future expiry passes.
        check("persistent validate ok",
            Policy.validate(parsed("{\"type\":\"screenshot\"}",
                "com.tesco.grocery.view"),1010,"lease-1",
                ConnectionPolicy.PERSISTENT_EXPIRES,true,replay,false,wl),
            null);

        // --- v0.3.3 session churn / version regressions ---
        // Redundant Start Persistent, timed-to-persistent upgrade,
        // boot/update resume: persisted session always reused.
        // Only Stop/revoke clears it, so only then does start mint.
        check("session reused when persisted",
            ConnectionPolicy.chooseSessionId("sess-1","sess-2"),
            "sess-1");
        check("session minted after stop clears it",
            ConnectionPolicy.chooseSessionId("","sess-2"),"sess-2");
        check("session minted fresh install",
            ConnectionPolicy.chooseSessionId(null,"sess-2"),"sess-2");
        check("session minted blank persisted",
            ConnectionPolicy.chooseSessionId("  ","sess-2"),"sess-2");
        checkTrue("reuses persisted session",
            ConnectionPolicy.reusesSession("sess-1"));
        checkTrue("no reuse after stop",
            !ConnectionPolicy.reusesSession(""));
        // Repeated starts are idempotent on identity.
        String sess="sess-1";
        for(int i=0;i<5;i++)
            sess=ConnectionPolicy.chooseSessionId(sess,"sess-new-"+i);
        check("repeated start same session",sess,"sess-1");
        // Boot/update resume decision keeps live persistent session.
        checkTrue("boot resume keeps session decision",
            ConnectionPolicy.shouldRestart(true,
                ConnectionPolicy.MODE_PERSISTENT,0,999999999L)
            &&ConnectionPolicy.reusesSession("sess-1"));
        checkTrue("boot no resume after stop",
            !ConnectionPolicy.shouldRestart(false,
                ConnectionPolicy.MODE_PERSISTENT,0,1000));
        // Start button state: already live is shown and disabled
        // when server running; resume-server when server dead.
        ConnectionPolicy.StartButtonState pb=
            ConnectionPolicy.persistentButton(true,true,true);
        check("persistent button already live label",pb.label,
            "Persistent connection already live");
        checkTrue("persistent button disabled when live",
            !pb.enabled);
        pb=ConnectionPolicy.persistentButton(true,true,false);
        checkTrue("persistent resume label mentions same session",
            pb.label.contains("same session"));
        checkTrue("persistent resume enabled when server dead",
            pb.enabled);
        pb=ConnectionPolicy.persistentButton(true,false,true);
        checkTrue("timed upgrade label mentions same session",
            pb.label.contains("same session")&&pb.enabled);
        pb=ConnectionPolicy.persistentButton(false,false,false);
        check("persistent button inactive label",pb.label,
            "Start persistent connection (unattended)");
        ConnectionPolicy.StartButtonState tb=
            ConnectionPolicy.timedButton(true,true);
        checkTrue("timed disabled while persistent live",!tb.enabled);
        tb=ConnectionPolicy.timedButton(true,false);
        check("timed button already live label",tb.label,
            "Timed lease already live");
        checkTrue("timed button disabled when live",!tb.enabled);
        tb=ConnectionPolicy.timedButton(false,false);
        checkTrue("timed button enabled inactive",tb.enabled);
        // Version from PackageInfo, trimmed, unknown fallback.
        check("version from package info",
            ConnectionPolicy.resolveVersion("0.3.3"),"0.3.3");
        check("version trimmed",
            ConnectionPolicy.resolveVersion(" 0.3.3 "),"0.3.3");
        check("version unknown null",
            ConnectionPolicy.resolveVersion(null),"unknown");
        check("version unknown blank",
            ConnectionPolicy.resolveVersion(" "),"unknown");

        // --- v0.4.0 watchdog + battery exemption presentation ---
        check("watchdog healthy delay",
            WatchdogPolicy.nextDelayMs(0),WatchdogPolicy.BASE_DELAY_MS);
        check("watchdog backoff 1",WatchdogPolicy.nextDelayMs(1),
            60000L);
        check("watchdog backoff 2",WatchdogPolicy.nextDelayMs(2),
            120000L);
        check("watchdog backoff 3",WatchdogPolicy.nextDelayMs(3),
            240000L);
        check("watchdog backoff capped",
            WatchdogPolicy.nextDelayMs(4),WatchdogPolicy.MAX_DELAY_MS);
        check("watchdog backoff capped large",
            WatchdogPolicy.nextDelayMs(50),
            WatchdogPolicy.MAX_DELAY_MS);
        checkTrue("watchdog attempts when down",
            WatchdogPolicy.shouldAttempt(true,true,false));
        checkTrue("watchdog idle when running",
            !WatchdogPolicy.shouldAttempt(true,true,true));
        checkTrue("watchdog idle when stopped",
            !WatchdogPolicy.shouldAttempt(false,true,false));
        checkTrue("watchdog idle when not live",
            !WatchdogPolicy.shouldAttempt(true,false,false));
        check("watchdog failures reset",
            WatchdogPolicy.nextFailures(3,true),0);
        check("watchdog failures increment",
            WatchdogPolicy.nextFailures(3,false),4);
        check("battery label exempt",
            ConnectionPolicy.batteryButtonLabel(true),
            "Battery: unrestricted (exemption held)");
        checkTrue("battery button disabled when exempt",
            !ConnectionPolicy.batteryButtonEnabled(true));
        checkTrue("battery button enabled when not exempt",
            ConnectionPolicy.batteryButtonEnabled(false));
        check("battery state exempt",
            ConnectionPolicy.batteryState(true),"exempt");
        check("battery state not exempt",
            ConnectionPolicy.batteryState(false),"not_exempt");

        // --- v0.4.0 FCM wake channel policy ---
        // A push is a doorbell, not a key: only a bare wake data
        // payload is accepted, command-shaped content is ignored
        // whole, and a push never resurrects a revoked connection.
        Map<String,String> wakeData=new HashMap<>();
        wakeData.put("type","wake");
        checkTrue("push bare wake accepted",
            PushPolicy.isWakeData(wakeData));
        wakeData.put("sent_at","1700000000");
        checkTrue("push wake with sent_at accepted",
            PushPolicy.isWakeData(wakeData));
        wakeData.put("action","open_app");
        checkTrue("push with command content ignored",
            !PushPolicy.isWakeData(wakeData));
        Map<String,String> otherData=new HashMap<>();
        otherData.put("type","command");
        checkTrue("push non-wake type ignored",
            !PushPolicy.isWakeData(otherData));
        checkTrue("push null data ignored",
            !PushPolicy.isWakeData(null));
        checkTrue("push empty data ignored",
            !PushPolicy.isWakeData(new HashMap<>()));
        checkTrue("push reconnects live connection",
            PushPolicy.shouldReconnect(true));
        checkTrue("push never resurrects revoked",
            !PushPolicy.shouldReconnect(false));
        check("push config placeholders inert",
            PushPolicy.configState("PLACEHOLDER_APP_ID",
                "PLACEHOLDER_SENDER_ID","PLACEHOLDER_API_KEY",
                "PLACEHOLDER_PROJECT_ID"),
            PushPolicy.STATE_NOT_CONFIGURED);
        check("push config missing value inert",
            PushPolicy.configState("1:123:android:abc","123",
                "key",null),
            PushPolicy.STATE_NOT_CONFIGURED);
        check("push config zero sender inert",
            PushPolicy.configState("1:123:android:abc",
                "000000000000","key","proj"),
            PushPolicy.STATE_NOT_CONFIGURED);
        check("push config real values configured",
            PushPolicy.configState(
                "1:1234567890:android:abcdef0123456789",
                "1234567890","AIza-real-key","my-project"),
            PushPolicy.STATE_CONFIGURED);

        // --- v0.4.1 draggable Stop pill (OverlayDragPolicy) ---
        // Safety rule: a press is a tap (fires Stop) iff it never
        // moved beyond the touch slop; a drag never fires Stop.
        // No time component: a slow, still press is still a tap.
        checkTrue("pill press no movement is tap",
            OverlayDragPolicy.isTap(0f,0f,24));
        checkTrue("pill press within slop is tap",
            OverlayDragPolicy.isTap(10f,-10f,24));
        checkTrue("pill press exactly at slop is tap",
            OverlayDragPolicy.isTap(24f,0f,24));
        checkTrue("pill press past slop is drag",
            !OverlayDragPolicy.isTap(25f,0f,24));
        checkTrue("pill diagonal past slop is drag",
            OverlayDragPolicy.movedBeyondSlop(20f,20f,24));
        checkTrue("pill diagonal within slop is tap",
            OverlayDragPolicy.isTap(16f,16f,24));
        checkTrue("pill zero slop any move is drag",
            OverlayDragPolicy.movedBeyondSlop(1f,0f,0));
        checkTrue("pill zero slop no move is tap",
            OverlayDragPolicy.isTap(0f,0f,0));
        // Drag math under TOP|END gravity: finger right decreases
        // LayoutParams x, finger down increases y.
        check("pill drag right decreases x",
            OverlayDragPolicy.draggedX(100,30f),70);
        check("pill drag left increases x",
            OverlayDragPolicy.draggedX(100,-30f),130);
        check("pill drag down increases y",
            OverlayDragPolicy.draggedY(120,45f),165);
        check("pill drag up decreases y",
            OverlayDragPolicy.draggedY(120,-45f),75);
        check("pill drag rounds to nearest",
            OverlayDragPolicy.draggedX(100,10.6f),89);
        // Restore clamping: never off-screen, even if the stored
        // position predates a rotation/resolution change.
        check("pill clamp negative x",
            OverlayDragPolicy.clamp(-5,1080,300),0);
        check("pill clamp beyond right",
            OverlayDragPolicy.clamp(2000,1080,300),780);
        check("pill clamp in range unchanged",
            OverlayDragPolicy.clamp(400,1080,300),400);
        check("pill clamp view wider than display",
            OverlayDragPolicy.clamp(50,200,300),0);
        check("pill max offset",
            OverlayDragPolicy.maxOffset(2400,200),2200);
        check("pill defaults unchanged",
            OverlayDragPolicy.DEFAULT_X+","+OverlayDragPolicy.DEFAULT_Y,
            "24,120");

        // --- v0.3.1 Gemini regressions ---
        // C1: self denied for every app action, even if whitelisted;
        // status/observe_self remain.
        Set<String> wlSelf=new HashSet<>(Arrays.asList(
            Policy.SELF_PACKAGE,"com.example.app"));
        for(String action:Policy.APP_ACTIONS){
            Policy.Envelope selfEnv=new Policy.Envelope();
            selfEnv.v=1; selfEnv.id="33333333-3333-4333-8333-333333333333";
            selfEnv.issuedAt=1000; selfEnv.expiresAt=1030;
            selfEnv.session="lease-1";
            selfEnv.expectedPackage=Policy.SELF_PACKAGE;
            selfEnv.action=action; selfEnv.label="Search";
            check("self denied "+action,
                Policy.validateBeforeWake(selfEnv,1010,"lease-1",1600,
                    true,replay,wlSelf),"package_denied");
        }
        checkTrue("self never whitelisted",
            !AppPolicy.isWhitelisted(Policy.SELF_PACKAGE,wlSelf));
        check("observe_self still ok",
            Policy.validateBeforeWake(parsed(
                "{\"type\":\"observe_self\"}",Policy.SELF_PACKAGE),
                1010,"lease-1",1600,true,replay,wlSelf),null);
        check("status still ok",
            Policy.validateBeforeWake(parsed(
                "{\"type\":\"status\"}",Policy.SELF_PACKAGE),
                1010,"lease-1",1600,true,replay,wlSelf),null);

        // C2: validateBeforeWake includes replay; locked app action
        // only rejected when keyguard enforced post-wake.
        Set<String> seenIds=new HashSet<>();
        Policy.Replay replayOnce=(id,exp,now)->seenIds.add(id);
        Policy.Envelope preWake=parsed("{\"type\":\"screenshot\"}",
            "com.tesco.grocery.view");
        check("pre-wake validate ok",
            Policy.validateBeforeWake(preWake,1010,"lease-1",1600,true,
                replayOnce,wl),null);
        check("pre-wake replay rejected before wake",
            Policy.validateBeforeWake(preWake,1010,"lease-1",1600,true,
                replayOnce,wl),"replay");
        check("status locked ok in validate",
            Policy.validate(parsed("{\"type\":\"status\"}",
                Policy.SELF_PACKAGE),1010,"lease-1",1600,true,replay,
                true,wl),null);

        // M6: label required in validate too, expanded verbs/secrets.
        Policy.Envelope noLabel=parsed(
            "{\"type\":\"tap_at\",\"snapshot_id\":"
            +"\"11111111-1111-4111-8111-111111111111\",\"x\":1,"
            +"\"y\":1,\"label\":\"Search\"}","com.example.app");
        noLabel.label="";
        check("tap_at empty label denied",
            Policy.validateBeforeWake(noLabel,1010,"lease-1",1600,true,
                replay,wl),"label_required");
        String[] verbs={"Post","Reply","Save","Share","Upload",
            "Follow","Unfollow","Block","Report","Confirm","Order",
            "Subscribe","Clip coupon","Redeem","Proceed","Accept",
            "Agree","Authorise","Authorize","Donate"};
        for(String verb:verbs)
            checkTrue("consequential verb "+verb,
                Consequential.isConsequential(verb,""));
        String[] resourceIds={"com.example:id/add_to_basket",
            "com.example:id/shopping_cart","com.example:id/btnShare",
            "com.example:id/confirmBooking",
            "com.example:id/subscribe_btn",
            "com.example:id/post_reply","com.example:id/save_button"};
        for(String rid:resourceIds)
            checkTrue("consequential resource "+rid,
                Consequential.isConsequential("",rid));
        checkTrue("postcode resource not post",
            !Consequential.isConsequential("",
                "com.example:id/postcode_input"));
        checkTrue("cartoon resource not cart",
            !Consequential.isConsequential("",
                "com.example:id/cartoon"));
        String[] secrets={"Passphrase","TOTP code","2FA","MFA",
            "CV2","IBAN","Sort code","Account number","Expiry date",
            "Secret answer"};
        for(String secret:secrets)
            checkTrue("secret field "+secret,
                Consequential.isSecretField(secret,"",""));
        checkTrue("secret sortCode view id",
            Consequential.isSecretField("","","com.example:id/sortCode"));
        checkTrue("secret account_number view id",
            Consequential.isSecretField("","",
                "com.example:id/account_number"));

        // M10: expanded hard blocks; seeds never blocked.
        String[] blockedPkgs={"com.tailscale.ipn",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging","com.google.android.gm",
            "com.microsoft.office.outlook","org.telegram.messenger",
            "org.thoughtcrime.securesms","com.discord",
            "com.samsung.android.lool","com.chase.sig.android",
            "uk.co.firstdirect.bankingonthego","uk.co.tsb.mobilebank",
            "com.virginmoney.mobilebanking","com.paypal.android.p2pmobile",
            "com.klarna.android","com.americanexpress.amex",
            "com.imaginecurve.curve","com.avuscapital.trading212",
            "com.vanguard.invest"};
        for(String pkg:blockedPkgs)
            checkTrue("hard blocked "+pkg,AppPolicy.isHardBlocked(pkg));
        for(String pkg:AppPolicy.SEED_APPS.keySet())
            checkTrue("seed not hard blocked "+pkg,
                !AppPolicy.isHardBlocked(pkg));
        checkTrue("example app not hard blocked",
            !AppPolicy.isHardBlocked("com.example.app"));

        // M5: strict tailnet dotted quad.
        checkTrue("tailnet valid low",
            ConnectionPolicy.isTailnetAddress("100.64.0.1"));
        checkTrue("tailnet valid high",
            ConnectionPolicy.isTailnetAddress("100.127.255.255"));
        String[] badTailnet={"100.63.0.1","100.128.0.1",
            "100.64.999.1","100.64.foo.1","100.64.1","100.64.0.1.5",
            "+100.64.0.1","100.064.0.1"," 100.64.0.1","100.64.0.-1",
            "","100..0.1"};
        for(String ip:badTailnet)
            checkTrue("tailnet invalid "+ip,
                !ConnectionPolicy.isTailnetAddress(ip));
        checkTrue("tailnet null invalid",
            !ConnectionPolicy.isTailnetAddress(null));

        // M4: orientation/aspect stale detection.
        checkTrue("orientation portrait match",
            Phase2Policy.orientationMatches(1080,2340,1080,2340));
        checkTrue("orientation rotated stale",
            !Phase2Policy.orientationMatches(1080,2340,2340,1080));
        checkTrue("orientation aspect stale",
            !Phase2Policy.orientationMatches(1080,2340,1080,1800));


        // App manager filter/sort/block reasons.
        List<Phase2Policy.AppEntry> apps=Arrays.asList(
            new Phase2Policy.AppEntry("Tesco","com.tesco.grocery.view",
                true,false,true),
            new Phase2Policy.AppEntry("Amazon",
                "com.amazon.mShop.android.shopping",true,false,true),
            new Phase2Policy.AppEntry("Telegram","org.telegram.messenger",
                false,true,false),
            new Phase2Policy.AppEntry("Calculator","com.example.calc",
                false,false,false));
        List<Phase2Policy.AppEntry> sorted=
            Phase2Policy.filterAndSort(apps,"");
        check("app sort whitelisted first",sorted.get(0).label,"Amazon");
        check("app sort blocked last",sorted.get(3).label,"Telegram");
        check("app search label",
            Phase2Policy.filterAndSort(apps,"tesc").size(),1);
        check("app search package",
            Phase2Policy.filterAndSort(apps,"example.calc").size(),1);
        check("app search none",
            Phase2Policy.filterAndSort(apps,"zzzz").size(),0);
        check("block reason whatsapp none v0.3.5",
            AppPolicy.blockReason("com.whatsapp"),"");
        check("block reason whatsapp business",
            AppPolicy.blockReason("com.whatsapp.w4b"),
            "Hard-blocked: messaging");
        check("block reason settings",
            AppPolicy.blockReason("com.android.settings"),
            "Hard-blocked: system settings");
        check("block reason none for tesco",
            AppPolicy.blockReason("com.tesco.grocery.view"),"");
        checkTrue("block reason banking",
            AppPolicy.blockReason("com.hsbc.hsbcukmobilebanking")
                .contains("banking"));
        check("phase cap interact",
            AppPolicy.effectiveLevel(AppPolicy.LEVEL_CONSEQUENTIAL),
            AppPolicy.LEVEL_INTERACT);

        // v0.3.2/v0.3.3 coordinate-tap physical failure regressions:
        // 80ms single-point tap completed but Tesco/LinkedIn ignored.
        check("tap duration default 120",
            Phase2Policy.TAP_DURATION_MS,120);
        check("tap duration 80 raised to floor",
            Phase2Policy.effectiveGestureDuration("tap_at",80),
            Phase2Policy.TAP_MIN_DURATION_MS);
        check("tap duration 120 kept",
            Phase2Policy.effectiveGestureDuration("tap_at",120),120);
        check("tap duration 300 clamped to tap",
            Phase2Policy.effectiveGestureDuration("tap_at",300),
            Phase2Policy.TAP_MAX_DURATION_MS);
        check("tap duration floor",
            Phase2Policy.effectiveGestureDuration("tap_at",10),
            Phase2Policy.TAP_MIN_DURATION_MS);
        // Micro-move stroke: down, 2px move, back; inside slop.
        int[][] pts=Phase2Policy.tapStrokePoints(540,2160,1080,2340);
        check("stroke points count",pts.length,3);
        check("stroke start",Arrays.toString(pts[0]),"[540, 2160]");
        check("stroke micro-move",Arrays.toString(pts[1]),
            "[542, 2162]");
        check("stroke returns to start",
            Arrays.toString(pts[2]),"[540, 2160]");
        pts=Phase2Policy.tapStrokePoints(1079,2339,1080,2340);
        check("stroke micro-move flips at edge",
            Arrays.toString(pts[1]),"[1077, 2337]");
        pts=Phase2Policy.tapStrokePoints(0,0,1080,2340);
        check("stroke micro-move at origin",
            Arrays.toString(pts[1]),"[2, 2]");
        check("long press duration kept",
            Phase2Policy.effectiveGestureDuration("long_press_at",600),
            600);
        check("long press floor",
            Phase2Policy.effectiveGestureDuration("long_press_at",80),
            400);
        check("screenshot pixel identity S22",
            Arrays.toString(Phase2Policy.mapScreenshotPixel(
                540,1075,1080,2340,1080,2340)),"[540, 1075]");
        check("screenshot pixel bottom edge",
            Arrays.toString(Phase2Policy.mapScreenshotPixel(
                1079,2339,1080,2340,1080,2340)),"[1079, 2339]");
        check("screenshot pixel scaled display",
            Arrays.toString(Phase2Policy.mapScreenshotPixel(
                540,1170,1080,2340,1440,3120)),"[720, 1560]");
        check("screenshot pixel out of bounds",
            Phase2Policy.mapScreenshotPixel(1080,0,1080,2340,1080,2340),
            null);
        check("gesture outcome completed",
            Phase2Policy.gestureOutcome(true,"completed"),"completed");
        check("gesture outcome cancelled",
            Phase2Policy.gestureOutcome(true,"cancelled"),"cancelled");
        check("gesture outcome timeout",
            Phase2Policy.gestureOutcome(true,"timeout"),
            "callback_timeout");
        check("gesture outcome dispatch rejected",
            Phase2Policy.gestureOutcome(false,"none"),
            "dispatch_rejected");
        // v0.3.4 overlay removal: Tesco ignored v0.3.3 taps with
        // Stop overlay merely non-touchable; view is fully removed
        // and frames waited before dispatch, restored after callback.
        check("overlay removal frame waits",
            Phase2Policy.OVERLAY_REMOVAL_FRAME_WAITS,2);
        checkTrue("overlay removal wait bounded",
            Phase2Policy.OVERLAY_REMOVAL_WAIT_TIMEOUT_MS>0
            &&Phase2Policy.OVERLAY_REMOVAL_WAIT_TIMEOUT_MS<=1000);
        checkTrue("overlay restore while live",
            Phase2Policy.shouldRestoreOverlayAfterGesture(
                true,true,true));
        checkTrue("overlay no restore after stop",
            !Phase2Policy.shouldRestoreOverlayAfterGesture(
                false,true,true));
        checkTrue("overlay no restore after revoke",
            !Phase2Policy.shouldRestoreOverlayAfterGesture(
                true,false,true));
        checkTrue("overlay no restore without permission",
            !Phase2Policy.shouldRestoreOverlayAfterGesture(
                true,true,false));

        // --- v0.3.5 WhatsApp guardrails ---
        String[] groupAdmin={"New group","Create group",
            "Add participant","Add participants","Add member",
            "Remove participant","Make admin","New broadcast",
            "Broadcast list","Invite via link","Copy invite link"};
        for(String label:groupAdmin)
            checkTrue("whatsapp group-admin blocked "+label,
                WhatsAppPolicy.isGroupAdminAction(label,""));
        String[] groupAdminIds={"com.whatsapp:id/menuitem_new_group",
            "com.whatsapp:id/add_participant",
            "com.whatsapp:id/invite_via_link",
            "com.whatsapp:id/new_broadcast"};
        for(String rid:groupAdminIds)
            checkTrue("whatsapp group-admin id blocked "+rid,
                WhatsAppPolicy.isGroupAdminAction("",rid));
        checkTrue("whatsapp normal chat not group-admin",
            !WhatsAppPolicy.isGroupAdminAction("Shruti",""));
        checkTrue("whatsapp group info not group-admin",
            !WhatsAppPolicy.isGroupAdminAction("Group info",""));
        checkTrue("whatsapp send label",
            WhatsAppPolicy.isSendAction("Send",""));
        checkTrue("whatsapp send resource id",
            WhatsAppPolicy.isSendAction("","com.whatsapp:id/send"));
        checkTrue("whatsapp senders not send",
            !WhatsAppPolicy.isSendAction("Senders",""));
        checkTrue("whatsapp send needs approval",
            Phase2Policy.requiresApproval("Send",false));
        // Coordinate group-admin blocked even approved (Policy layer).
        Set<String> wlWa=new HashSet<>(Arrays.asList("com.whatsapp"));
        check("whatsapp tap_at new group blocked approved",
            Policy.validate(parsed(
                "{\"type\":\"tap_at\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\",\"x\":500,"
                +"\"y\":500,\"label\":\"New group\","
                +"\"approved\":true}","com.whatsapp"),
                1010,"lease-1",1600,true,replay,false,wlWa),
            "whatsapp_guardrail_blocked");
        check("whatsapp tap_at send needs approval",
            Policy.validate(parsed(
                "{\"type\":\"tap_at\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\",\"x\":500,"
                +"\"y\":500,\"label\":\"Send\"}","com.whatsapp"),
                1010,"lease-1",1600,true,replay,false,wlWa),
            "approval_required");
        check("whatsapp tap_at send approved ok",
            Policy.validate(parsed(
                "{\"type\":\"tap_at\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\",\"x\":500,"
                +"\"y\":500,\"label\":\"Send\","
                +"\"approved\":true}","com.whatsapp"),
                1010,"lease-1",1600,true,replay,false,wlWa),null);
        // Daily cap pure logic.
        check("whatsapp cap is 10",WhatsAppPolicy.DAILY_SEND_CAP,10);
        checkTrue("whatsapp cap not reached at 9",
            !WhatsAppPolicy.capReached("2026-12-24",9,"2026-12-24"));
        checkTrue("whatsapp cap reached at 10",
            WhatsAppPolicy.capReached("2026-12-24",10,"2026-12-24"));
        checkTrue("whatsapp cap resets next day",
            !WhatsAppPolicy.capReached("2026-12-24",10,"2026-12-25"));
        check("whatsapp count after send",
            WhatsAppPolicy.countAfterSend("2026-12-24",9,"2026-12-24"),
            10);
        check("whatsapp count after send new day",
            WhatsAppPolicy.countAfterSend("2026-12-24",10,"2026-12-25"),
            1);
        // Northern exemption at coordinate-label layer too.
        checkTrue("northern service label no approval coordinate",
            !Phase2Policy.requiresApproval(
                "40 Minute Squash Court Booking",false));
        checkTrue("confirm booking approval coordinate",
            Phase2Policy.requiresApproval("Confirm booking",false));


        System.out.println(passed+" Phase2 tests passed");
    }
}
