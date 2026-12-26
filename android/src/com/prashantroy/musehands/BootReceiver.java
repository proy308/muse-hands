package com.prashantroy.musehands;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Resumes a persistent connection after reboot or app update.
 *  Does nothing unless Prashant left a live connection enabled;
 *  Stop/revoke clears that flag, so a stopped connection never
 *  resurrects. Locked screen still rejects control commands. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent){
        if(intent==null||intent.getAction()==null) return;
        String action=intent.getAction();
        if(!Intent.ACTION_BOOT_COMPLETED.equals(action)
                &&!Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
            return;
        if(!State.connectionLive(context)) return;
        State.audit(context,"connection_boot_restart",
            State.sessionId(context),action);
        Intent svc=new Intent(context,LeaseService.class)
            .setAction(LeaseService.ACTION_START);
        try{ context.startForegroundService(svc); }
        catch(Exception e){
            State.audit(context,"connection_boot_restart_failed",
                State.sessionId(context),""+e);
        }
    }
}
