package com.prashantroy.musehands;
import android.app.*;
import android.content.*;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.net.*;
import android.os.*;
import android.provider.Settings;
import android.util.Base64;
import android.view.*;
import android.widget.Button;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
public class LeaseService extends Service {
    public static final String ACTION_START="START", ACTION_STOP="STOP";
    public static final int PORT=8765;
    private ReplayDb replay;
    private final Semaphore commandPermit=new Semaphore(1);
    private final AtomicBoolean accepting=new AtomicBoolean(false);
    // Static and monotonic across service recreation in this process:
    // an in-flight thread from a destroyed instance can never match
    // a recreated instance's generation (M7).
    private static final AtomicInteger GENERATION=new AtomicInteger(0);
    private static volatile LeaseService instance;
    private volatile Socket clientSocket;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile String vpnAddress="";
    private volatile Network vpnNetwork;
    private static final ServerLifecycle SERVER=new ServerLifecycle();
    private final Object clientLock=new Object();
    private WindowManager wm;
    private Button overlay;
    private WindowManager.LayoutParams overlayParams;
    // While an injected gesture is in flight the Stop overlay view
    // is fully removed (not merely non-touchable) and must not be
    // re-added by showOverlayIfLive/onStartCommand until restore.
    private volatile boolean overlaySuppressedForGesture=false;
    private volatile boolean overlayRemovedForGesture=false;
    // Drag state for the floating Stop pill (v0.4.1). Main thread
    // only (touch events), so no synchronisation. A press becomes
    // a drag only past the touch slop (OverlayDragPolicy); a drag
    // never fires Stop and a non-drag press always does.
    private float overlayDownRawX=0f, overlayDownRawY=0f;
    private int overlayStartX=0, overlayStartY=0;
    private int overlayTouchSlopPx=0;
    private boolean overlayDragging=false;
    private static final int OVERLAY_BASE_FLAGS=
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        |WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
    private Handler handler;
    private Runnable expiryRunnable;
    private Runnable retryRunnable;
    private Runnable watchdogRunnable;
    private volatile int watchdogFailures=0;
    public static volatile String lastError="";
    private volatile long serviceStartedElapsedMs=0;
    private volatile String lastCommandResult="";
    private volatile long lastCommandAtMs=0;
    public static volatile boolean running=false;
    public static boolean isServerRunning(){ return SERVER.isRunning(); }
    public static String serverError(){ return SERVER.lastError(); }
    private void syncServerStatus(){ running=SERVER.isRunning(); lastError=SERVER.lastError(); }

    @Override public void onCreate(){super.onCreate(); instance=this; handler=new Handler(Looper.getMainLooper()); replay=new ReplayDb(this); State.seedWhitelist(this); PushWake.ensureInit(this);}
    /** Show floating Stop if connection live (e.g. overlay permission
     *  granted after start, MainActivity resumed). No generation bump. */
    public static void showOverlayIfLive(Context ctx){
        LeaseService svc=instance;
        if(svc!=null&&svc.accepting.get()&&State.connectionLive(ctx)
                &&svc.handler!=null)
            svc.handler.post(svc::showOverlay);
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null&&ACTION_STOP.equals(intent.getAction())){ stopAll("user_stop"); return START_NOT_STICKY; }
        // Persistent connection survives process death: sticky restart
        // (null intent) and boot receiver resume only if still enabled.
        if(!State.connectionLive(this)){ stopSelf(); return START_NOT_STICKY; }
        instance=this;
        startForeground(1,notification());
        accepting.set(true);
        HandsAccessibilityService.leaseGeneration=
            GENERATION.incrementAndGet();
        HandsAccessibilityService.leaseActive=accepting::get;
        registerNetworkCallback();
        if(!vpnAddress.isEmpty()) ensureServer(vpnAddress);
        showOverlay();
        if(State.isPersistent(this)){
            if(handler!=null&&expiryRunnable!=null)
                handler.removeCallbacks(expiryRunnable);
            WakeController.setDimKeepAwake(this,State.keepAwakeDim(this));
            // v0.4.0: hold a partial wake lock while persistent so
            // Doze cannot freeze the listener/watchdog with the
            // screen off. Released in stopAll/onDestroy.
            WakeController.setPersistentHold(this,true);
        }else{
            // Timed mode never holds the persistent dim wake lock (M9).
            WakeController.setDimKeepAwake(this,false);
            WakeController.setPersistentHold(this,false);
            scheduleExpiry();
        }
        startWatchdog();
        if(serviceStartedElapsedMs==0)
            serviceStartedElapsedMs=SystemClock.elapsedRealtime();
        State.audit(this,"connection_service_started",
            State.sessionId(this),State.connectionMode(this));
        return START_STICKY;
    }
    private Notification notification(){
        String ch="lease";
        NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(ch,"Muse control lease",NotificationManager.IMPORTANCE_LOW));
        Intent stop=new Intent(this,LeaseService.class).setAction(ACTION_STOP);
        PendingIntent pi=PendingIntent.getService(this,2,stop,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Intent open=new Intent(this,MainActivity.class);
        PendingIntent oi=PendingIntent.getActivity(this,3,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,ch)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Muse connection active")
            .setContentText(State.isPersistent(this)
                ?"Persistent. Whitelisted apps only. Tap Stop to revoke."
                :"Timed lease. Whitelisted apps only. Tap Stop to end.")
            .setContentIntent(oi).addAction(android.R.drawable.ic_menu_close_clear_cancel,"Stop",pi)
            .setOngoing(true).build();
    }
    private void scheduleExpiry(){
        if(expiryRunnable!=null) handler.removeCallbacks(expiryRunnable);
        long delay=Math.max(0,State.leaseExpires(this)*1000-System.currentTimeMillis());
        expiryRunnable=()->{ if(State.leaseExpires(this)*1000<=System.currentTimeMillis()) stopAll("expired"); };
        handler.postDelayed(expiryRunnable,delay+250);
    }
    /**
     * Reconnect watchdog (v0.4.0). While the connection is enabled,
     * poll the listener: if it is down, re-scan VPN networks when
     * the address is unknown and re-ensure the server, with capped
     * exponential backoff from WatchdogPolicy. Before this, recovery
     * depended solely on VPN callbacks and a bind-retry budget of
     * 5; an exhausted budget or a missed callback left the listener
     * dead until the service restarted.
     * Generation-guarded like the bind retry: a watchdog scheduled
     * by a stopped generation never resurrects it.
     */
    private void startWatchdog(){
        if(handler==null) return;
        if(watchdogRunnable!=null) handler.removeCallbacks(watchdogRunnable);
        final int gen=GENERATION.get();
        watchdogRunnable=new Runnable(){
            @Override public void run(){
                if(!accepting.get()||GENERATION.get()!=gen) return;
                boolean running=SERVER.isRunning();
                watchdogFailures=WatchdogPolicy.nextFailures(
                    watchdogFailures,running);
                if(WatchdogPolicy.shouldAttempt(accepting.get(),
                        State.connectionLive(LeaseService.this),
                        running)){
                    if(vpnAddress.isEmpty()){
                        List<String> addrs=tailnetAddresses(
                            LeaseService.this);
                        if(!addrs.isEmpty()){
                            vpnAddress=addrs.get(0);
                            State.audit(LeaseService.this,
                                "watchdog_vpn_rescan",vpnAddress,
                                "rebind");
                        }
                    }
                    if(!vpnAddress.isEmpty()){
                        State.audit(LeaseService.this,
                            "watchdog_rebind",vpnAddress,
                            "failures="+watchdogFailures);
                        ensureServer(vpnAddress);
                    }
                }
                if(accepting.get()&&GENERATION.get()==gen)
                    handler.postDelayed(this,
                        WatchdogPolicy.nextDelayMs(watchdogFailures));
            }
        };
        handler.postDelayed(watchdogRunnable,
            WatchdogPolicy.nextDelayMs(watchdogFailures));
    }
    private void showOverlay(){
        if(overlaySuppressedForGesture||overlay!=null
                ||!Settings.canDrawOverlays(this)) return;
        wm=(WindowManager)getSystemService(WINDOW_SERVICE);
        overlay=new Button(this); overlay.setText("Stop Muse");
        overlay.setOnClickListener(v->stopAll("overlay_stop"));
        overlay.setOnTouchListener(this::onOverlayTouch);
        // No FLAG_KEEP_SCREEN_ON (C3): overlay must not keep the
        // AMOLED panel on 24/7. Dim keep-awake toggle is the only
        // keep-awake mechanism, and only when user enables it.
        WindowManager.LayoutParams p=new WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            OVERLAY_BASE_FLAGS,
            PixelFormat.TRANSLUCENT);
        p.gravity=Gravity.TOP|Gravity.END;
        // v0.4.1: reappear where the last drag left the pill.
        // Clamping against the real view size happens after add,
        // in clampOverlayIntoScreen (view is unmeasured here).
        if(State.hasOverlayPosition(this)){
            p.x=State.overlayX(this); p.y=State.overlayY(this);
        }else{
            p.x=OverlayDragPolicy.DEFAULT_X;
            p.y=OverlayDragPolicy.DEFAULT_Y;
        }
        overlayParams=p;
        try{
            wm.addView(overlay,p);
            overlay.post(this::clampOverlayIntoScreen);
        }catch(Exception e){overlay=null; overlayParams=null; State.audit(this,"overlay_error","",""+e);}
    }
    /**
     * Touch handling for the Stop pill (v0.4.1): drag to move,
     * tap to stop. The listener consumes every event, so the
     * Button's own click path never fires from a drag; a tap is
     * delivered explicitly via performClick, which routes to the
     * same OnClickListener (stopAll "overlay_stop") as before.
     * Decision logic lives in OverlayDragPolicy (JVM-tested).
     */
    private boolean onOverlayTouch(View v,MotionEvent e){
        if(overlayParams==null) return false;
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                overlayDownRawX=e.getRawX();
                overlayDownRawY=e.getRawY();
                overlayStartX=overlayParams.x;
                overlayStartY=overlayParams.y;
                overlayTouchSlopPx=ViewConfiguration.get(this)
                    .getScaledTouchSlop();
                overlayDragging=false;
                return true;
            case MotionEvent.ACTION_MOVE:{
                float dx=e.getRawX()-overlayDownRawX;
                float dy=e.getRawY()-overlayDownRawY;
                if(!overlayDragging
                        &&OverlayDragPolicy.movedBeyondSlop(
                            dx,dy,overlayTouchSlopPx))
                    overlayDragging=true;
                if(overlayDragging&&wm!=null&&overlay!=null){
                    Rect bounds=wm.getCurrentWindowMetrics()
                        .getBounds();
                    int nx=OverlayDragPolicy.clamp(
                        OverlayDragPolicy.draggedX(overlayStartX,dx),
                        bounds.width(),v.getWidth());
                    int ny=OverlayDragPolicy.clamp(
                        OverlayDragPolicy.draggedY(overlayStartY,dy),
                        bounds.height(),v.getHeight());
                    if(nx!=overlayParams.x||ny!=overlayParams.y){
                        overlayParams.x=nx; overlayParams.y=ny;
                        try{ wm.updateViewLayout(overlay,
                            overlayParams); }
                        catch(Exception ignored){}
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if(overlayDragging){
                    State.setOverlayPosition(this,overlayParams.x,
                        overlayParams.y);
                    State.audit(this,"overlay_moved","",
                        overlayParams.x+","+overlayParams.y);
                }else{
                    v.performClick();
                }
                overlayDragging=false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                // Interrupted press (e.g. gesture removal takes
                // the view mid-touch): never a tap, so never a
                // Stop; keep the position if it was a drag.
                if(overlayDragging)
                    State.setOverlayPosition(this,overlayParams.x,
                        overlayParams.y);
                overlayDragging=false;
                return true;
            default:
                return false;
        }
    }
    /**
     * Clamp the restored pill position fully on screen once the
     * view has been measured (rotation or a resolution change can
     * leave a stored position off-screen). Persists the corrected
     * position so it does not need correcting again.
     */
    private void clampOverlayIntoScreen(){
        if(wm==null||overlay==null||overlayParams==null) return;
        Rect bounds=wm.getCurrentWindowMetrics().getBounds();
        int nx=OverlayDragPolicy.clamp(overlayParams.x,
            bounds.width(),overlay.getWidth());
        int ny=OverlayDragPolicy.clamp(overlayParams.y,
            bounds.height(),overlay.getHeight());
        if(nx==overlayParams.x&&ny==overlayParams.y) return;
        overlayParams.x=nx; overlayParams.y=ny;
        try{ wm.updateViewLayout(overlay,overlayParams); }
        catch(Exception ignored){}
        if(State.hasOverlayPosition(this))
            State.setOverlayPosition(this,nx,ny);
    }
    private void removeOverlay(){
        if(wm!=null&&overlay!=null){
            try{ wm.removeViewImmediate(overlay); }
            catch(Exception e){
                try{ wm.removeView(overlay); }
                catch(Exception ignored){}
            }
        }
        overlay=null; overlayParams=null;
        overlayRemovedForGesture=false;
    }
    /**
     * Fully remove the floating Stop overlay view before an
     * injected gesture, then wait for frames/layout so the target
     * window is presented with no overlay window at all.
     *
     * Physical v0.3.3: coordinate tap and swipe worked in LinkedIn,
     * but Tesco Search (120ms tap and 400ms long press) was ignored
     * with the overlay merely FLAG_NOT_TOUCHABLE. That is consistent
     * with obscured-touch / anti-automation handling keyed on the
     * presence of an overlay window, not its touchability. Removing
     * the view is the stronger fix. Notification Stop and in-app
     * Stop remain available throughout; the overlay is restored
     * after the gesture callback by restoreOverlayAfterGesture().
     *
     * Returns true only if an overlay view was actually removed.
     * False means no overlay existed (permission not granted or
     * already removed) or removal failed; callers report this as
     * overlay_removed in gesture diagnostics. Blocks the calling
     * (command worker) thread until removal plus frame wait, bounded
     * by Phase2Policy.OVERLAY_REMOVAL_WAIT_TIMEOUT_MS.
     */
    public static boolean removeOverlayForGesture(){
        LeaseService svc=instance;
        if(svc==null||svc.handler==null) return false;
        if(Looper.myLooper()==Looper.getMainLooper()){
            // Cannot wait for frames without blocking the looper
            // that must produce them. Command execution runs on a
            // worker thread; this path only removes synchronously.
            return svc.applyRemoveOverlayForGesture();
        }
        final boolean[] removed=new boolean[1];
        final CountDownLatch latch=new CountDownLatch(1);
        final AtomicBoolean counted=new AtomicBoolean(false);
        Runnable finish=()->{
            if(counted.compareAndSet(false,true)) latch.countDown();
        };
        boolean posted=svc.handler.post(()->{
            removed[0]=svc.applyRemoveOverlayForGesture();
            if(!removed[0]){ finish.run(); return; }
            // Wait frames after detach so layout/presentation of
            // the underlying window settles without the overlay.
            svc.awaitOverlayRemovalFrames(
                Phase2Policy.OVERLAY_REMOVAL_FRAME_WAITS,finish);
            // Fallback if Choreographer is paused (display asleep):
            // removal was synchronous, do not stall indefinitely.
            svc.handler.postDelayed(finish,
                Phase2Policy.OVERLAY_REMOVAL_WAIT_TIMEOUT_MS);
        });
        if(!posted) return false;
        try{
            latch.await(Phase2Policy.OVERLAY_REMOVAL_WAIT_TIMEOUT_MS
                +1000L,TimeUnit.MILLISECONDS);
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
        }
        return removed[0];
    }
    private void awaitOverlayRemovalFrames(int frames,Runnable done){
        if(frames<=0){ done.run(); return; }
        try{
            Choreographer.getInstance().postFrameCallback(
                frameTimeNanos->
                    awaitOverlayRemovalFrames(frames-1,done));
        }catch(Exception e){ done.run(); }
    }
    private boolean applyRemoveOverlayForGesture(){
        overlaySuppressedForGesture=true;
        if(overlay==null){
            overlayRemovedForGesture=false;
            return false;
        }
        if(wm==null)
            wm=(WindowManager)getSystemService(WINDOW_SERVICE);
        Button view=overlay;
        try{
            // Immediate: detach synchronously rather than queueing
            // removal behind a later traversal.
            wm.removeViewImmediate(view);
        }catch(Exception e){
            try{ wm.removeView(view); }
            catch(Exception e2){
                State.audit(this,"overlay_remove_error","",""+e2);
                overlayRemovedForGesture=false;
                return false;
            }
        }
        overlay=null; overlayParams=null;
        overlayRemovedForGesture=true;
        return true;
    }
    /**
     * Restore floating Stop after the gesture callback (or dispatch
     * failure/timeout/interruption). No-op if the gesture did not
     * remove it, or if Stop/revoke ended the connection meanwhile:
     * restoring must never resurrect control UI after revoke.
     */
    public static boolean restoreOverlayAfterGesture(){
        LeaseService svc=instance;
        if(svc==null) return false;
        if(Looper.myLooper()==Looper.getMainLooper())
            return svc.applyRestoreOverlayAfterGesture();
        if(svc.handler==null){
            svc.overlaySuppressedForGesture=false;
            return false;
        }
        final boolean[] result=new boolean[1];
        final CountDownLatch latch=new CountDownLatch(1);
        boolean posted=svc.handler.post(()->{
            try{ result[0]=svc.applyRestoreOverlayAfterGesture(); }
            finally{ latch.countDown(); }
        });
        if(!posted){
            svc.overlaySuppressedForGesture=false;
            return false;
        }
        try{ latch.await(1000,TimeUnit.MILLISECONDS); }
        catch(InterruptedException e){
            Thread.currentThread().interrupt(); return false; }
        return result[0];
    }
    private boolean applyRestoreOverlayAfterGesture(){
        overlayRemovedForGesture=false;
        overlaySuppressedForGesture=false;
        if(!Phase2Policy.shouldRestoreOverlayAfterGesture(
                accepting.get(),State.connectionLive(this),
                Settings.canDrawOverlays(this)))
            return false;
        showOverlay();
        return overlay!=null;
    }
    private void stopAll(String why){
        accepting.set(false);
        HandsAccessibilityService.leaseGeneration=
            GENERATION.incrementAndGet();
        HandsAccessibilityService.leaseActive=()->false;
        if(handler!=null){
            if(expiryRunnable!=null) handler.removeCallbacks(expiryRunnable);
            if(retryRunnable!=null) handler.removeCallbacks(retryRunnable);
            if(watchdogRunnable!=null) handler.removeCallbacks(watchdogRunnable);
        }
        State.stopLease(this,why);
        WakeController.setDimKeepAwake(this,false);
        WakeController.setPersistentHold(this,false);
        WakeController.releaseCommandLock();
        removeOverlay();
        closeClientSocket();
        SERVER.stop("");
        vpnAddress=""; vpnNetwork=null;
        syncServerStatus();
        unregisterNetworkCallback();
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf();
    }
    private void closeClientSocket(){
        synchronized(clientLock){
            try{if(clientSocket!=null)clientSocket.close();}catch(Exception ignored){}
            clientSocket=null;
        }
    }
    private void registerNetworkCallback(){
        if(networkCallback!=null) return;
        connectivity=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        NetworkRequest req=new NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
        networkCallback=new ConnectivityManager.NetworkCallback(){
            @Override public void onLinkPropertiesChanged(Network n,LinkProperties lp){ updateVpn(n,lp); }
            @Override public void onAvailable(Network n){ updateVpn(n,connectivity.getLinkProperties(n)); }
            @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){ updateVpn(n,connectivity.getLinkProperties(n)); }
            @Override public void onLost(Network n){
                if(vpnNetwork!=null&&!vpnNetwork.equals(n)) return;
                vpnAddress=""; vpnNetwork=null;
                SERVER.stop("Tailscale VPN disconnected; listener closed");
                syncServerStatus();
            }
        };
        connectivity.registerNetworkCallback(req,networkCallback);
    }
    private void unregisterNetworkCallback(){
        if(connectivity!=null&&networkCallback!=null){
            try{connectivity.unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}
        }
        networkCallback=null;
    }
    private void updateVpn(Network network,LinkProperties lp){
        if(!accepting.get()||lp==null) return;
        String found="";
        for(LinkAddress la:lp.getLinkAddresses()){
            InetAddress a=la.getAddress();
            if(a instanceof Inet4Address&&isTailnet(a.getHostAddress())) found=a.getHostAddress();
        }
        if(found.isEmpty()){
            if(vpnNetwork!=null&&vpnNetwork.equals(network)){
                vpnAddress=""; vpnNetwork=null;
                SERVER.stop("Tailscale VPN address lost; listener closed");
                syncServerStatus();
            }
            return;
        }
        vpnNetwork=network;
        vpnAddress=found;
        ensureServer(found);
    }
    private void ensureServer(String address){
        if(!accepting.get()||address==null||address.isEmpty()) return;
        int result=SERVER.ensure(address,PORT,new ServerLifecycle.Listener(){
            @Override public boolean shouldRun(){
                return accepting.get()&&State.connectionLive(LeaseService.this);
            }
            @Override public void onAccept(Socket socket) throws Exception{ handle(socket); }
        });
        syncServerStatus();
        if(result==ServerLifecycle.STARTED){
            State.audit(this,"server_start",address+":"+PORT,"ok");
        }else if(result==ServerLifecycle.FAILED){
            State.audit(this,"server_error","",""+SERVER.lastError());
            scheduleServerRetry(address);
        }
    }
    private void scheduleServerRetry(String address){
        if(handler==null||SERVER.bindAttempts()>5) return;
        if(retryRunnable!=null) handler.removeCallbacks(retryRunnable);
        final int leaseGeneration=GENERATION.get();
        long delay=750L*Math.max(1,SERVER.bindAttempts());
        retryRunnable=()->{
            if(accepting.get()&&GENERATION.get()==leaseGeneration&&address.equals(vpnAddress)&&!SERVER.isRunning()){
                ensureServer(address);
            }
        };
        handler.postDelayed(retryRunnable,delay);
    }
    @Override public void onTaskRemoved(Intent rootIntent){
        // Swiping the app away must not silently kill a persistent
        // connection Prashant left live: restart the service so the
        // listener comes back with the same session. Stop/revoke
        // clears the live flag first, so this never resurrects a
        // revoked connection.
        if(State.connectionLive(this)){
            State.audit(this,"connection_task_removed_restart",
                State.sessionId(this),"");
            try{
                startForegroundService(new Intent(this,LeaseService.class)
                    .setAction(ACTION_START));
            }catch(Exception e){
                State.audit(this,"connection_task_removed_failed",
                    State.sessionId(this),""+e);
            }
        }
        super.onTaskRemoved(rootIntent);
    }
    @Override public void onDestroy(){
        accepting.set(false);
        HandsAccessibilityService.leaseGeneration=
            GENERATION.incrementAndGet();
        HandsAccessibilityService.leaseActive=()->false;
        if(instance==this) instance=null;
        WakeController.setDimKeepAwake(this,false);
        WakeController.setPersistentHold(this,false);
        WakeController.releaseCommandLock();
        if(handler!=null){
            if(expiryRunnable!=null) handler.removeCallbacks(expiryRunnable);
            if(retryRunnable!=null) handler.removeCallbacks(retryRunnable);
            if(watchdogRunnable!=null) handler.removeCallbacks(watchdogRunnable);
        }
        removeOverlay();
        closeClientSocket();
        SERVER.stop("");
        vpnAddress=""; vpnNetwork=null;
        syncServerStatus();
        unregisterNetworkCallback();
        if(replay!=null) replay.close();
        super.onDestroy();
    }

    /**
     * Tailnet addresses from VPN networks only (M5). Scanning all
     * interfaces matches carrier CGNAT in 100.64.0.0/10 on cellular
     * when Tailscale is off, falsely reporting VPN connected.
     */
    public static List<String> tailnetAddresses(Context ctx){
        LinkedHashSet<String> out=new LinkedHashSet<>();
        try{
            ConnectivityManager cm=(ConnectivityManager)
                ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if(cm==null) return new ArrayList<>(out);
            for(Network network:cm.getAllNetworks()){
                NetworkCapabilities caps=
                    cm.getNetworkCapabilities(network);
                if(caps==null) continue;
                if(!caps.hasTransport(
                        NetworkCapabilities.TRANSPORT_VPN)) continue;
                if(caps.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
                    continue;
                LinkProperties lp=cm.getLinkProperties(network);
                if(lp==null) continue;
                for(LinkAddress la:lp.getLinkAddresses()){
                    InetAddress a=la.getAddress();
                    if(a instanceof Inet4Address
                            &&isTailnet(a.getHostAddress()))
                        out.add(a.getHostAddress());
                }
            }
        }catch(Exception ignored){}
        return new ArrayList<>(out);
    }
    public static boolean isTailnet(String ip){
        return ConnectionPolicy.isTailnetAddress(ip);
    }
    private void handle(Socket s) throws Exception{
        // Total request deadline, not per-read: a client dripping one byte
        // every few seconds must not stall the single accept loop.
        long deadlineMs=SystemClock.elapsedRealtime()+5000;
        synchronized(clientLock){ clientSocket=s; }
        try{
            String remote=s.getInetAddress().getHostAddress();
            InputStream in=s.getInputStream(); OutputStream out=s.getOutputStream();
            if(!isTailnet(remote)){respond(out,403,error("source_denied")); return;}
            if(!accepting.get()) return;
            String head=readHead(in,s,deadlineMs);
            if(head==null){respond(out,400,error("bad_head")); return;}
            String[] lines=head.split("\r\n");
            if(lines.length==0||!lines[0].equals("POST /v1/command HTTP/1.1")) {respond(out,404,error("not_found")); return;}
            int len=-1; String signature="";
            boolean seenLength=false,seenSignature=false,seenTransfer=false;
            for(int i=1;i<lines.length;i++){
                String l=lines[i];
                String low=l.toLowerCase(Locale.UK);
                if(low.startsWith("content-length:")){
                    if(seenLength){respond(out,400,error("duplicate_header")); return;}
                    seenLength=true;
                    try{len=Integer.parseInt(l.substring(15).trim());}
                    catch(NumberFormatException e){respond(out,400,error("bad_length")); return;}
                }else if(low.startsWith("x-muse-signature:")){
                    if(seenSignature){respond(out,400,error("duplicate_header")); return;}
                    seenSignature=true;
                    signature=l.substring(17).trim();
                }else if(low.startsWith("transfer-encoding:")){
                    if(seenTransfer){respond(out,400,error("duplicate_header")); return;}
                    seenTransfer=true;
                    respond(out,400,error("chunked_denied")); return;
                }
            }
            if(len<=0||len>16384){respond(out,413,error("bad_length")); return;}
            byte[] body=readBody(in,s,len,deadlineMs);
            if(body==null){respond(out,400,error("short_body")); return;}
            if(!commandPermit.tryAcquire()){respond(out,409,error("busy")); return;}
            try{
                JSONObject res=execute(body,signature);
                respond(out,res.optInt("_http",200),res);
            }finally{commandPermit.release();}
        }finally{
            synchronized(clientLock){ if(clientSocket==s) clientSocket=null; }
        }
    }
    private static void applyDeadline(Socket s,long deadlineMs) throws Exception{
        long remaining=deadlineMs-SystemClock.elapsedRealtime();
        if(remaining<=0) throw new SocketTimeoutException("request deadline");
        s.setSoTimeout((int)Math.min(remaining,5000));
    }
    /** Returns head without terminator, or null on EOF/overflow/no terminator. */
    private String readHead(InputStream in,Socket s,long deadlineMs) throws Exception{
        ByteArrayOutputStream b=new ByteArrayOutputStream(); int state=0;
        while(b.size()<8192){
            applyDeadline(s,deadlineMs);
            int c=in.read(); if(c<0)return null; b.write(c);
            if(state==0&&c=='\r')state=1;
            else if(state==1&&c=='\n')state=2;
            else if(state==2&&c=='\r')state=3;
            else if(state==3&&c=='\n'){
                byte[] raw=b.toByteArray();
                return new String(raw,0,raw.length-4,StandardCharsets.UTF_8);
            }
            else if(c=='\r')state=1;
            else state=0;
        }
        return null;
    }
    private byte[] readBody(InputStream in,Socket s,int len,long deadlineMs) throws Exception{
        byte[] body=new byte[len]; int off=0;
        while(off<len){
            applyDeadline(s,deadlineMs);
            int n=in.read(body,off,len-off);
            if(n<0)return null;
            off+=n;
        }
        return body;
    }
    private JSONObject execute(byte[] rawBody,String signatureB64){
        Policy.Envelope e=new Policy.Envelope();
        int gen=GENERATION.get();
        try{
            byte[] pub=Base64.decode(State.publicKey(this),Base64.DEFAULT);
            byte[] sig=Base64.decode(signatureB64,Base64.URL_SAFE|Base64.NO_WRAP);
            boolean sigOk=pub.length==32&&Ed25519.verify(pub,Ed25519.signingBytes(rawBody),sig);
            if(!sigOk){State.audit(this,"command","","bad_signature"); return error("bad_signature");}
            e=Policy.fromParsed(StrictJson.parse(rawBody));
            long now=System.currentTimeMillis()/1000;
            if(gen!=GENERATION.get()||!accepting.get()){
                State.audit(this,"command",e.id,"lease_stopped");
                return error("lease_stopped");
            }
            // Validate fully, including replay, BEFORE waking (C2):
            // replayed/denied/expired/wrong-session/approval-required
            // commands must not wake or unlock the phone.
            String err=Policy.validateBeforeWake(e,now,
                State.leaseId(this),State.leaseExpires(this),true,
                replay::checkAndAdd,State.whitelistPackages(this));
            if(err!=null){State.audit(this,"command",e.id,err);
                return error(err);}
            if(gen!=GENERATION.get()||!accepting.get()){
                State.audit(this,"command",e.id,"lease_stopped");
                return error("lease_stopped");
            }
            // Status/observe_self never wake: they report lock state.
            // "wake" (v0.4.0) is a first-class control command whose
            // whole job is to wake: it validates fully above
            // (signature, session, expiry, replay, self-package
            // only) before any wake, exactly like app actions, then
            // wakes and returns device status. It never dispatches
            // to the accessibility service and never relocks: the
            // caller explicitly asked for an awake phone.
            boolean isWake="wake".equals(e.action);
            boolean needsWake=Policy.APP_ACTIONS.contains(e.action)
                ||isWake;
            boolean wakeAttempted=false;
            boolean preScreenOn=WakeController.screenOn(this);
            boolean preKeyguardLocked=
                WakeController.keyguardLocked(this);
            boolean wasLockedOrScreenOff=needsWake
                &&(preKeyguardLocked||!preScreenOn);
            try{
                if(needsWake){
                    wakeAttempted=true;
                    String wakeErr=
                        WakeController.ensureAwakeUnlocked(this);
                    if(wakeErr!=null){
                        State.audit(this,"command",e.id,wakeErr);
                        JSONObject errObj=error(wakeErr);
                        if("secure_lock_requires_user".equals(wakeErr))
                            errObj.put("detail","Secure screen lock "
                                +"(PIN/pattern/password) cannot be "
                                +"bypassed and Muse never enters it. "
                                +"Set S22 screen lock to None or Swipe, "
                                +"or use Extend Unlock with a trusted "
                                +"place/device, then retry.");
                        return errObj;
                    }
                    // Recheck after wake: Stop may have landed while
                    // waking, and keyguard may still be locked.
                    if(gen!=GENERATION.get()||!accepting.get()){
                        State.audit(this,"command",e.id,
                            "lease_stopped");
                        return error("lease_stopped");
                    }
                    if(WakeController.keyguardLocked(this)){
                        State.audit(this,"command",e.id,
                            "keyguard_locked");
                        return error("keyguard_locked");
                    }
                    if(isWake){
                        JSONObject res=statusJson();
                        res.put("action","wake");
                        res.put("woke",true);
                        res.put("was_screen_on",preScreenOn);
                        res.put("was_keyguard_locked",
                            preKeyguardLocked);
                        State.audit(this,"command",e.id,"wake_ok");
                        lastCommandResult="wake_ok";
                        lastCommandAtMs=System.currentTimeMillis();
                        return res;
                    }
                }
                JSONObject res=dispatch(e);
                lastCommandResult=e.action
                    +(res.optBoolean("ok")?"_ok":"_error");
                lastCommandAtMs=System.currentTimeMillis();
                return res;
            }finally{
                // Relock on every path after a wake that found the
                // phone locked/screen-off, including wake/dispatch
                // failures, when the user enabled relock (C2).
                if(wakeAttempted){
                    try{
                        if(!isWake&&wasLockedOrScreenOff
                                &&State.relockAfterTask(this)){
                            boolean locked=
                                HandsAccessibilityService.lockScreen();
                            State.audit(this,"relock_after_task",e.id,
                                locked?"ok":"failed");
                        }
                    }finally{
                        WakeController.releaseCommandLock();
                    }
                }
            }
        }catch(Exception|StackOverflowError ex){
            State.audit(this,"command",e.id,"bad_request");
            return error("bad_request");
        }
    }
    private JSONObject dispatch(Policy.Envelope e) throws Exception{
            if("status".equals(e.action)){
                State.audit(this,"command",e.id,"status_ok");
                return statusJson();
            }
            if("observe_self".equals(e.action)){
                State.audit(this,"command",e.id,"observe_self_ok");
                return observeSelfJson();
            }
            HandsAccessibilityService.ObserveResult res=
                "observe".equals(e.action)
                    ?HandsAccessibilityService.observe(this,e.expectedPackage,
                        e.offset,e.limit,e.snapshotId)
                    :HandsAccessibilityService.perform(this,e);
            if(res.error!=null){
                State.audit(this,"command",e.id,res.error);
                JSONObject errObj=error(res.error);
                if(res.diagnostics!=null)
                    errObj.put("diagnostics",res.diagnostics);
                return errObj;
            }
            State.audit(this,"command",e.id,e.action+"_ok");
            return res.json;
    }
    /** Real installed version; hardcoded literals drifted (0.3.1
     *  reported by the 0.3.2 APK, physical 24 Dec 2026). */
    public static String appVersion(Context ctx){
        try{
            return ConnectionPolicy.resolveVersion(ctx.getPackageManager()
                .getPackageInfo(ctx.getPackageName(),0).versionName);
        }catch(Exception e){ return "unknown"; }
    }
    private String appVersion(){ return appVersion(this); }
    private JSONObject statusJson() throws Exception{
        JSONObject o=new JSONObject(); o.put("ok",true); o.put("action","status");
        o.put("package",getPackageName()); o.put("phase",2); o.put("version",appVersion());
        o.put("lease_expires_at",State.leaseExpires(this)); o.put("bind",SERVER.bindAddress()+":"+PORT);
        o.put("battery_percent",battery());
        o.put("accessibility_enabled",
            HandsAccessibilityService.isEnabledInSettings(this));
        o.put("accessibility_connected",HandsAccessibilityService.isConnected());
        o.put("allowed_actions",new JSONArray(Arrays.asList(
            "status","observe_self","wake","observe","open_app","tap_element",
            "long_press_element","set_text","ime_action","scroll","swipe",
            "back","home","wait_for_text","screenshot","tap_at",
            "long_press_at","type_text")));
        o.put("connection_mode",State.connectionMode(this));
        o.put("connection_persistent",State.isPersistent(this));
        o.put("session_id",State.sessionId(this));
        o.put("screen_on",WakeController.screenOn(this));
        o.put("keyguard_locked",WakeController.keyguardLocked(this));
        o.put("keyguard_secure",WakeController.keyguardSecure(this));
        o.put("keep_awake_dim",State.keepAwakeDim(this));
        o.put("relock_after_task",State.relockAfterTask(this));
        o.put("charging",charging());
        List<String> tailnet=tailnetAddresses(this);
        o.put("tailscale_vpn_connected",!SERVER.bindAddress().isEmpty()
            ||!tailnet.isEmpty());
        o.put("tailnet_addresses",new JSONArray(tailnet));
        PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
        boolean selfExempt=pm!=null
            &&pm.isIgnoringBatteryOptimizations(getPackageName());
        o.put("battery_optimization_exempt",selfExempt);
        o.put("battery_optimization_state",
            ConnectionPolicy.batteryState(selfExempt));
        // Tailscale is the transport: if Samsung optimises it away,
        // the phone vanishes from the tailnet even with Muse Hands
        // exempt. Surface its exemption too (read-only check).
        o.put("tailscale_battery_optimization_exempt",
            tailscaleBatteryExempt(pm));
        o.put("persistent_wake_lock_held",
            WakeController.persistentHoldHeld());
        o.put("push_state",State.pushState(this));
        o.put("push_token",State.pushToken(this));
        o.put("push_error",State.pushError(this));
        JSONObject health=new JSONObject();
        health.put("service_uptime_ms",serviceStartedElapsedMs==0?0
            :SystemClock.elapsedRealtime()-serviceStartedElapsedMs);
        health.put("last_command_result",lastCommandResult);
        health.put("last_command_at_ms",lastCommandAtMs);
        health.put("server_running",SERVER.isRunning());
        health.put("server_error",SERVER.lastError());
        health.put("watchdog_failures",watchdogFailures);
        health.put("whitelist_count",State.whitelistPackages(this).size());
        health.put("connection_live",State.connectionLive(this));
        o.put("health",health);
        o.put("whitelist",new JSONArray(
            new TreeSet<>(State.whitelistPackages(this))));
        o.put("permission_cap","observe_screenshot_and_bounded_actions");
        o.put("diagnostics",HandsAccessibilityService
            .foregroundDiagnostics(State.whitelistPackages(this)));
        return o;
    }
    private JSONObject observeSelfJson() throws Exception{
        JSONObject o=statusJson(); o.put("action","observe_self");
        o.put("snapshot_id",UUID.randomUUID().toString());
        JSONArray els=new JSONArray();
        els.put(new JSONObject().put("id","e1").put("role","text").put("text","Muse Hands status screen"));
        els.put(new JSONObject().put("id","e2").put("role","button").put("text","Stop Muse").put("clickable",true));
        o.put("elements",els); o.put("truncated",false);
        return o;
    }
    /** Tailscale app battery exemption, best-effort: package may be
     *  absent (returns false) and the query can throw on some OEM
     *  builds. Read-only; changing another app's exemption is not
     *  possible from here, Prashant sets it in Settings. */
    private boolean tailscaleBatteryExempt(PowerManager pm){
        try{
            if(pm==null) return false;
            getPackageManager().getPackageInfo(
                "com.tailscale.ipn",0);
            return pm.isIgnoringBatteryOptimizations(
                "com.tailscale.ipn");
        }catch(Exception e){ return false; }
    }
    private boolean charging(){
        Intent i=registerReceiver(null,
            new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if(i==null) return false;
        int st=i.getIntExtra(BatteryManager.EXTRA_STATUS,-1);
        return st==BatteryManager.BATTERY_STATUS_CHARGING
            ||st==BatteryManager.BATTERY_STATUS_FULL;
    }
    private int battery(){
        Intent i=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if(i==null)return -1; int level=i.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
        int scale=i.getIntExtra(BatteryManager.EXTRA_SCALE,100);
        return scale>0?level*100/scale:-1;
    }
    private JSONObject error(String code){try{return new JSONObject().put("ok",false).put("error",code).put("_http",403);}catch(Exception e){return new JSONObject();}}
    private void respond(OutputStream out,int code,JSONObject body) throws Exception{
        body.remove("_http"); byte[] b=body.toString().getBytes(StandardCharsets.UTF_8);
        String h="HTTP/1.1 "+code+" X\r\nContent-Type: application/json\r\nContent-Length: "+b.length+"\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.UTF_8)); out.write(b); out.flush();
    }
}
