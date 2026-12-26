package com.prashantroy.musehands;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.ViewGroup;
import android.widget.*;
import java.util.*;
public class MainActivity extends Activity {
    private TextView status,audit,whitelistView,appCount;
    private EditText keyInput,packageInput,appSearch;
    private LinearLayout appList;
    private Switch dimSwitch,relockSwitch;
    private Button persistentButton,timedButton,batteryButton;
    private boolean suppressSwitchEvents=false;
    private Handler handler=new Handler(Looper.getMainLooper());
    private List<Phase2Policy.AppEntry> allApps=new ArrayList<>();
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        ScrollView scroll=new ScrollView(this);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40,40,40,40); scroll.addView(root);
        TextView title=new TextView(this);
        title.setText("Muse Hands"); title.setTextSize(28);
        root.addView(title);
        TextView sub=new TextView(this);
        sub.setText("Phase 2 unattended: persistent connection, "
            +"screenshot plus bounded actions in whitelisted apps only.\n"
            +"Connection stays live until Stop/revoke, across reboot. "
            +"Consequential actions need approval in chat. "
            +"Hard-blocked apps can never be whitelisted.\n"
            +"Unattended setup: screen lock None or Swipe (secure PIN "
            +"cannot be bypassed), Tailscale Always-on VPN, battery "
            +"Unrestricted plus Samsung Never sleeping apps, Do Not "
            +"Disturb / no heads-up notifications, keep plugged in. "
            +"WhatsApp only as companion device (guardrails: send "
            +"approval, 10/day cap, group-admin blocked). Remove "
            +"email/SMS, banking and password managers from this spare. Muse cannot control "
            +"this app itself: status/observe_self only.");
        root.addView(sub);
        status=new TextView(this); status.setPadding(0,30,0,30);
        root.addView(status);
        TextView keyLabel=new TextView(this);
        keyLabel.setText("Muse Ed25519 public key, base64 raw 32 bytes");
        root.addView(keyLabel);
        keyInput=new EditText(this); keyInput.setSingleLine(false);
        keyInput.setMinLines(2);
        keyInput.setText(State.publicKey(this)); root.addView(keyInput);
        button(root,"Save pairing public key",v->saveKey());
        button(root,"Grant notification permission",v->{
            if(Build.VERSION.SDK_INT>=33)
                requestPermissions(new String[]{
                    "android.permission.POST_NOTIFICATIONS"},10);
        });
        button(root,"Grant floating Stop overlay permission",v->{
            if(!Settings.canDrawOverlays(this)){
                Intent i=new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:"+getPackageName()));
                startActivity(i);
            } else toast("Overlay already granted");
        });
        batteryButton=button(root,
            "Battery: allow unrestricted (ignore optimisation)",
            v->requestBatteryExemption());
        persistentButton=button(root,
            "Start persistent connection (unattended)",
            v->startConnection(true));
        timedButton=button(root,"Start 10-minute timed lease",
            v->startConnection(false));
        button(root,"Stop / revoke connection",v->{
            Intent i=new Intent(this,LeaseService.class)
                .setAction(LeaseService.ACTION_STOP);
            startService(i); refreshSoon();
        });
        dimSwitch=new Switch(this);
        dimSwitch.setText("Keep screen awake dim while persistent");
        dimSwitch.setChecked(State.keepAwakeDim(this));
        dimSwitch.setOnCheckedChangeListener((v,on)->{
            if(suppressSwitchEvents) return;
            State.setKeepAwakeDim(this,on);
            if(State.connectionLive(this)&&State.isPersistent(this))
                WakeController.setDimKeepAwake(this,on);
        });
        root.addView(dimSwitch);
        relockSwitch=new Switch(this);
        relockSwitch.setText("Relock screen after task that woke it");
        relockSwitch.setChecked(State.relockAfterTask(this));
        relockSwitch.setOnCheckedChangeListener((v,on)->{
            if(!suppressSwitchEvents)
                State.setRelockAfterTask(this,on);
        });
        root.addView(relockSwitch);

        TextView wlLabel=new TextView(this);
        wlLabel.setText("\nApp manager (whitelist)");
        wlLabel.setTextSize(18); root.addView(wlLabel);
        TextView wlSub=new TextView(this);
        wlSub.setText("Installed launchable apps. Toggle on to whitelist "
            +"for observe, screenshot and bounded actions. "
            +"Hard-blocked apps are disabled with reason.");
        root.addView(wlSub);
        appSearch=new EditText(this); appSearch.setSingleLine(true);
        appSearch.setHint("Search apps by name or package");
        root.addView(appSearch);
        appCount=new TextView(this); root.addView(appCount);
        appList=new LinearLayout(this);
        appList.setOrientation(LinearLayout.VERTICAL);
        root.addView(appList);
        appSearch.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){
                renderApps();
            }
            public void afterTextChanged(Editable s){}
        });
        whitelistView=new TextView(this);
        whitelistView.setTextIsSelectable(true);
        root.addView(whitelistView);
        packageInput=new EditText(this); packageInput.setSingleLine(true);
        packageInput.setHint("Package name, e.g. com.example.app");
        root.addView(packageInput);
        button(root,"Add package to whitelist",v->changeWhitelist(true));
        button(root,"Remove package from whitelist",
            v->changeWhitelist(false));
        button(root,"Open Accessibility settings",v->{
            try{ startActivity(new Intent(
                Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
            catch(Exception e){
                toast("Open Settings, Accessibility, Installed apps"); }
        });
        TextView guide=new TextView(this);
        guide.setText("\nUnattended checklist\n"
            +"1. Settings, Lock screen, Screen lock type: None or Swipe.\n"
            +"2. Tailscale: Always-on VPN on; in Tailscale admin disable "
            +"key expiry for this device and set ACL Muse VM to this "
            +"phone port 8765 only.\n"
            +"3. Settings, Apps, Muse Hands, Battery: Unrestricted. "
            +"Allow background/auto-run if Samsung offers it. Same for "
            +"Tailscale. Also Device Care, Battery, Background usage "
            +"limits, Never sleeping apps: add Muse Hands and "
            +"Tailscale (One UI can otherwise sleep/kill them).\n"
            +"4. Do Not Disturb on (no visual pop-ups) or disable "
            +"heads-up notifications, so OTP/message banners cannot "
            +"appear in screenshots.\n"
            +"5. Keep phone plugged in. WhatsApp companion mode only; "
            +"remove email/SMS, banking and password-manager apps.");
        root.addView(guide);
        TextView auditLabel=new TextView(this);
        auditLabel.setText("\nAudit log, latest 30");
        auditLabel.setTextSize(18); root.addView(auditLabel);
        audit=new TextView(this); audit.setTextIsSelectable(true);
        root.addView(audit);
        setContentView(scroll);
        State.seedWhitelist(this);
        PushWake.ensureInit(this);
        loadApps();
        refresh();
    }
    private Button button(LinearLayout root,String text,
                          android.view.View.OnClickListener l){
        Button b=new Button(this); b.setText(text);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0,12,0,12); root.addView(b,p); return b;
    }
    private void requestBatteryExemption(){
        PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
        if(pm!=null&&pm.isIgnoringBatteryOptimizations(getPackageName())){
            toast("Battery already unrestricted"); return;
        }
        try{
            Intent i=new Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:"+getPackageName()));
            startActivity(i);
        }catch(Exception e){
            toast("Settings, Apps, Muse Hands, Battery, Unrestricted");
        }
    }
    private void saveKey(){
        String v=keyInput.getText().toString().trim()
            .replaceAll("\\s+","");
        final String normalized;
        try{
            byte[] raw=Base64.decode(v,Base64.DEFAULT);
            if(raw.length!=32){
                toast("Public key must decode to 32 bytes"); return; }
            normalized=Base64.encodeToString(raw,Base64.NO_WRAP);
        }catch(Exception e){toast("Invalid base64 public key"); return;}
        String existing=State.publicKey(this);
        if(normalized.equals(existing)){
            toast("Pairing key already saved"); refresh(); return;
        }
        if(!existing.isEmpty()){
            // Replacing the trusted key re-pairs the phone: explicit
            // physical confirmation, never a single stray tap (C1).
            new AlertDialog.Builder(this)
                .setTitle("Replace pairing public key?")
                .setMessage("A different Muse public key is already "
                    +"saved (fingerprint "
                    +State.fingerprint(existing)+"). Replacing it "
                    +"means only the new key can control this phone. "
                    +"Continue only if you generated the new key.")
                .setNegativeButton("Cancel",(d,w)->{keyInput.setText(State.publicKey(this)); refresh();})
                .setPositiveButton("Replace key",(d,w)->doSaveKey(normalized))
                .show();
            return;
        }
        doSaveKey(normalized);
    }
    private void doSaveKey(String normalized){
        State.setPublicKey(this,normalized);
        State.audit(this,"pairing_key_saved","","ok");
        toast("Pairing key saved");
        refresh();
    }
    private void startConnection(boolean persistent){
        // Redundant Start while already live: identity no-op. Still
        // (re)start the foreground service so a dead server resumes
        // with the same session; never mint a new session ID.
        // Persistent request while timed is live falls through:
        // State upgrades mode and reuses the same session ID.
        if(State.connectionLive(this)
                &&(!persistent||State.isPersistent(this))){
            Intent resume=new Intent(this,LeaseService.class)
                .setAction(LeaseService.ACTION_START);
            startForegroundService(resume);
            toast(State.isPersistent(this)
                ?"Persistent connection already live, same session"
                :"Timed lease already live, same session");
            refreshSoon(); return;
        }
        if(State.publicKey(this).isEmpty()){
            toast("Save pairing public key first"); return; }
        List<String> addrs=LeaseService.tailnetAddresses(this);
        if(addrs.isEmpty()&&persistent){
            toast("No Tailscale address yet. Connection will bind "
                +"when VPN returns.");
        }else if(addrs.isEmpty()){
            toast("No Tailscale address. Join tailnet first.");
            refresh(); return;
        }
        State.startConnection(this,persistent);
        Intent i=new Intent(this,LeaseService.class)
            .setAction(LeaseService.ACTION_START);
        startForegroundService(i);
        toast(persistent?"Persistent connection live, session saved"
            :"Timed lease started");
        refreshSoon();
    }
    private void changeWhitelist(boolean add){
        String pkg=packageInput.getText().toString().trim();
        if(pkg.isEmpty()){ toast("Enter a package name"); return; }
        if(add&&getPackageName().equals(pkg)){
            toast("Self control denied: status/observe_self only");
            return; }
        if(add&&AppPolicy.isHardBlocked(pkg)){
            toast("Hard-blocked: cannot whitelist "+pkg); return; }
        if(add&&getPackageManager()
                .getLaunchIntentForPackage(pkg)==null){
            toast("Not installed or not launchable: "+pkg); return; }
        State.setWhitelisted(this,pkg,add,AppPolicy.LEVEL_INTERACT);
        toast((add?"Whitelisted ":"Removed ")+pkg);
        loadApps(); refresh();
    }
    /** Installed launchable apps via launcher-intent query; no
     *  QUERY_ALL_PACKAGES permission needed. */
    private void loadApps(){
        Map<String,String> labels=new LinkedHashMap<>();
        try{
            Intent q=new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
            PackageManager pm=getPackageManager();
            for(ResolveInfo ri:pm.queryIntentActivities(q,
                    PackageManager.MATCH_ALL)){
                if(ri.activityInfo==null) continue;
                String pkg=ri.activityInfo.packageName;
                if(labels.containsKey(pkg)) continue;
                CharSequence label=ri.loadLabel(pm);
                labels.put(pkg,label==null?pkg:label.toString());
            }
        }catch(Exception ignored){}
        Set<String> wl=State.whitelistPackages(this);
        allApps=new ArrayList<>();
        for(Map.Entry<String,String> e:labels.entrySet()){
            String pkg=e.getKey();
            allApps.add(new Phase2Policy.AppEntry(e.getValue(),pkg,
                wl.contains(pkg),AppPolicy.isHardBlocked(pkg),
                AppPolicy.isSeedApp(pkg)));
        }
        renderApps();
    }
    private void renderApps(){
        if(appList==null) return;
        appList.removeAllViews();
        String query=appSearch==null?"":appSearch.getText().toString();
        List<Phase2Policy.AppEntry> shown=
            Phase2Policy.filterAndSort(allApps,query);
        int cap=Math.min(shown.size(),300);
        appCount.setText("Showing "+cap+" of "+shown.size()
            +" apps ("+allApps.size()+" installed launchable)");
        for(int i=0;i<cap;i++){
            Phase2Policy.AppEntry e=shown.get(i);
            LinearLayout row=new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0,10,0,10);
            TextView tv=new TextView(this);
            String reason=AppPolicy.blockReason(e.pkg);
            boolean self=getPackageName().equals(e.pkg);
            tv.setText(e.label+"\n"+e.pkg
                +(e.seed?"  (seed app)":"")
                +(self?"\nSelf: control denied, status/observe_self only":"")
                +(reason.isEmpty()?"":"\n"+reason));
            row.addView(tv,new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT,1f));
            Switch sw=new Switch(this);
            sw.setChecked(e.whitelisted&&!self);
            sw.setEnabled(!e.blocked&&!self);
            final String pkg=e.pkg;
            sw.setOnCheckedChangeListener((v,on)->{
                State.setWhitelisted(this,pkg,on,
                    AppPolicy.LEVEL_INTERACT);
                toast((on?"Whitelisted ":"Removed ")+pkg);
                loadApps(); refresh();
            });
            row.addView(sw);
            appList.addView(row);
        }
    }
    private void refreshSoon(){handler.postDelayed(this::refresh,700);}
    private void refresh(){
        long exp=State.leaseExpires(this);
        long now=System.currentTimeMillis()/1000;
        boolean live=State.connectionLive(this);
        List<String> addrs=LeaseService.tailnetAddresses(this);
        String endpoint=addrs.isEmpty()
            ?"no Tailscale VPN address (binds when VPN returns)"
            :addrs.get(0)+":"+LeaseService.PORT;
        PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
        boolean selfExempt=pm!=null
            &&pm.isIgnoringBatteryOptimizations(getPackageName());
        if(batteryButton!=null){
            batteryButton.setText(
                ConnectionPolicy.batteryButtonLabel(selfExempt));
            batteryButton.setEnabled(
                ConnectionPolicy.batteryButtonEnabled(selfExempt));
        }
        boolean tailscaleExempt=false;
        try{
            getPackageManager().getPackageInfo("com.tailscale.ipn",0);
            tailscaleExempt=pm!=null&&pm
                .isIgnoringBatteryOptimizations("com.tailscale.ipn");
        }catch(Exception ignored){}
        if(persistentButton!=null){
            ConnectionPolicy.StartButtonState ps=
                ConnectionPolicy.persistentButton(live,
                    State.isPersistent(this),
                    LeaseService.isServerRunning());
            persistentButton.setText(ps.label);
            persistentButton.setEnabled(ps.enabled);
        }
        if(timedButton!=null){
            ConnectionPolicy.StartButtonState ts=
                ConnectionPolicy.timedButton(live,
                    State.isPersistent(this));
            timedButton.setText(ts.label);
            timedButton.setEnabled(ts.enabled);
        }
        status.setText(
            "Version: "+LeaseService.appVersion(this)+"\n"+
            "Pairing key: "+(State.publicKey(this).isEmpty()
                ?"not saved":"saved, fingerprint "
                +State.fingerprint(State.publicKey(this)))+"\n"+
            "Endpoint: http://"+endpoint+"/v1/command\n"+
            "Connection: "+(live
                ?(State.isPersistent(this)
                    ?"persistent, live until Stop/revoke"
                    :"timed, "+Math.max(0,exp-now)+" seconds left")
                :"inactive")+"\n"+
            "Session ID: "+(live?State.sessionId(this):"none")+"\n"+
            "Server running: "+LeaseService.isServerRunning()+"\n"+
            "Tailscale VPN: "+(addrs.isEmpty()?"not connected"
                :"connected "+addrs)+"\n"+
            "Screen on: "+WakeController.screenOn(this)
            +", keyguard locked: "+WakeController.keyguardLocked(this)
            +", secure lock: "+WakeController.keyguardSecure(this)+"\n"+
            "Battery unrestricted: "+selfExempt
            +"\n"+
            "Tailscale battery unrestricted: "+tailscaleExempt
            +"\n"+
            "Persistent wake lock held: "
            +WakeController.persistentHoldHeld()+"\n"+
            "Push wake channel: "+State.pushState(this)
            +(State.pushToken(this).isEmpty()
                ?" (no token yet)":" (token stored)")+"\n"+
            "Overlay permission: "+Settings.canDrawOverlays(this)+"\n"+
            "Accessibility enabled: "+
                HandsAccessibilityService.isEnabledInSettings(this)+
                ", connected: "+HandsAccessibilityService.isConnected()
                +"\n"+
            (LeaseService.serverError().isEmpty()?""
                :"Last error: "+LeaseService.serverError()+"\n")+
            "\nGive Muse the endpoint and session ID once; helper "
            +"config reuses them for future turns.");
        audit.setText(State.auditTail(this,30));
        StringBuilder wl=new StringBuilder();
        wl.append("Self control denied (status/observe_self only): ")
            .append(getPackageName()).append("\n");
        Map<String,Integer> map=State.whitelist(this);
        if(map.isEmpty()) wl.append("No apps whitelisted yet.\n");
        List<String> keys=new ArrayList<>(map.keySet());
        Collections.sort(keys);
        for(String k:keys)
            wl.append(k).append("  level=observe+screenshot+actions")
              .append(AppPolicy.isSeedApp(k)?"  (seed app)":"")
              .append("\n");
        wl.append("Seed apps (whitelisted if installed):\n")
            .append(AppPolicy.seedSummary());
        whitelistView.setText(wl.toString());
        suppressSwitchEvents=true;
        try{
            if(dimSwitch!=null)
                dimSwitch.setChecked(State.keepAwakeDim(this));
            if(relockSwitch!=null)
                relockSwitch.setChecked(State.relockAfterTask(this));
        }finally{ suppressSwitchEvents=false; }
    }
    @Override protected void onResume(){
        super.onResume();
        // Overlay permission may have been granted after start.
        LeaseService.showOverlayIfLive(this);
        loadApps(); refresh();
    }
    private void toast(String s){
        Toast.makeText(this,s,Toast.LENGTH_LONG).show();
    }
}
