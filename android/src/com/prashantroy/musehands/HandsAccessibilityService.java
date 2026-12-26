package com.prashantroy.musehands;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.hardware.HardwareBuffer;
import android.util.Base64;
import android.view.Display;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.*;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Rect;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import org.json.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Perception plus bounded actions for user-whitelisted packages during
 * a signed connection, after overlay/package/consequential checks.
 * Phase 2 adds screenshot perception (canvas apps like Tesco expose no
 * usable tree) and screenshot-bound coordinate gestures. Screenshots
 * are returned in the command response only, never stored on phone.
 * Never password/OTP/PIN fields or hard-blocked apps.
 */
public class HandsAccessibilityService extends AccessibilityService {
    private static volatile HandsAccessibilityService instance;
    private volatile String lastPackage="",lastActivity="";

    // Last snapshot cache for stable pagination within 60 seconds.
    private static final class Snapshot {
        String id,pkg,activity,hash;
        List<TreePruner.Element> elements;
        List<AccessibilityNodeInfo> nodes; // parallel to collected NodeData
        List<AccessibilityNodeInfo> roots=new ArrayList<>();
        JSONObject diagnostics;
        long expiresAtMs;
        // Guarded by HandsAccessibilityService.class (M8): nodes are
        // recycled only when retired and no action holds a reference,
        // so onUnbind/invalidation cannot recycle under a live action.
        int refs;
        boolean retired;
        boolean recycled;
    }
    private static Snapshot cache;

    // Latest screenshot metadata only (no image retained). Coordinate
    // gestures bind to this snapshot ID and expire after 30 seconds.
    private static final class ShotSnapshot {
        String id,pkg,hash;
        int width,height,rawWidth,rawHeight;
        long takenAtMs;
    }
    private static ShotSnapshot shotCache;

    public static boolean isConnected(){ return instance!=null; }

    /** Relock after an unattended task that woke a locked phone. */
    public static boolean lockScreen(){
        HandsAccessibilityService svc=instance;
        if(svc==null) return false;
        try{ return svc.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN); }
        catch(Exception e){ return false; }
    }

    public static boolean isEnabledInSettings(Context c){
        String flat=new ComponentName(c,HandsAccessibilityService.class)
            .flattenToString();
        String enabled=Settings.Secure.getString(c.getContentResolver(),
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if(enabled==null) return false;
        for(String part:enabled.split(":"))
            if(part.equalsIgnoreCase(flat)) return true;
        return false;
    }

    @Override protected void onServiceConnected(){
        instance=this;
        AccessibilityServiceInfo info=getServiceInfo();
        if(info!=null){
            // Minimal: window-state events for activity tracking, retrieve
            // window content, interactive windows for overlay checks,
            // gestures and screenshot (canTakeScreenshot in XML config).
            info.eventTypes=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            info.feedbackType=AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout=100;
            // Include not-important views and view IDs: Compose/WebView
            // trees (Tesco) can collapse to nothing without them.
            // OR into XML-declared flags; never replace them.
            // canPerformGestures/canTakeScreenshot capabilities come
            // from XML and are not settable via setServiceInfo.
            info.flags|=AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                |AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                |AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            // Capabilities (canPerformGestures/canTakeScreenshot)
            // are XML-declared and read-only via getCapabilities();
            // there is no public setter. Status diagnostics report
            // can_perform_gestures so physical build can verify.
            setServiceInfo(info);
        }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event){
        if(event==null) return;
        if(event.getEventType()==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED){
            CharSequence pkg=event.getPackageName();
            CharSequence cls=event.getClassName();
            if(pkg!=null) lastPackage=pkg.toString();
            if(cls!=null) lastActivity=cls.toString();
        }
    }

    @Override public void onInterrupt(){}

    @Override public boolean onUnbind(android.content.Intent intent){
        if(instance==this) instance=null;
        // Retire, do not recycle under a live snapshot action (M8);
        // releaseSnapshot recycles when the last reference drops.
        invalidateSnapshots();
        return super.onUnbind(intent);
    }

    /** Invalidate screenshot + tree snapshots (M1). Tree nodes are
     *  recycled immediately only if no action is using them. */
    private static void invalidateSnapshots(){
        synchronized(HandsAccessibilityService.class){
            shotCache=null;
            if(cache!=null){
                Snapshot old=cache; cache=null;
                retireSnapshotLocked(old);
            }
        }
    }
    private static void retireSnapshotLocked(Snapshot snap){
        if(snap==null) return;
        snap.retired=true;
        if(snap.refs<=0) recycleSnapshot(snap);
    }
    private static void releaseSnapshot(Snapshot snap){
        if(snap==null) return;
        synchronized(HandsAccessibilityService.class){
            snap.refs--;
            if(snap.retired&&snap.refs<=0) recycleSnapshot(snap);
        }
    }

    public static final class ObserveResult {
        public JSONObject json;   // set on success
        public String error;      // set on failure, no tree attached
        public JSONObject diagnostics; // safe counts, may accompany error
    }

    /** Safe foreground/window counts for status. Package name is only
     *  reported when self or whitelisted; anything else is "other". */
    public static JSONObject foregroundDiagnostics(Set<String> whitelist){
        JSONObject d=new JSONObject();
        try{
            HandsAccessibilityService svc=instance;
            d.put("accessibility_connected",svc!=null);
            int caps=0;
            try{
                AccessibilityServiceInfo si=svc==null?null
                    :svc.getServiceInfo();
                if(si!=null) caps=si.getCapabilities();
            }catch(Exception ignored){}
            d.put("accessibility_capabilities",caps);
            d.put("can_perform_gestures",(caps
                &AccessibilityServiceInfo
                    .CAPABILITY_CAN_PERFORM_GESTURES)!=0);
            d.put("can_take_screenshot",(caps
                &AccessibilityServiceInfo
                    .CAPABILITY_CAN_TAKE_SCREENSHOT)!=0);
            if(svc==null){
                d.put("foreground_package","none");
                d.put("windows_total",0);
                return d;
            }
            String fg=svc.foregroundPackage();
            boolean reportable=Policy.SELF_PACKAGE.equals(fg)
                ||(whitelist!=null&&whitelist.contains(fg)
                    &&!AppPolicy.isHardBlocked(fg));
            d.put("foreground_package",
                fg.isEmpty()?"none":(reportable?fg:"other"));
            d.put("foreground_whitelisted",reportable
                &&!Policy.SELF_PACKAGE.equals(fg));
            List<AccessibilityWindowInfo> windows=null;
            try{ windows=svc.getWindows(); }catch(Exception ignored){}
            d.put("windows_total",windows==null?0:windows.size());
            int app=0,ime=0,focused=0;
            if(windows!=null) for(AccessibilityWindowInfo w:windows){
                try{
                    if(w.getType()==AccessibilityWindowInfo.TYPE_APPLICATION)
                        app++;
                    if(w.getType()==AccessibilityWindowInfo.TYPE_INPUT_METHOD)
                        ime++;
                    if(w.isFocused()||w.isActive()) focused++;
                }catch(Exception ignored){}
            }
            d.put("application_windows",app);
            d.put("input_method_windows",ime);
            d.put("focused_windows",focused);
        }catch(Exception ignored){}
        return d;
    }

    /**
     * Observe the foreground app. Caller (LeaseService) has already
     * verified signature, lease, replay, keyguard and whitelist policy
     * for expectedPackage. This method re-checks foreground package and
     * overlays and fails closed without returning any tree on mismatch.
     */
    public static ObserveResult observe(Context ctx,String expectedPackage,
                                        int offset,int limit,
                                        String snapshotId){
        ObserveResult r=new ObserveResult();
        HandsAccessibilityService svc=instance;
        if(svc==null){ r.error="accessibility_disabled"; return r; }
        List<AccessibilityNodeInfo> matchingRoots=new ArrayList<>();
        AccessibilityNodeInfo activeRoot=null;
        try{
            // Stable pagination: page the cached snapshot if asked.
            if(snapshotId!=null&&!snapshotId.isEmpty()){
                synchronized(HandsAccessibilityService.class){
                    if(cache!=null&&cache.id.equals(snapshotId)
                        &&cache.pkg.equals(expectedPackage)
                        &&cache.expiresAtMs>System.currentTimeMillis()){
                        r.json=pageJson(cache,offset,limit);
                        return r;
                    }
                }
                r.error="stale_snapshot"; return r;
            }

            JSONObject diag=new JSONObject();
            diag.put("expected_package",expectedPackage);
            r.diagnostics=diag;

            // Overlay fail-closed first (M2): windows==null, unknown
            // focused/overlay windows, hard-blocked windows and
            // non-bar SystemUI (heads-up banners) all block.
            String overlayError=svc.checkOverlays(expectedPackage);
            // Scan every interactive window, not only the active root:
            // Compose/WebView apps can put content in a sibling
            // application window while the active root is a bare shell.
            List<AccessibilityWindowInfo> windows=null;
            try{ windows=svc.getWindows(); }catch(Exception ignored){}
            diag.put("windows_total",windows==null?0:windows.size());
            int appWindows=0,imeWindows=0,focusedWindows=0;
            List<AccessibilityWindowInfo> matchingWindows=new ArrayList<>();
            if(windows!=null){
                for(AccessibilityWindowInfo w:windows){
                    AccessibilityNodeInfo root=null;
                    try{
                        int type=w.getType();
                        boolean focused=w.isFocused()||w.isActive();
                        if(type==AccessibilityWindowInfo.TYPE_APPLICATION)
                            appWindows++;
                        if(type==AccessibilityWindowInfo.TYPE_INPUT_METHOD)
                            imeWindows++;
                        if(focused) focusedWindows++;
                        root=w.getRoot();
                        String pkg=root==null||root.getPackageName()==null
                            ?"":root.getPackageName().toString();
                        if(expectedPackage.equals(pkg)){
                            matchingRoots.add(root);
                            matchingWindows.add(w);
                            root=null; // retained for collection
                        }
                    }catch(Exception ignored){
                    }finally{
                        if(root!=null) root.recycle();
                    }
                }
            }
            diag.put("application_windows",appWindows);
            diag.put("input_method_windows",imeWindows);
            diag.put("focused_windows",focusedWindows);
            diag.put("matching_windows",matchingRoots.size());
            if(overlayError!=null){ r.error=overlayError; return r; }

            activeRoot=svc.getRootInActiveWindow();
            String fg="";
            if(activeRoot!=null&&activeRoot.getPackageName()!=null)
                fg=activeRoot.getPackageName().toString();
            diag.put("foreground_package",
                fg.isEmpty()?"none":
                (expectedPackage.equals(fg)||Policy.SELF_PACKAGE.equals(fg)
                    ?fg:"other"));
            diag.put("active_root_present",activeRoot!=null);
            diag.put("active_root_child_count",
                activeRoot==null?0:activeRoot.getChildCount());
            if(AppPolicy.isHardBlocked(fg)&&!fg.isEmpty()){
                r.error="package_blocked"; return r;
            }
            if(!fg.isEmpty()&&!expectedPackage.equals(fg)){
                r.error="package_mismatch"; return r;
            }
            if(matchingRoots.isEmpty()){
                if(activeRoot==null){ r.error="no_active_window"; return r; }
                if(!expectedPackage.equals(fg)){
                    r.error="package_mismatch"; return r;
                }
                matchingRoots.add(activeRoot);
                activeRoot=null; // retained for collection
            }
            // Active/focused matching window first, then higher layer.
            List<Integer> order=new ArrayList<>();
            for(int i=0;i<matchingRoots.size();i++) order.add(i);
            final List<AccessibilityWindowInfo> mw=matchingWindows;
            order.sort((a,b)->{
                int scoreA=0,scoreB=0;
                if(a<mw.size()){
                    if(mw.get(a).isActive()) scoreA+=4;
                    if(mw.get(a).isFocused()) scoreA+=2;
                    scoreA+=Math.max(0,Math.min(1,mw.get(a).getLayer()));
                }
                if(b<mw.size()){
                    if(mw.get(b).isActive()) scoreB+=4;
                    if(mw.get(b).isFocused()) scoreB+=2;
                    scoreB+=Math.max(0,Math.min(1,mw.get(b).getLayer()));
                }
                return Integer.compare(scoreB,scoreA);
            });

            List<TreePruner.NodeData> nodes=new ArrayList<>();
            List<AccessibilityNodeInfo> refs=new ArrayList<>();
            int[] visited=new int[]{0};
            int[] nullChildren=new int[]{0};
            int windowIndex=0;
            for(int idx:order){
                AccessibilityNodeInfo root=matchingRoots.get(idx);
                try{ root.refresh(); }catch(Exception ignored){}
                collect(root,0,nodes,refs,visited,nullChildren,windowIndex);
                windowIndex++;
            }
            TreePruner.Result pruned=TreePruner.pruneWithDiagnostics(nodes);
            TreePruner.Diagnostics td=pruned.diagnostics;
            diag.put("raw_nodes",td.rawNodes);
            diag.put("visited_nodes",visited[0]);
            diag.put("null_children",nullChildren[0]);
            diag.put("kept_nodes",td.keptNodes);
            diag.put("invisible_nodes",td.invisibleNodes);
            diag.put("empty_bounds_nodes",td.emptyBoundsNodes);
            diag.put("no_signal_nodes",td.noSignalNodes);
            diag.put("duplicate_nodes",td.duplicateNodes);
            diag.put("text_nodes",td.textNodes);
            diag.put("clickable_nodes",td.clickableNodes);
            diag.put("editable_nodes",td.editableNodes);
            diag.put("webview_nodes",td.webViewNodes);
            diag.put("compose_like_nodes",td.composeLikeNodes);
            diag.put("view_id_nodes",td.viewIdNodes);
            diag.put("fallback_used",td.fallbackUsed);

            Snapshot snap=new Snapshot();
            snap.id=UUID.randomUUID().toString();
            snap.pkg=expectedPackage;
            snap.activity=expectedPackage.equals(svc.lastPackage)
                ?svc.lastActivity:"";
            snap.elements=pruned.elements;
            snap.nodes=refs;
            snap.roots=new ArrayList<>(matchingRoots);
            matchingRoots.clear(); // ownership moves to cache
            snap.diagnostics=diag;
            snap.hash=screenHash(pruned.elements);
            snap.expiresAtMs=System.currentTimeMillis()+60000;
            synchronized(HandsAccessibilityService.class){
                if(instance!=svc){
                    // Unbound while collecting: do not install or
                    // leak the new snapshot's nodes.
                    recycleSnapshot(snap);
                    r.error="accessibility_disabled"; return r;
                }
                if(cache!=null) retireSnapshotLocked(cache);
                cache=snap;
            }
            r.json=pageJson(snap,offset,limit);
            return r;
        }catch(Exception e){
            r.error="observe_failed"; return r;
        }finally{
            if(activeRoot!=null) activeRoot.recycle();
            for(AccessibilityNodeInfo root:matchingRoots){
                try{ root.recycle(); }catch(Exception ignored){}
            }
        }
    }

    /**
     * Fail closed if a system, permission, payment, store, installer
     * or hard-blocked window is present above/beside the expected app
     * (M2). Rules:
     * - getWindows() null/exception: overlay_check_failed.
     * - Input method tolerated by window TYPE only, never by package
     *   name (a "keyboard" package is not a keyboard).
     * - Own Stop overlay (self, non-application window) tolerated;
     *   self application window (MainActivity) blocks, so a screenshot
     *   can never capture pairing key/audit in split-screen.
     * - SystemUI tolerated only unfocused, TYPE_SYSTEM, narrow
     *   status/navigation bar bounds. Heads-up notification banners
     *   (unfocused SystemUI over app content) block.
     * - Any other overlay/system window (accessibility overlay,
     *   magnification overlay, or TYPE_SYSTEM from a non-SystemUI
     *   package: floating widgets/chat heads), focused or not,
     *   blocks screenshot/coordinate/element/type/global actions.
     *   AccessibilityWindowInfo has no application-overlay type;
     *   SYSTEM_ALERT_WINDOW windows surface as system windows.
     * - Focused unknown application window blocks. Unfocused unknown
     *   application window (split-screen/PiP) blocks strict actions
     *   (screenshot/coordinate/element: whole display or tap target
     *   could include it); tree observe tolerates it because only
     *   expected-package roots are read. Open_app passes its current
     *   foreground as allowedForeground.
     */
    private String checkOverlays(String expectedPackage){
        return checkOverlays(expectedPackage,null,false);
    }
    private String checkOverlays(String expectedPackage,
                                 String allowedForeground){
        return checkOverlays(expectedPackage,allowedForeground,false);
    }
    private String checkOverlays(String expectedPackage,
                                 String allowedForeground,
                                 boolean strictUnfocusedApplication){
        List<AccessibilityWindowInfo> windows;
        try{ windows=getWindows(); }
        catch(Exception e){ return "overlay_check_failed"; }
        if(windows==null) return "overlay_check_failed";
        for(AccessibilityWindowInfo w:windows){
            AccessibilityNodeInfo root=null;
            try{
                int type=w.getType();
                boolean focused=w.isFocused()||w.isActive();
                if(type==AccessibilityWindowInfo.TYPE_INPUT_METHOD)
                    continue;
                if(type==AccessibilityWindowInfo
                        .TYPE_SPLIT_SCREEN_DIVIDER)
                    continue;
                root=w.getRoot();
                String pkg="";
                if(root!=null&&root.getPackageName()!=null)
                    pkg=root.getPackageName().toString();
                if(pkg.isEmpty()){
                    if(focused||type==AccessibilityWindowInfo
                                .TYPE_ACCESSIBILITY_OVERLAY
                            ||type==AccessibilityWindowInfo
                                .TYPE_MAGNIFICATION_OVERLAY)
                        return "overlay_check_failed";
                    continue;
                }
                if(pkg.equals(expectedPackage)) continue;
                if(Policy.SELF_PACKAGE.equals(pkg)){
                    // Own floating Stop overlay reports as a
                    // non-application window; tolerate only that.
                    if(type!=AccessibilityWindowInfo.TYPE_APPLICATION)
                        continue;
                    if(pkg.equals(allowedForeground))
                        continue; // open_app leaving MainActivity
                    return "overlay_present";
                }
                if(allowedForeground!=null
                        &&pkg.equals(allowedForeground)
                        &&type==AccessibilityWindowInfo.TYPE_APPLICATION)
                    continue; // open_app leaving current foreground
                if(isSystemUiPackage(pkg)){
                    if(!focused&&type
                            ==AccessibilityWindowInfo.TYPE_SYSTEM
                            &&isNarrowSystemBar(w))
                        continue;
                    return "overlay_blocked";
                }
                if(AppPolicy.isHardBlocked(pkg))
                    return "overlay_blocked";
                if(isOverlayWindowType(type))
                    return "overlay_present";
                if(focused) return "overlay_present";
                if(strictUnfocusedApplication
                        &&type==AccessibilityWindowInfo.TYPE_APPLICATION)
                    return "overlay_present";
            }catch(Exception ignored){
                try{
                    if(w.isFocused()||w.isActive()
                            ||isOverlayWindowType(w.getType()))
                        return "overlay_check_failed";
                }catch(Exception ignored2){
                    return "overlay_check_failed";
                }
            }finally{
                if(root!=null) root.recycle();
            }
        }
        return null;
    }

    private static boolean isOverlayWindowType(int type){
        return type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            ||type==AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY
            ||type==AccessibilityWindowInfo.TYPE_SYSTEM;
    }

    private static boolean isSystemUiPackage(String pkg){
        return "com.android.systemui".equals(pkg)
            ||"com.samsung.android.systemui".equals(pkg);
    }

    /** Narrow anchored status/navigation bar, not a banner/dialog. */
    private boolean isNarrowSystemBar(AccessibilityWindowInfo w){
        try{
            Rect b=new Rect();
            w.getBoundsInScreen(b);
            if(b.isEmpty()) return false;
            int[] disp=displaySize();
            int dw=Math.max(1,disp[0]),dh=Math.max(1,disp[1]);
            int maxBarH=Math.max(120,dh*7/100);
            int maxBarW=Math.max(120,dw*7/100);
            boolean horizontal=b.height()<=maxBarH
                &&b.width()>=dw/2
                &&(b.top<=maxBarH/2||b.bottom>=dh-maxBarH/2);
            boolean vertical=b.width()<=maxBarW
                &&b.height()>=dh/2
                &&(b.left<=maxBarW/2||b.right>=dw-maxBarW/2);
            return horizontal||vertical;
        }catch(Exception e){ return false; }
    }

    private static final int MAX_VISITED=5000;
    private static final int MAX_DEPTH=40;

    /** Caller holds class lock, or exclusively owns snap. Once only. */
    private static void recycleSnapshot(Snapshot snap){
        if(snap==null||snap.recycled) return;
        snap.recycled=true;
        Set<AccessibilityNodeInfo> done=
            Collections.newSetFromMap(new IdentityHashMap<>());
        if(snap.nodes!=null) for(AccessibilityNodeInfo n:snap.nodes){
            if(n!=null&&done.add(n)){
                try{ n.recycle(); }catch(Exception ignored){}
            }
        }
        if(snap.roots!=null) for(AccessibilityNodeInfo n:snap.roots){
            if(n!=null&&done.add(n)){
                try{ n.recycle(); }catch(Exception ignored){}
            }
        }
        snap.nodes=null; snap.roots=null;
    }

    private static void collect(AccessibilityNodeInfo node,int depth,
                                List<TreePruner.NodeData> out,
                                List<AccessibilityNodeInfo> refs,int[] visited,
                                int[] nullChildren,int windowIndex){
        if(node==null||depth>MAX_DEPTH||visited[0]>=MAX_VISITED) return;
        visited[0]++;
        TreePruner.NodeData n=new TreePruner.NodeData();
        n.windowIndex=windowIndex;
        n.className=str(node.getClassName());
        n.text=str(node.getText());
        n.contentDescription=str(node.getContentDescription());
        n.hint=str(node.getHintText());
        n.stateDescription=str(node.getStateDescription());
        n.paneTitle=str(node.getPaneTitle());
        n.tooltip=str(node.getTooltipText());
        n.viewId=node.getViewIdResourceName()==null?"":node.getViewIdResourceName();
        Rect bounds=new Rect();
        node.getBoundsInScreen(bounds);
        if(bounds.isEmpty()){
            Rect parent=new Rect();
            node.getBoundsInParent(parent);
            if(!parent.isEmpty()){
                bounds=parent;
                n.boundsFallback=true;
            }
        }
        n.left=bounds.left; n.top=bounds.top;
        n.right=bounds.right; n.bottom=bounds.bottom;
        n.visible=node.isVisibleToUser();
        n.clickable=node.isClickable();
        n.longClickable=node.isLongClickable();
        n.enabled=node.isEnabled();
        n.checked=node.isChecked();
        n.selected=node.isSelected();
        n.focused=node.isFocused();
        n.scrollable=node.isScrollable();
        n.password=node.isPassword();
        n.editable=node.isEditable();
        out.add(n); refs.add(node);
        int children=node.getChildCount();
        for(int i=0;i<children;i++){
            AccessibilityNodeInfo child=null;
            try{ child=node.getChild(i); }catch(Exception ignored){}
            if(child==null){ nullChildren[0]++; continue; }
            collect(child,depth+1,out,refs,visited,nullChildren,windowIndex);
        }
    }

    private static String str(CharSequence cs){
        return cs==null?"":cs.toString();
    }

    private static String screenHash(List<TreePruner.Element> elements){
        try{
            MessageDigest md=MessageDigest.getInstance("SHA-256");
            for(TreePruner.Element e:elements){
                String line=e.role+"|"+e.text+"|"+e.contentDescription+"|"
                    +e.bounds[0]+","+e.bounds[1]+","+e.bounds[2]+","+e.bounds[3]+"\n";
                md.update(line.getBytes(StandardCharsets.UTF_8));
            }
            byte[] h=md.digest();
            StringBuilder b=new StringBuilder();
            for(int i=0;i<8;i++) b.append(String.format("%02x",h[i]));
            return b.toString();
        }catch(Exception e){ return ""; }
    }

    private static final int MAX_RESPONSE_BYTES=120000;

    private static JSONObject pageJson(Snapshot snap,int offset,int limit)
            throws Exception{
        TreePruner.Page page=TreePruner.page(snap.elements,offset,limit);
        JSONObject o=new JSONObject();
        o.put("ok",true); o.put("action","observe"); o.put("phase",2);
        o.put("snapshot_id",snap.id);
        o.put("package",snap.pkg);
        o.put("activity",snap.activity);
        o.put("screen_hash",snap.hash);
        o.put("total_elements",page.total);
        o.put("offset",page.offset);
        JSONArray els=new JSONArray();
        for(TreePruner.Element e:page.elements) els.put(elementJson(e));
        // Response-size cap: drop from the end, report honestly.
        while(els.length()>0
            &&els.toString().getBytes(StandardCharsets.UTF_8).length>MAX_RESPONSE_BYTES){
            els.remove(els.length()-1);
        }
        int returned=els.length();
        boolean truncated=page.truncated||returned<page.elements.size();
        o.put("elements",els);
        o.put("returned",returned);
        o.put("truncated",truncated);
        if(truncated) o.put("next_offset",page.offset+returned);
        else o.put("next_offset",JSONObject.NULL);
        o.put("read_only",true);
        if(snap.diagnostics!=null) o.put("diagnostics",snap.diagnostics);
        return o;
    }

    private static JSONObject elementJson(TreePruner.Element e) throws Exception{
        JSONObject o=new JSONObject();
        o.put("id","e"+(e.index+1));
        o.put("role",e.role);
        o.put("class_name",e.className);
        o.put("text",e.text);
        o.put("content_description",e.contentDescription);
        o.put("hint",e.hint);
        o.put("state_description",e.stateDescription);
        o.put("view_id",e.viewId);
        o.put("pane_title",e.paneTitle);
        o.put("tooltip",e.tooltip);
        o.put("window_index",e.windowIndex);
        o.put("bounds_fallback",e.boundsFallback);
        o.put("bounds",new JSONArray(Arrays.asList(
            e.bounds[0],e.bounds[1],e.bounds[2],e.bounds[3])));
        o.put("clickable",e.clickable);
        o.put("long_clickable",e.longClickable);
        o.put("enabled",e.enabled);
        o.put("checked",e.checked);
        o.put("selected",e.selected);
        o.put("focused",e.focused);
        o.put("scrollable",e.scrollable);
        o.put("password",e.password);
        o.put("editable",e.editable);
        o.put("redacted",e.redacted);
        if(e.redacted)
            o.put("redaction_reasons",new JSONArray(e.redactionReasons));
        return o;
    }


    // ---- Phase 1 bounded actions ----
    public static volatile int leaseGeneration=0;
    public static volatile java.util.function.BooleanSupplier leaseActive;

    private String foregroundPackage(){
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if(root==null) return "";
        try{
            CharSequence p=root.getPackageName();
            return p==null?"":p.toString();
        }finally{ root.recycle(); }
    }

    /** Acquire a reference; caller must releaseSnapshot (M8). */
    private Snapshot requireSnapshot(Policy.Envelope e,String[] err){
        synchronized(HandsAccessibilityService.class){
            if(cache==null||!cache.id.equals(e.snapshotId)
                ||cache.expiresAtMs<=System.currentTimeMillis()){
                err[0]="stale_snapshot"; return null;
            }
            if(!cache.pkg.equals(e.expectedPackage)){
                err[0]="package_mismatch"; return null;
            }
            cache.refs++;
            return cache;
        }
    }

    private TreePruner.Element findElement(Snapshot snap,String elementId){
        try{
            int idx=Integer.parseInt(elementId.substring(1))-1;
            if(idx<0||idx>=snap.elements.size()) return null;
            return snap.elements.get(idx);
        }catch(Exception ex){ return null; }
    }

    private JSONObject actionResult(Policy.Envelope e,boolean performed,
                                    String detail) throws Exception{
        SystemClock.sleep(350);
        String after=foregroundPackage();
        JSONObject o=new JSONObject();
        o.put("ok",true); o.put("action",e.action); o.put("phase",2);
        o.put("action_performed",performed);
        o.put("expected_package",e.expectedPackage);
        o.put("foreground_package_after",after);
        o.put("package_match_after",e.expectedPackage.equals(after));
        if(detail!=null&&!detail.isEmpty()) o.put("detail",detail);
        if(AppPolicy.isHardBlocked(after)&&!after.isEmpty()){
            o.put("ok",false); o.put("error","foreground_blocked_after");
        }
        return o;
    }

    /** Execute a bounded action. Policy/lease/signature already verified. */
    public static ObserveResult perform(Context ctx,Policy.Envelope e){
        ObserveResult r=new ObserveResult();
        HandsAccessibilityService svc=instance;
        if(svc==null){ r.error="accessibility_disabled"; return r; }
        int gen=leaseGeneration;
        try{
            switch(e.action){
                case "open_app": return svc.doOpenApp(ctx,e,gen);
                case "back": case "home": return svc.doGlobal(e,gen);
                case "wait_for_text": return svc.doWait(ctx,e,gen);
                case "tap_element": case "long_press_element":
                case "set_text": case "ime_action":
                case "scroll": case "swipe":
                    return svc.doSnapshotAction(ctx,e,gen);
                case "screenshot": return svc.doScreenshot(e,gen);
                case "tap_at": case "long_press_at":
                    return svc.doCoordinateAction(e,gen);
                case "type_text": return svc.doTypeText(e,gen);
                default: r.error="action_denied"; return r;
            }
        }catch(Exception ex){
            r.error="action_failed"; return r;
        }
    }

    private boolean leaseStillActive(int gen){
        return gen==leaseGeneration
            &&(leaseActive==null||leaseActive.getAsBoolean());
    }

    private ObserveResult doOpenApp(Context ctx,Policy.Envelope e,int gen)
            throws Exception{
        ObserveResult r=new ObserveResult();
        String fg=foregroundPackage();
        // Reject hard-blocked foreground (M3), explicitly allowing
        // empty (just unlocked), self MainActivity and the home
        // launcher as the place open_app launches away from.
        boolean allowedFg=fg.isEmpty()
            ||Policy.SELF_PACKAGE.equals(fg)
            ||fg.equals(launcherPackage(ctx))
            ||e.expectedPackage.equals(fg);
        if(!allowedFg&&AppPolicy.isHardBlocked(fg)){
            r.error="package_blocked"; return r;
        }
        // Do not suppress overlay_present: a focused unknown window
        // or any application overlay blocks. Current foreground
        // application window itself is allowed (leaving it), but
        // hard-blocked windows/overlays still block via checkOverlays.
        String overlay=checkOverlays(e.expectedPackage,fg);
        if(overlay!=null){ r.error=overlay; return r; }
        Intent launch=ctx.getPackageManager()
            .getLaunchIntentForPackage(e.expectedPackage);
        if(launch==null){ r.error="app_not_installed"; return r; }
        if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
        // Screen is about to change (or launch may partially fail):
        // screenshot/tree snapshots are stale either way (M1).
        invalidateSnapshots();
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(launch);
        SystemClock.sleep(800);
        r.json=actionResult(e,true,"launched");
        return r;
    }

    private String launcherPackage(Context ctx){
        try{
            Intent home=new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri=ctx.getPackageManager()
                .resolveActivity(home,
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            if(ri!=null&&ri.activityInfo!=null)
                return ri.activityInfo.packageName;
        }catch(Exception ignored){}
        return "";
    }

    private ObserveResult doGlobal(Policy.Envelope e,int gen) throws Exception{
        ObserveResult r=new ObserveResult();
        String fg=foregroundPackage();
        if(AppPolicy.isHardBlocked(fg)){ r.error="package_blocked"; return r; }
        if(!e.expectedPackage.equals(fg)){ r.error="package_mismatch"; return r; }
        String overlay=checkOverlays(e.expectedPackage);
        if(overlay!=null){ r.error=overlay; return r; }
        if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
        boolean ok=performGlobalAction("back".equals(e.action)
            ?GLOBAL_ACTION_BACK:GLOBAL_ACTION_HOME);
        invalidateSnapshots();
        if(!ok){ r.error="action_failed"; return r; }
        r.json=actionResult(e,true,"");
        return r;
    }

    private ObserveResult doWait(Context ctx,Policy.Envelope e,int gen)
            throws Exception{
        ObserveResult r=new ObserveResult();
        long start=SystemClock.elapsedRealtime();
        long deadline=start+e.timeoutMs;
        String needle=e.text.toLowerCase(Locale.ROOT);
        while(true){
            if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
            ObserveResult obs=observe(ctx,e.expectedPackage,0,
                TreePruner.DEFAULT_LIMIT,"");
            if(obs.error!=null){ r.error=obs.error; return r; }
            JSONArray els=obs.json.optJSONArray("elements");
            boolean found=false;
            if(els!=null) for(int i=0;i<els.length();i++){
                JSONObject el=els.optJSONObject(i);
                if(el==null) continue;
                String hay=(el.optString("text")+" "
                    +el.optString("content_description")).toLowerCase(Locale.ROOT);
                if(hay.contains(needle)){ found=true; break; }
            }
            long elapsed=SystemClock.elapsedRealtime()-start;
            if(found){
                obs.json.put("action","wait_for_text");
                obs.json.put("found",true);
                obs.json.put("elapsed_ms",elapsed);
                r.json=obs.json; return r;
            }
            if(SystemClock.elapsedRealtime()>=deadline){
                JSONObject o=new JSONObject();
                o.put("ok",true); o.put("action","wait_for_text");
                o.put("phase",2); o.put("found",false);
                o.put("elapsed_ms",elapsed);
                o.put("package",e.expectedPackage);
                o.put("snapshot_id",obs.json.optString("snapshot_id"));
                r.json=o; return r;
            }
            SystemClock.sleep(400);
        }
    }

    private ObserveResult doSnapshotAction(Context ctx,Policy.Envelope e,int gen)
            throws Exception{
        ObserveResult r=new ObserveResult();
        String[] err=new String[1];
        Snapshot snap=requireSnapshot(e,err);
        if(snap==null){ r.error=err[0]; return r; }
        boolean ok=false;
        boolean whatsappSend=false;
        boolean actionAttempted=false;
        boolean snapReleased=false;
        JSONObject swipeDiag=null;
        try{
            String fg=foregroundPackage();
            if(AppPolicy.isHardBlocked(fg)){ r.error="package_blocked"; return r; }
            if(!e.expectedPackage.equals(fg)){ r.error="package_mismatch"; return r; }
            String overlay=checkOverlays(e.expectedPackage,null,true);
            if(overlay!=null){ r.error=overlay; return r; }
            if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }

            TreePruner.Element el=e.element.isEmpty()?null:findElement(snap,e.element);
            if(!e.element.isEmpty()&&el==null){ r.error="element_not_found"; return r; }
            AccessibilityNodeInfo node=null;
            if(el!=null&&snap.nodes!=null&&el.sourceIndex<snap.nodes.size())
                node=snap.nodes.get(el.sourceIndex);

            // Consequential defence: label/resource of target element.
            if(el!=null){
                String label=(el.text+" "+el.contentDescription+" "+el.hint).trim();
                // WhatsApp guardrails: group-admin/bulk blocked even
                // approved; send needs approval (consequential gate)
                // and counts against the daily cap. IME enter in
                // WhatsApp can send, so it is treated as a send.
                if(WhatsAppPolicy.isWhatsApp(e.expectedPackage)){
                    if(WhatsAppPolicy.isGroupAdminAction(label,el.viewId)){
                        r.error=WhatsAppPolicy.ERROR_GUARDRAIL; return r;
                    }
                    whatsappSend=("tap_element".equals(e.action)
                            &&WhatsAppPolicy.isSendAction(label,el.viewId))
                        ||"ime_action".equals(e.action);
                    if(whatsappSend&&e.approved
                            &&State.whatsappCapReached(ctx)){
                        r.error=WhatsAppPolicy.ERROR_DAILY_CAP; return r;
                    }
                }
                boolean consequential=Consequential.isConsequential(label,el.viewId);
                if(whatsappSend) consequential=true;
                if("ime_action".equals(e.action)
                    &&label.toLowerCase(Locale.ROOT).contains("submit"))
                    consequential=true;
                if(consequential&&!e.approved){
                    r.error="approval_required"; return r;
                }
                if(el.password||Consequential.isSecretField(label,el.hint,el.viewId)){
                    if("set_text".equals(e.action)||"ime_action".equals(e.action)){
                        r.error="secret_field_denied"; return r;
                    }
                }
            }

            switch(e.action){
                case "tap_element":
                    actionAttempted=true;
                    ok=clickNode(node,false); break;
                case "long_press_element":
                    actionAttempted=true;
                    ok=clickNode(node,true); break;
                case "set_text": {
                    if(node==null||!node.isEditable()){
                        r.error="element_not_editable"; return r;
                    }
                    if(node.isPassword()){ r.error="secret_field_denied"; return r; }
                    Bundle args=new Bundle();
                    args.putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        e.text);
                    actionAttempted=true;
                    ok=node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args);
                    break;
                }
                case "ime_action": {
                    if(node==null){ r.error="element_not_found"; return r; }
                    actionAttempted=true;
                    ok=node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                    break;
                }
                case "scroll": {
                    AccessibilityNodeInfo target=node;
                    if(target==null) target=findScrollable(snap);
                    if(target==null){ r.error="no_scrollable_element"; return r; }
                    boolean forward=Arrays.asList("forward","down","right")
                        .contains(e.direction);
                    actionAttempted=true;
                    ok=target.performAction(forward
                        ?AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        :AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                    break;
                }
                case "swipe": {
                    // Consequential check at BOTH swipe points, with
                    // hint: "slide to confirm/pay/delete" starts on
                    // the consequential element (M6).
                    for(TreePruner.Element cand:snap.elements){
                        boolean atPoint=
                            pointInNormalized(cand,e.x1,e.y1)
                            ||pointInNormalized(cand,e.x2,e.y2);
                        if(atPoint
                            &&WhatsAppPolicy.isWhatsApp(e.expectedPackage)
                            &&WhatsAppPolicy.isGroupAdminAction(
                                cand.text+" "+cand.contentDescription
                                    +" "+cand.hint,cand.viewId)){
                            r.error=WhatsAppPolicy.ERROR_GUARDRAIL;
                            return r;
                        }
                        if(atPoint
                            &&Consequential.isConsequential(
                                cand.text+" "+cand.contentDescription
                                    +" "+cand.hint,cand.viewId)
                            &&!e.approved){
                            r.error="approval_required"; return r;
                        }
                    }
                    // Gesture wait must not hold the snapshot
                    // reference (M8): coordinates are already known.
                    releaseSnapshot(snap); snapReleased=true;
                    actionAttempted=true;
                    ok=dispatchSwipe(e);
                    break;
                }
                default: r.error="action_denied"; return r;
            }
        }finally{
            // Screenshot + tree snapshots stale after any attempted
            // snapshot action, success or failure (M1). Release after
            // invalidation so deferred recycle can run (M8).
            if(actionAttempted) invalidateSnapshots();
            if(!snapReleased) releaseSnapshot(snap);
        }
        if(ok&&whatsappSend&&e.approved)
            State.recordWhatsAppSend(ctx);
        if("swipe".equals(e.action)&&actionAttempted){
            swipeDiag=new JSONObject();
            swipeDiag.put("overlay_removed",swipeOverlayRemoved);
            swipeDiag.put("overlay_remove_wait_ms",
                swipeOverlayRemoveWaitMs);
            r.diagnostics=swipeDiag;
        }
        if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
        if(!ok){ r.error="action_failed"; return r; }
        r.json=actionResult(e,true,"");
        if(swipeDiag!=null) r.json.put("diagnostics",swipeDiag);
        return r;
    }

    private boolean pointInNormalized(TreePruner.Element el,int nx,int ny){
        // Bounds are screen pixels; normalise against real display.
        int[] disp=displaySize();
        int px=nx*Math.max(1,disp[0]-1)/1000;
        int py=ny*Math.max(1,disp[1]-1)/1000;
        return px>=el.bounds[0]&&px<=el.bounds[2]
            &&py>=el.bounds[1]&&py<=el.bounds[3];
    }

    private volatile boolean swipeOverlayRemoved;
    private volatile long swipeOverlayRemoveWaitMs;

    private boolean dispatchSwipe(Policy.Envelope e){
        int[] disp=displaySize();
        Path path=new Path();
        path.moveTo(e.x1*Math.max(1,disp[0]-1)/1000f,
                    e.y1*Math.max(1,disp[1]-1)/1000f);
        path.lineTo(e.x2*Math.max(1,disp[0]-1)/1000f,
                    e.y2*Math.max(1,disp[1]-1)/1000f);
        GestureDescription gesture=new GestureDescription.Builder()
            .setDisplayId(Display.DEFAULT_DISPLAY)
            .addStroke(new GestureDescription.StrokeDescription(
                path,0,e.durationMs,false))
            .build();
        final boolean[] done=new boolean[1];
        final boolean[] result=new boolean[1];
        // Fully remove Stop overlay and wait frames before dispatch
        // (v0.3.4); restore after callback/failure in finally.
        // Notification/in-app Stop remain available throughout.
        long removeStart=SystemClock.elapsedRealtime();
        boolean overlayRemoved=false;
        try{
        overlayRemoved=LeaseService.removeOverlayForGesture();
        swipeOverlayRemoveWaitMs=
            SystemClock.elapsedRealtime()-removeStart;
        boolean dispatched=dispatchGesture(gesture,
            new GestureResultCallback(){
                @Override public void onCompleted(GestureDescription g){
                    synchronized(done){ result[0]=true; done[0]=true; done.notifyAll(); }
                }
                @Override public void onCancelled(GestureDescription g){
                    synchronized(done){ result[0]=false; done[0]=true; done.notifyAll(); }
                }
            },new Handler(Looper.getMainLooper()));
        if(!dispatched) return false;
        synchronized(done){
            long deadline=SystemClock.elapsedRealtime()+3000;
            while(!done[0]){
                long wait=deadline-SystemClock.elapsedRealtime();
                if(wait<=0) break;
                try{ done.wait(wait); }catch(InterruptedException ex){ break; }
            }
        }
        return done[0]&&result[0];
        }finally{
            swipeOverlayRemoved=overlayRemoved;
            LeaseService.restoreOverlayAfterGesture();
        }
    }

    private AccessibilityNodeInfo findScrollable(Snapshot snap){
        if(snap.nodes==null) return null;
        for(TreePruner.Element el:snap.elements){
            if(el.scrollable&&el.sourceIndex<snap.nodes.size())
                return snap.nodes.get(el.sourceIndex);
        }
        return null;
    }

    private boolean clickNode(AccessibilityNodeInfo node,boolean longPress){
        AccessibilityNodeInfo cur=node;
        for(int depth=0;cur!=null&&depth<6;depth++){
            boolean can=longPress?cur.isLongClickable():cur.isClickable();
            if(can){
                boolean ok=cur.performAction(longPress
                    ?AccessibilityNodeInfo.ACTION_LONG_CLICK
                    :AccessibilityNodeInfo.ACTION_CLICK);
                // Parent wrappers are ours to recycle; node is owned
                // by the snapshot and must not be recycled here.
                if(cur!=node) cur.recycle();
                return ok;
            }
            AccessibilityNodeInfo parent=cur.getParent();
            if(cur!=node) cur.recycle();
            cur=parent;
        }
        if(cur!=null&&cur!=node) cur.recycle();
        return false;
    }

    // ---- Phase 2 screenshot perception ----
    private ObserveResult doScreenshot(Policy.Envelope e,int gen)
            throws Exception{
        ObserveResult r=new ObserveResult();
        String fg=foregroundPackage();
        if(AppPolicy.isHardBlocked(fg)&&!fg.isEmpty()){
            r.error="package_blocked"; return r; }
        if(!e.expectedPackage.equals(fg)){
            r.error="package_mismatch"; return r; }
        // Overlay fail-closed. Own Stop overlay and keyboard window
        // (by type) tolerated; heads-up banners, focused system /
        // permission / payment / store / hard-blocked windows and any
        // application overlay fail (M2).
        String overlay=checkOverlays(e.expectedPackage,null,true);
        if(overlay!=null){ r.error=overlay; return r; }
        if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }

        final CountDownLatch latch=new CountDownLatch(1);
        final ScreenshotResult[] result=new ScreenshotResult[1];
        final int[] failure=new int[]{-1};
        final boolean[] abandoned=new boolean[1];
        final Object resultLock=new Object();
        // Main executor: no per-shot executor to leak/shut down under
        // a late callback. Late success after timeout closes its
        // HardwareBuffer immediately (minor m3).
        takeScreenshot(Display.DEFAULT_DISPLAY,getMainExecutor(),
            new TakeScreenshotCallback(){
                @Override public void onSuccess(ScreenshotResult shot){
                    synchronized(resultLock){
                        if(abandoned[0]){
                            try{ shot.getHardwareBuffer().close(); }
                            catch(Exception ignored){}
                        }else{
                            result[0]=shot;
                        }
                    }
                    latch.countDown();
                }
                @Override public void onFailure(int errorCode){
                    synchronized(resultLock){
                        if(!abandoned[0]) failure[0]=errorCode;
                    }
                    latch.countDown();
                }
            });
        if(!latch.await(5,TimeUnit.SECONDS)){
            synchronized(resultLock){
                abandoned[0]=true;
                if(result[0]!=null){
                    try{ result[0].getHardwareBuffer().close(); }
                    catch(Exception ignored){}
                    result[0]=null;
                }
            }
            r.error="screenshot_timeout"; return r;
        }
        if(failure[0]!=-1){
            r.error=failure[0]
                ==ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
                ?"screenshot_rate_limited"
                :failure[0]==ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                ?"screenshot_secure_window":"screenshot_failed";
            JSONObject d=new JSONObject();
            d.put("screenshot_error_code",failure[0]);
            r.diagnostics=d;
            return r;
        }
        if(result[0]==null){ r.error="screenshot_failed"; return r; }

        Bitmap bitmap=null,scaled=null;
        HardwareBuffer buffer=result[0].getHardwareBuffer();
        try{
            if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
            // Foreground/overlays may have changed during capture:
            // recheck before encoding/returning any pixels (M2).
            String after=foregroundPackage();
            if(!e.expectedPackage.equals(after)){
                r.error="package_mismatch"; return r; }
            String overlayAfter=checkOverlays(e.expectedPackage,null,true);
            if(overlayAfter!=null){ r.error=overlayAfter; return r; }

            Bitmap hw=Bitmap.wrapHardwareBuffer(buffer,
                result[0].getColorSpace());
            if(hw==null){ r.error="screenshot_failed"; return r; }
            bitmap=hw.copy(Bitmap.Config.ARGB_8888,false);
            hw.recycle();
            if(bitmap==null){ r.error="screenshot_failed"; return r; }
            int[] baseDims=Phase2Policy.scaledDimensions(
                bitmap.getWidth(),bitmap.getHeight(),
                Phase2Policy.SCREENSHOT_MAX_WIDTH);
            // Compress under response cap: quality steps, then shrink
            // from original dimensions (no chained rounding drift).
            byte[] jpeg=null; String b64=null;
            Bitmap work=bitmap;
            int[] qualities={Phase2Policy.SCREENSHOT_JPEG_QUALITY,65,50,35};
            for(int attempt=0;attempt<3&&b64==null;attempt++){
                int targetW=baseDims[0];
                for(int i=0;i<attempt;i++)
                    targetW=Math.max(320,targetW*3/4);
                int targetH=Math.max(1,(int)Math.round(
                    (double)bitmap.getHeight()*targetW
                        /Math.max(1,bitmap.getWidth())));
                if(targetW==bitmap.getWidth()
                        &&targetH==bitmap.getHeight()){
                    if(scaled!=null){ scaled.recycle(); scaled=null; }
                    work=bitmap;
                }else{
                    Bitmap next=Bitmap.createScaledBitmap(
                        bitmap,targetW,targetH,true);
                    if(scaled!=null) scaled.recycle();
                    scaled=next; work=scaled;
                }
                for(int q:qualities){
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    work.compress(Bitmap.CompressFormat.JPEG,q,out);
                    jpeg=out.toByteArray();
                    String cand=Base64.encodeToString(jpeg,Base64.NO_WRAP);
                    if(Phase2Policy.screenshotResponseFits(cand.length())){
                        b64=cand; break;
                    }
                }
            }
            if(b64==null){ r.error="screenshot_too_large"; return r; }
            String hash=bytesHash(jpeg);
            ShotSnapshot snap=new ShotSnapshot();
            snap.id=UUID.randomUUID().toString();
            snap.pkg=e.expectedPackage;
            snap.width=work.getWidth(); snap.height=work.getHeight();
            snap.rawWidth=bitmap.getWidth();
            snap.rawHeight=bitmap.getHeight();
            snap.hash=hash; snap.takenAtMs=System.currentTimeMillis();
            synchronized(HandsAccessibilityService.class){ shotCache=snap; }
            JSONObject o=new JSONObject();
            o.put("ok",true); o.put("action","screenshot"); o.put("phase",2);
            o.put("snapshot_id",snap.id);
            o.put("package",snap.pkg);
            o.put("width",snap.width); o.put("height",snap.height);
            o.put("raw_width",snap.rawWidth);
            o.put("raw_height",snap.rawHeight);
            int[] dispNow=displaySize();
            o.put("display_width",dispNow[0]);
            o.put("display_height",dispNow[1]);
            o.put("screen_hash",hash);
            o.put("timestamp_ms",snap.takenAtMs);
            o.put("format","jpeg");
            o.put("image_base64",b64);
            r.json=o; return r;
        }finally{
            if(scaled!=null) scaled.recycle();
            if(bitmap!=null) bitmap.recycle();
            if(buffer!=null) buffer.close();
        }
    }

    private static String bytesHash(byte[] bytes){
        try{
            byte[] h=MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder b=new StringBuilder();
            for(int i=0;i<8;i++) b.append(String.format("%02x",h[i]));
            return b.toString();
        }catch(Exception e){ return ""; }
    }

    // ---- Phase 2 coordinate gestures bound to screenshot snapshot ----
    private ObserveResult doCoordinateAction(Policy.Envelope e,int gen)
            throws Exception{
        ObserveResult r=new ObserveResult();
        ShotSnapshot snap;
        synchronized(HandsAccessibilityService.class){ snap=shotCache; }
        if(snap==null||!snap.id.equals(e.snapshotId)
                ||!Phase2Policy.screenshotSnapshotFresh(snap.takenAtMs,
                    System.currentTimeMillis())){
            r.error="stale_snapshot"; return r; }
        if(!snap.pkg.equals(e.expectedPackage)){
            r.error="package_mismatch"; return r; }
        // WhatsApp guardrails on the signed coordinate label.
        boolean whatsappSend=WhatsAppPolicy.isWhatsApp(e.expectedPackage)
            &&"tap_at".equals(e.action)
            &&WhatsAppPolicy.isSendAction(e.label,"");
        if(WhatsAppPolicy.isWhatsApp(e.expectedPackage)
                &&WhatsAppPolicy.isGroupAdminAction(e.label,"")){
            r.error=WhatsAppPolicy.ERROR_GUARDRAIL; return r; }
        // Approval defence repeated phone-side (Policy also checks).
        if((Phase2Policy.requiresApproval(e.label,e.consequential)
                ||whatsappSend)
                &&!e.approved){
            r.error="approval_required"; return r; }
        if(whatsappSend&&State.whatsappCapReached(this)){
            r.error=WhatsAppPolicy.ERROR_DAILY_CAP; return r; }
        String fg=foregroundPackage();
        if(AppPolicy.isHardBlocked(fg)&&!fg.isEmpty()){
            r.error="package_blocked"; return r; }
        if(!e.expectedPackage.equals(fg)){
            r.error="package_mismatch"; return r; }
        String overlay=checkOverlays(e.expectedPackage,null,true);
        if(overlay!=null){ r.error=overlay; return r; }
        if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
        int[] disp=displaySize();
        if(!Phase2Policy.orientationMatches(snap.width,snap.height,
                disp[0],disp[1])){
            r.error="stale_snapshot"; return r; }
        int px,py;
        if("pixel".equals(e.coordinateSpace)){
            int[] pt=Phase2Policy.mapScreenshotPixel(e.x,e.y,
                snap.width,snap.height,disp[0],disp[1]);
            if(pt==null){ r.error="coordinate_out_of_bounds"; return r; }
            px=pt[0]; py=pt[1];
        }else{
            int[] pt=Phase2Policy.normalizedToPixel(e.x,e.y,
                disp[0],disp[1]);
            if(pt==null){ r.error="coordinate_out_of_bounds"; return r; }
            px=pt[0]; py=pt[1];
        }
        int duration=Phase2Policy.effectiveGestureDuration(
            e.action,e.durationMs);
        GestureOutcome gesture=dispatchPointGesture(px,py,
            disp[0],disp[1],duration);
        // Screen may have changed: screenshot and tree snapshots are
        // stale after any attempted coordinate action (M1).
        invalidateSnapshots();
        JSONObject diag=new JSONObject();
        diag.put("requested_x",e.x); diag.put("requested_y",e.y);
        diag.put("coordinate_space",e.coordinateSpace);
        diag.put("screenshot_width",snap.width);
        diag.put("screenshot_height",snap.height);
        diag.put("screenshot_raw_width",snap.rawWidth);
        diag.put("screenshot_raw_height",snap.rawHeight);
        diag.put("display_width",disp[0]);
        diag.put("display_height",disp[1]);
        diag.put("actual_x",px); diag.put("actual_y",py);
        diag.put("requested_duration_ms",e.durationMs);
        diag.put("effective_duration_ms",duration);
        diag.put("gesture_dispatched",gesture.dispatched);
        diag.put("gesture_callback",gesture.callback);
        diag.put("gesture_outcome",Phase2Policy.gestureOutcome(
            gesture.dispatched,gesture.callback));
        diag.put("gesture_elapsed_ms",gesture.elapsedMs);
        diag.put("stroke_points",gesture.strokePoints);
        diag.put("micro_move_px",Phase2Policy.TAP_MICRO_MOVE_PX);
        diag.put("overlay_removed",gesture.overlayRemoved);
        diag.put("overlay_remove_wait_ms",
            gesture.overlayRemoveWaitMs);
        diag.put("dispatch_on_main_thread",true);
        r.diagnostics=diag;
        if(gesture.completed()&&whatsappSend&&e.approved)
            State.recordWhatsAppSend(this);
        if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
        if(!gesture.completed()){ r.error="action_failed"; return r; }
        r.json=actionResult(e,true,e.label.isEmpty()?"":"label:"+e.label);
        r.json.put("diagnostics",diag);
        return r;
    }

    /** Full display size matching takeScreenshot(DEFAULT_DISPLAY),
     *  including system bars (M4). DisplayMetrics height excludes
     *  bars and systematically offset coordinate taps upward. */
    private int[] displaySize(){
        // Real display pixels: the coordinate space dispatchGesture
        // and takeScreenshot both use. getMaximumWindowMetrics is a
        // window-size bound and can exclude system-bar areas, which
        // would scale every tap toward the top of the screen.
        try{
            android.hardware.display.DisplayManager dmgr=
                getSystemService(
                    android.hardware.display.DisplayManager.class);
            if(dmgr!=null){
                Display display=dmgr.getDisplay(
                    Display.DEFAULT_DISPLAY);
                if(display!=null){
                    android.util.DisplayMetrics real=
                        new android.util.DisplayMetrics();
                    display.getRealMetrics(real);
                    if(real.widthPixels>0&&real.heightPixels>0)
                        return new int[]{real.widthPixels,
                            real.heightPixels};
                }
            }
        }catch(Exception ignored){}
        try{
            android.view.WindowManager wm=
                getSystemService(android.view.WindowManager.class);
            if(wm!=null){
                Rect b=wm.getMaximumWindowMetrics().getBounds();
                if(b.width()>0&&b.height()>0)
                    return new int[]{b.width(),b.height()};
            }
        }catch(Exception ignored){}
        android.util.DisplayMetrics dm=
            getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels,dm.heightPixels};
    }

    private static final class GestureOutcome {
        boolean dispatched;
        String callback="none";
        long elapsedMs;
        int strokePoints;
        boolean overlayRemoved;
        long overlayRemoveWaitMs;
        boolean completed(){
            return dispatched&&"completed".equals(callback);
        }
    }

    private GestureOutcome dispatchPointGesture(int px,int py,
            int dispWidth,int dispHeight,int durationMs){
        GestureOutcome out=new GestureOutcome();
        long start=SystemClock.elapsedRealtime();
        // Multi-point micro-move stroke (v0.3.3): zero-length
        // single-point stroke completed in callback but Tesco and
        // LinkedIn ignored it on physical S22. Down/move/up inside
        // touch slop, 120ms default tap, explicit default display,
        // dispatched on the main thread from this accessibility
        // service instance. v0.3.4: Stop overlay view is fully
        // removed and frames waited before dispatch (Tesco ignored
        // v0.3.3 taps with overlay merely non-touchable, while
        // LinkedIn worked), then restored after the callback.
        // Notification/in-app Stop remain available throughout.
        int[][] pts=Phase2Policy.tapStrokePoints(px,py,
            dispWidth,dispHeight);
        out.strokePoints=pts.length;
        Path path=new Path();
        path.moveTo(pts[0][0],pts[0][1]);
        for(int i=1;i<pts.length;i++) path.lineTo(pts[i][0],pts[i][1]);
        GestureDescription gesture=new GestureDescription.Builder()
            .setDisplayId(Display.DEFAULT_DISPLAY)
            .addStroke(new GestureDescription.StrokeDescription(
                path,0,Math.max(50,durationMs),false))
            .build();
        final CountDownLatch latch=new CountDownLatch(1);
        long removeStart=SystemClock.elapsedRealtime();
        try{
            out.overlayRemoved=
                LeaseService.removeOverlayForGesture();
            out.overlayRemoveWaitMs=
                SystemClock.elapsedRealtime()-removeStart;
            Handler main=new Handler(Looper.getMainLooper());
            if(Looper.myLooper()==Looper.getMainLooper()){
                out.dispatched=dispatchGesture(gesture,
                    gestureCallback(out,latch),main);
            }else{
                final CountDownLatch dispatchedLatch=
                    new CountDownLatch(1);
                main.post(()->{
                    try{
                        out.dispatched=dispatchGesture(gesture,
                            gestureCallback(out,latch),main);
                    }catch(Exception ex){
                        out.dispatched=false;
                        out.callback="dispatch_exception";
                        latch.countDown();
                    }finally{ dispatchedLatch.countDown(); }
                });
                try{
                    if(!dispatchedLatch.await(3000,
                            TimeUnit.MILLISECONDS)){
                        out.dispatched=false;
                        out.callback="dispatch_timeout";
                    }
                }catch(InterruptedException ex){
                    Thread.currentThread().interrupt();
                    out.callback="interrupted";
                }
            }
            if(out.dispatched){
                try{
                    if(!latch.await(durationMs+3000L,
                            TimeUnit.MILLISECONDS))
                        out.callback="timeout";
                }catch(InterruptedException ex){
                    Thread.currentThread().interrupt();
                    out.callback="interrupted";
                }
            }
        }catch(Exception ex){
            out.dispatched=false; out.callback="dispatch_exception";
        }finally{
            LeaseService.restoreOverlayAfterGesture();
        }
        out.elapsedMs=SystemClock.elapsedRealtime()-start;
        return out;
    }
    private GestureResultCallback gestureCallback(GestureOutcome out,
            CountDownLatch latch){
        return new GestureResultCallback(){
            @Override public void onCompleted(GestureDescription g){
                out.callback="completed"; latch.countDown();
            }
            @Override public void onCancelled(GestureDescription g){
                out.callback="cancelled"; latch.countDown();
            }
        };
    }

    // ---- Text fallback for canvas apps ----
    // Android AccessibilityService has no keyboard-injection API.
    // ACTION_SET_TEXT works only on an editable node. type_text finds
    // the focused editable node in the expected package (search field
    // after coordinate tap) and sets text there. If the app exposes no
    // editable node (pure canvas), it fails honestly with
    // no_focused_editable; workflow is then screenshot + tap_at on
    // on-screen keyboard keys. A custom InputMethodService could
    // commit text but would replace Prashant's keyboard; not built.
    private ObserveResult doTypeText(Policy.Envelope e,int gen)
            throws Exception{
        ObserveResult r=new ObserveResult();
        String fg=foregroundPackage();
        if(AppPolicy.isHardBlocked(fg)&&!fg.isEmpty()){
            r.error="package_blocked"; return r; }
        if(!e.expectedPackage.equals(fg)){
            r.error="package_mismatch"; return r; }
        String overlay=checkOverlays(e.expectedPackage);
        if(overlay!=null){ r.error=overlay; return r; }
        if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
        AccessibilityNodeInfo root=getRootInActiveWindow();
        AccessibilityNodeInfo focus=null;
        try{
            if(root!=null)
                focus=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if(focus==null||!focus.isEditable()){
                r.error="no_focused_editable";
                JSONObject d=new JSONObject();
                d.put("detail","No focused editable node exposed. "
                    +"Tap the field by coordinates, screenshot the "
                    +"keyboard, then tap_at each key; or Prashant types.");
                r.diagnostics=d;
                return r;
            }
            CharSequence fp=focus.getPackageName();
            if(fp==null||!e.expectedPackage.equals(fp.toString())){
                r.error="package_mismatch"; return r; }
            String label=(str(focus.getText())+" "
                +str(focus.getContentDescription())+" "
                +str(focus.getHintText())).trim();
            if(focus.isPassword()
                    ||Consequential.isSecretField(label,
                        str(focus.getHintText()),
                        focus.getViewIdResourceName())){
                r.error="secret_field_denied"; return r; }
            Bundle args=new Bundle();
            args.putCharSequence(
                AccessibilityNodeInfo
                    .ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,e.text);
            boolean ok=focus.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,args);
            invalidateSnapshots();
            if(!leaseStillActive(gen)){ r.error="lease_stopped"; return r; }
            if(!ok){ r.error="action_failed"; return r; }
            r.json=actionResult(e,true,"focused_editable");
            return r;
        }finally{
            if(focus!=null) focus.recycle();
            if(root!=null) root.recycle();
        }
    }

}
