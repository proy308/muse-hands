package com.prashantroy.musehands;

import android.app.Activity;
import android.app.KeyguardManager;
import android.os.Bundle;

/** Transient show-when-locked activity: turns screen on and asks
 *  Android to dismiss a non-secure keyguard, then finishes.
 *  Secure keyguard shows the system credential prompt to Prashant
 *  only; Muse never enters PIN/pattern/password. */
public class WakeActivity extends Activity {
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        KeyguardManager kg=(KeyguardManager)getSystemService(
            KEYGUARD_SERVICE);
        if(kg==null||!kg.isKeyguardLocked()){
            WakeController.dismissSucceeded=true;
            signal();
            finish();
            return;
        }
        if(kg.isKeyguardSecure()){
            // Do not prompt for credential on Muse's behalf.
            WakeController.dismissSucceeded=false;
            signal();
            finish();
            return;
        }
        kg.requestDismissKeyguard(this,
            new KeyguardManager.KeyguardDismissCallback(){
                @Override public void onDismissSucceeded(){
                    WakeController.dismissSucceeded=true;
                    signal(); finish();
                }
                @Override public void onDismissCancelled(){
                    WakeController.dismissSucceeded=false;
                    signal(); finish();
                }
                @Override public void onDismissError(){
                    WakeController.dismissSucceeded=false;
                    signal(); finish();
                }
            });
    }
    private void signal(){
        java.util.concurrent.CountDownLatch latch=
            WakeController.dismissLatch;
        if(latch!=null) latch.countDown();
    }
}
