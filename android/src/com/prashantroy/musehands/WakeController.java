package com.prashantroy.musehands;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Wake-and-dismiss for signed control commands.
 * Non-secure lock (None/Swipe): wake screen, dismiss keyguard via
 * WakeActivity, proceed. Secure lock (PIN/pattern/password/biometric
 * with secure credential): Android cannot bypass and Muse never
 * enters a PIN; caller returns secure_lock_requires_user.
 */
public final class WakeController {
    private WakeController(){}
    private static PowerManager.WakeLock commandLock;
    private static PowerManager.WakeLock dimLock;
    private static PowerManager.WakeLock persistentLock;
    static volatile CountDownLatch dismissLatch;
    static volatile boolean dismissSucceeded;

    public static boolean screenOn(Context c){
        PowerManager pm=(PowerManager)c.getSystemService(
            Context.POWER_SERVICE);
        return pm!=null&&pm.isInteractive();
    }
    public static boolean keyguardLocked(Context c){
        KeyguardManager kg=(KeyguardManager)c.getSystemService(
            Context.KEYGUARD_SERVICE);
        return kg!=null&&kg.isKeyguardLocked();
    }
    public static boolean keyguardSecure(Context c){
        KeyguardManager kg=(KeyguardManager)c.getSystemService(
            Context.KEYGUARD_SERVICE);
        return kg!=null&&kg.isKeyguardSecure();
    }

    /**
     * Ensure screen on and non-secure keyguard dismissed.
     * Returns null on success, or error code:
     * secure_lock_requires_user / keyguard_dismiss_failed.
     * Holds a bright wake lock during the command; release with
     * releaseCommandLock() after command completes.
     */
    public static synchronized String ensureAwakeUnlocked(Context c){
        PowerManager pm=(PowerManager)c.getSystemService(
            Context.POWER_SERVICE);
        if(pm!=null){
            if(commandLock==null){
                commandLock=pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                    |PowerManager.ACQUIRE_CAUSES_WAKEUP
                    |PowerManager.ON_AFTER_RELEASE,
                    "MuseHands:command");
                commandLock.setReferenceCounted(false);
            }
            commandLock.acquire(60000L);
        }
        if(keyguardLocked(c)&&keyguardSecure(c)){
            return "secure_lock_requires_user";
        }
        if(screenOn(c)&&!keyguardLocked(c)) return null;
        // Wake + dismiss through a show-when-locked activity.
        dismissLatch=new CountDownLatch(1);
        dismissSucceeded=false;
        Intent i=new Intent(c,WakeActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                |Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try{ c.startActivity(i); }
        catch(Exception e){
            // Background launch may be restricted; wake lock already
            // turns screen on, then re-check keyguard state below.
        }
        try{ dismissLatch.await(3,TimeUnit.SECONDS); }
        catch(InterruptedException ignored){}
        long deadline=SystemClock.elapsedRealtime()+2000;
        while(SystemClock.elapsedRealtime()<deadline){
            if(screenOn(c)&&!keyguardLocked(c)) return null;
            if(keyguardLocked(c)&&keyguardSecure(c))
                return "secure_lock_requires_user";
            SystemClock.sleep(150);
        }
        if(screenOn(c)&&!keyguardLocked(c)) return null;
        if(keyguardSecure(c)) return "secure_lock_requires_user";
        return "keyguard_dismiss_failed";
    }

    public static synchronized void releaseCommandLock(){
        try{
            if(commandLock!=null&&commandLock.isHeld())
                commandLock.release();
        }catch(Exception ignored){}
    }

    /** Optional dim keep-awake while persistent connection is live. */
    public static synchronized void setDimKeepAwake(Context c,
                                                    boolean on){
        PowerManager pm=(PowerManager)c.getSystemService(
            Context.POWER_SERVICE);
        if(pm==null) return;
        if(on){
            if(dimLock==null){
                dimLock=pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK
                    |PowerManager.ON_AFTER_RELEASE,
                    "MuseHands:dim");
                dimLock.setReferenceCounted(false);
            }
            if(!dimLock.isHeld()) dimLock.acquire();
        }else{
            try{
                if(dimLock!=null&&dimLock.isHeld()) dimLock.release();
            }catch(Exception ignored){}
        }
    }
    public static synchronized boolean dimKeepAwakeHeld(){
        return dimLock!=null&&dimLock.isHeld();
    }

    /**
     * Partial wake lock held while the persistent connection is
     * live (v0.4.0). Keeps the CPU schedulable with the screen off
     * so the listener and the reconnect watchdog keep running
     * instead of being frozen by Doze until the next user wake.
     * It does NOT turn the screen on and does not bypass Doze
     * network deferral on its own; the battery-optimisation
     * exemption is what exempts the app from Doze. Released on
     * Stop/revoke, service destroy, and in timed mode.
     */
    public static synchronized void setPersistentHold(Context c,
                                                      boolean on){
        PowerManager pm=(PowerManager)c.getSystemService(
            Context.POWER_SERVICE);
        if(pm==null) return;
        if(on){
            if(persistentLock==null){
                persistentLock=pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "MuseHands:persistent");
                persistentLock.setReferenceCounted(false);
            }
            if(!persistentLock.isHeld()) persistentLock.acquire();
        }else{
            try{
                if(persistentLock!=null&&persistentLock.isHeld())
                    persistentLock.release();
            }catch(Exception ignored){}
        }
    }
    public static synchronized boolean persistentHoldHeld(){
        return persistentLock!=null&&persistentLock.isHeld();
    }
}
