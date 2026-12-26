import com.prashantroy.musehands.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class Phase1Test {
    static int passed=0;
    static void check(String name,Object actual,Object expected){
        if(expected==null?actual!=null:!expected.equals(actual))
            throw new AssertionError(name+": expected "+expected+" got "+actual);
        passed++; System.out.println("PASS "+name);
    }
    static void checkTrue(String name,boolean v){
        if(!v) throw new AssertionError(name+": expected true");
        passed++; System.out.println("PASS "+name);
    }
    static Policy.Envelope env(String action,String pkg){
        Policy.Envelope e=new Policy.Envelope();
        e.v=1; e.id="22222222-2222-4222-8222-222222222222";
        e.issuedAt=1000; e.expiresAt=1030; e.session="lease-1";
        e.expectedPackage=pkg; e.action=action;
        return e;
    }
    static Policy.Envelope parsed(String actionJson,String pkg) throws Exception{
        String json="{\"v\":1,\"id\":\"22222222-2222-4222-8222-222222222222\","
            +"\"issued_at\":1000,\"expires_at\":1030,\"session\":\"lease-1\","
            +"\"expected_package\":\""+pkg+"\",\"action\":"+actionJson+"}";
        return Policy.fromParsed(StrictJson.parse(
            json.getBytes(StandardCharsets.UTF_8)));
    }
    public static void main(String[] args) throws Exception{
        Set<String> wl=new HashSet<>(Arrays.asList(
            "com.amazon.mShop.android.shopping","com.example.app"));
        Policy.Replay replay=(id,exp,now)->true;

        // Whitelist policy: generic app, seed app, blocked, unlisted.
        check("observe whitelisted generic",
            Policy.validate(env("observe","com.example.app"),1010,"lease-1",
                1600,true,replay,false,wl),null);
        check("observe seed whitelisted",
            Policy.validate(env("observe","com.amazon.mShop.android.shopping"),
                1010,"lease-1",1600,true,replay,false,wl),null);
        check("observe unlisted denied",
            Policy.validate(env("observe","com.other.app"),1010,"lease-1",
                1600,true,replay,false,wl),"package_not_whitelisted");
        check("whatsapp observe whitelisted v0.3.5",
            Policy.validate(env("observe","com.whatsapp"),1010,"lease-1",
                1600,true,replay,false,
                new HashSet<>(Arrays.asList("com.whatsapp"))),
            null);
        check("whatsapp business still blocked",
            Policy.validate(env("observe","com.whatsapp.w4b"),1010,
                "lease-1",1600,true,replay,false,
                new HashSet<>(Arrays.asList("com.whatsapp.w4b"))),
            "package_blocked");
        check("bank fragment blocked",
            Policy.validate(env("tap_element","com.hsbc.hsbcukmobilebanking"),
                1010,"lease-1",1600,true,replay,false,wl),"package_blocked");
        check("settings blocked",
            Policy.validate(env("observe","com.android.settings"),1010,
                "lease-1",1600,true,replay,false,wl),"package_blocked");
        checkTrue("hard blocked non-whitelistable",
            !AppPolicy.isHardBlocked("com.whatsapp")
            &&AppPolicy.isHardBlocked("com.whatsapp.w4b")
            &&AppPolicy.isHardBlocked("org.telegram.messenger")
            &&AppPolicy.isHardBlocked("com.bitwarden")
            &&AppPolicy.isHardBlocked("com.google.android.apps.authenticator2")
            &&AppPolicy.isHardBlocked("com.android.vending")
            &&!AppPolicy.isHardBlocked("com.example.app"));
        check("effective level capped interact (Phase 2)",
            AppPolicy.effectiveLevel(AppPolicy.LEVEL_CONSEQUENTIAL),
            AppPolicy.LEVEL_INTERACT);

        // Action param parsing.
        Policy.Envelope tap=parsed(
            "{\"type\":\"tap_element\",\"element\":\"e17\","
            +"\"snapshot_id\":\"11111111-1111-4111-8111-111111111111\","
            +"\"approved\":true}","com.example.app");
        check("tap parsed element",tap.element,"e17");
        check("tap parsed approved",tap.approved,true);
        Policy.Envelope obs=parsed(
            "{\"type\":\"observe\",\"offset\":200,\"limit\":50}",
            "com.example.app");
        check("observe offset",obs.offset,200);
        check("observe limit",obs.limit,50);
        Policy.Envelope swipe=parsed(
            "{\"type\":\"swipe\",\"snapshot_id\":"
            +"\"11111111-1111-4111-8111-111111111111\","
            +"\"x1\":500,\"y1\":700,\"x2\":500,\"y2\":300}",
            "com.example.app");
        check("swipe parsed",swipe.y2,300);
        String[] bad={
            "{\"type\":\"tap_element\",\"element\":\"e1\"}",
            "{\"type\":\"set_text\",\"element\":\"e1\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\"}",
            "{\"type\":\"observe\",\"limit\":9999}",
            "{\"type\":\"swipe\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\","
                +"\"x1\":0,\"y1\":0,\"x2\":2000,\"y2\":0}",
            "{\"type\":\"status\",\"element\":\"e1\"}",
            "{\"type\":\"tap_element\",\"element\":\"x1\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\"}",
            "{\"type\":\"scroll\",\"snapshot_id\":"
                +"\"11111111-1111-4111-8111-111111111111\","
                +"\"direction\":\"sideways\"}"
        };
        for(int i=0;i<bad.length;i++){
            try{
                parsed(bad[i],"com.example.app");
                throw new AssertionError("bad action accepted "+i);
            }catch(Exception ex){ passed++;
                System.out.println("PASS bad action rejected "+i); }
        }

        // Consequential + secret detection.
        checkTrue("buy consequential",
            Consequential.isConsequential("Buy now",""));
        checkTrue("book court consequential",
            Consequential.isConsequential("Book Court 5",""));
        checkTrue("cancel resource consequential",
            Consequential.isConsequential("","com.example:id/cancel_booking"));
        checkTrue("search not consequential",
            !Consequential.isConsequential("Search","com.example:id/search"));
        checkTrue("price not consequential",
            !Consequential.isConsequential("£12.50",""));
        // Northern service-name exemption (24 Dec 2026).
        checkTrue("court booking service not consequential",
            !Consequential.isConsequential(
                "40 Minute Squash Court Booking",""));
        checkTrue("60 minute court booking service not consequential",
            !Consequential.isConsequential(
                "60 Minute Squash Court Booking",
                "com.example:id/service_booking"));
        checkTrue("confirm booking consequential",
            Consequential.isConsequential("Confirm booking",""));
        checkTrue("cancel booking consequential",
            Consequential.isConsequential("Cancel booking",""));
        checkTrue("pay booking consequential",
            Consequential.isConsequential("Pay for booking",""));
        checkTrue("book now consequential",
            Consequential.isConsequential("Book now",""));
        checkTrue("checkout consequential",
            Consequential.isConsequential("Checkout",""));
        checkTrue("send consequential",
            Consequential.isConsequential("Send",""));
        checkTrue("delete consequential",
            Consequential.isConsequential("Delete",""));
        checkTrue("submit consequential",
            Consequential.isConsequential("Submit",""));
        checkTrue("otp field secret",
            Consequential.isSecretField("Enter OTP","",""));
        checkTrue("search field not secret",
            !Consequential.isSecretField("Search products","","search_box"));

        // Redaction: secrets out, shopping facts preserved.
        check("email redacted",
            Redactor.redact("Contact prashant@example.com today",false).text,
            "Contact [REDACTED email] today");
        check("phone redacted",
            Redactor.redact("Call 07123 456789",false).text,
            "Call [REDACTED phone]");
        check("card redacted",
            Redactor.redact("Card 4242 4242 4242 4242",false).text,
            "Card [REDACTED card]");
        check("non-luhn long number kept",
            Redactor.redact("Order 4242 4242 4242 4243",false).text,
            "Order 4242 4242 4242 4243");
        check("otp redacted in context",
            Redactor.redact("Your verification code is 123456",false).text,
            "Your verification code is [REDACTED code]");
        check("price kept",
            Redactor.redact("£12.50 (£1.25/100g)",false).text,
            "£12.50 (£1.25/100g)");
        check("postcode alone kept",
            Redactor.redact("Store near M20 2TH",false).text,
            "Store near M20 2TH");
        check("asin kept",
            Redactor.redact("ASIN B0C1234567",false).text,
            "ASIN B0C1234567");
        check("aisle and time kept",
            Redactor.redact("Aisle 7, Court 5 at 18:30",false).text,
            "Aisle 7, Court 5 at 18:30");
        check("full address redacted",
            Redactor.redact("12 Fordbank Road, Manchester M20 2TH",false).text,
            "[REDACTED address]");
        check("password field redacted",
            Redactor.redact("hunter2",true).text,"[REDACTED password]");
        checkTrue("redaction flagged",
            Redactor.redact("a@b.co.uk",false).redacted());

        // Pruning + pagination.
        List<TreePruner.NodeData> nodes=new ArrayList<>();
        TreePruner.NodeData empty=new TreePruner.NodeData(
            "android.widget.FrameLayout","",0,0,100,100);
        nodes.add(empty);
        for(int i=0;i<5;i++){
            TreePruner.NodeData n=new TreePruner.NodeData(
                "android.widget.Button","Item "+i,0,i*50,200,i*50+40);
            n.clickable=true; nodes.add(n);
        }
        nodes.add(nodes.get(1)); // duplicate
        TreePruner.NodeData hidden=new TreePruner.NodeData(
            "android.widget.TextView","Hidden",0,0,100,40);
        hidden.visible=false; nodes.add(hidden);
        List<TreePruner.Element> els=TreePruner.prune(nodes);
        check("pruned count",els.size(),5);
        check("role button",els.get(0).role,"button");
        TreePruner.Page page=TreePruner.page(els,0,2);
        check("page returned",page.elements.size(),2);
        check("page truncated",page.truncated,true);
        check("page next offset",page.nextOffset,2);
        TreePruner.Page last=TreePruner.page(els,4,2);
        check("last page size",last.elements.size(),1);
        check("last page not truncated",last.truncated,false);

        // Seed apps + migration (v0.2.1).
        check("seed northern",AppPolicy.SEED_APPS.get(
            "com.fitnessmobileapps.thenorthernlawntennisclub"),
            "The Northern");
        check("seed linkedin",AppPolicy.SEED_APPS.get(
            "com.linkedin.android"),"LinkedIn");
        check("seed reddit",AppPolicy.SEED_APPS.get(
            "com.reddit.frontpage"),"Reddit");
        check("seed aliexpress",AppPolicy.SEED_APPS.get(
            "com.alibaba.aliexpresshd"),"AliExpress");
        check("seed whatsapp",AppPolicy.SEED_APPS.get(
            "com.whatsapp"),"WhatsApp");
        checkTrue("seed apps not hard blocked",
            !AppPolicy.isHardBlocked(
                "com.fitnessmobileapps.thenorthernlawntennisclub")
            &&!AppPolicy.isHardBlocked("com.linkedin.android")
            &&!AppPolicy.isHardBlocked("com.reddit.frontpage")
            &&!AppPolicy.isHardBlocked("com.alibaba.aliexpresshd")
            &&!AppPolicy.isHardBlocked("com.whatsapp"));
        Set<String> allSeeds=new HashSet<>(AppPolicy.SEED_APPS.keySet());
        check("fresh seed adds installed seeds",
            SeedMigration.packagesToAdd(0,allSeeds,
                new HashSet<>(),new HashSet<>()),allSeeds);
        check("fresh seed skips uninstalled",
            SeedMigration.packagesToAdd(0,
                new HashSet<>(Arrays.asList("com.linkedin.android")),
                new HashSet<>(),new HashSet<>()),
            new HashSet<>(Arrays.asList("com.linkedin.android")));
        // Existing v0.2.0 install: only revision-2 additions, and a
        // removed revision-1 seed (absent from whitelist) stays removed.
        check("migration adds only new seeds",
            SeedMigration.packagesToAdd(1,allSeeds,
                new HashSet<>(Arrays.asList(
                    "com.amazon.mShop.android.shopping",
                    "com.tesco.grocery.view",
                    "com.innovatise.bettergll")),
                new HashSet<>()),
            new HashSet<>(Arrays.asList(
                "com.fitnessmobileapps.thenorthernlawntennisclub",
                "com.linkedin.android","com.reddit.frontpage",
                "com.alibaba.aliexpresshd","com.whatsapp")));
        check("migration respects tombstone",
            SeedMigration.packagesToAdd(1,allSeeds,new HashSet<>(),
                new HashSet<>(Arrays.asList("com.reddit.frontpage"))),
            new HashSet<>(Arrays.asList(
                "com.fitnessmobileapps.thenorthernlawntennisclub",
                "com.linkedin.android","com.alibaba.aliexpresshd",
                "com.whatsapp")));
        check("migration rev2 adds only whatsapp",
            SeedMigration.packagesToAdd(2,allSeeds,
                new HashSet<>(),new HashSet<>()),
            new HashSet<>(Arrays.asList("com.whatsapp")));
        check("migration rev2 whatsapp tombstone respected",
            SeedMigration.packagesToAdd(2,allSeeds,new HashSet<>(),
                new HashSet<>(Arrays.asList("com.whatsapp"))),
            new HashSet<>());
        check("migration current revision no-op",
            SeedMigration.packagesToAdd(3,allSeeds,
                new HashSet<>(),new HashSet<>()),new HashSet<>());
        check("migration keeps already whitelisted",
            SeedMigration.packagesToAdd(1,allSeeds,
                new HashSet<>(Arrays.asList("com.linkedin.android")),
                new HashSet<>()),
            new HashSet<>(Arrays.asList(
                "com.fitnessmobileapps.thenorthernlawntennisclub",
                "com.reddit.frontpage","com.alibaba.aliexpresshd",
                "com.whatsapp")));

        // Tesco-style empty prune: structural fallback, diagnostics.
        List<TreePruner.NodeData> shell=new ArrayList<>();
        shell.add(new TreePruner.NodeData(
            "android.widget.FrameLayout","",0,0,1080,2400));
        TreePruner.NodeData compose=new TreePruner.NodeData(
            "androidx.compose.ui.platform.AndroidComposeView","",
            0,0,1080,2400);
        shell.add(compose);
        TreePruner.Result shellResult=
            TreePruner.pruneWithDiagnostics(shell);
        checkTrue("empty prune fallback used",
            shellResult.diagnostics.fallbackUsed);
        checkTrue("empty prune fallback non-empty",
            !shellResult.elements.isEmpty());
        check("diagnostics raw nodes",shellResult.diagnostics.rawNodes,2);
        check("diagnostics compose nodes",
            shellResult.diagnostics.composeLikeNodes,1);
        check("diagnostics no-signal nodes",
            shellResult.diagnostics.noSignalNodes,2);
        // View-ID-only Compose node is signal and kept without fallback.
        List<TreePruner.NodeData> tagged=new ArrayList<>();
        TreePruner.NodeData tag=new TreePruner.NodeData(
            "android.view.View","",0,100,1080,300);
        tag.viewId="search_box"; tagged.add(tag);
        TreePruner.Result tagResult=TreePruner.pruneWithDiagnostics(tagged);
        check("view-id node kept",tagResult.elements.size(),1);
        checkTrue("view-id no fallback",
            !tagResult.diagnostics.fallbackUsed);
        check("diagnostics view-id nodes",
            tagResult.diagnostics.viewIdNodes,1);
        // Invisible text node counted, fallback still returns structure.
        List<TreePruner.NodeData> invisible=new ArrayList<>();
        TreePruner.NodeData inv=new TreePruner.NodeData(
            "android.widget.TextView","Aisle 7",0,0,200,40);
        inv.visible=false; invisible.add(inv);
        TreePruner.Result invResult=
            TreePruner.pruneWithDiagnostics(invisible);
        check("diagnostics invisible nodes",
            invResult.diagnostics.invisibleNodes,1);
        checkTrue("invisible fallback non-empty",
            !invResult.elements.isEmpty());

        System.out.println(passed+" Phase1 tests passed");
    }
}
