package com.prashantroy.musehands;

import android.content.Context;
import android.content.Intent;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import java.util.Map;

/**
 * FCM receiver for the wake channel. Declared in the manifest
 * with the MESSAGING_EVENT intent filter.
 *
 * Authority model (PushPolicy): a push is a doorbell, not a key.
 * On a bare {"type":"wake"} data message this service does ONE
 * thing: restart LeaseService if (and only if) Prashant left a
 * persistent connection live, so the listener reconnects and the
 * normal signed-command flow can proceed. It does not wake the
 * screen, dismiss keyguard, or perform any app action: those
 * still require a signed, validated command over Tailscale.
 * Pushes with any other payload are ignored whole.
 *
 * Play services starts this app's process to deliver a
 * high-priority data message even when the app was killed, which
 * is the one reachability gap the Tailscale channel cannot close
 * on its own (a dead process has no listener to connect to).
 */
public class PushWakeService extends FirebaseMessagingService {
    @Override public void onNewToken(String token){
        State.setPushToken(this,token);
        State.setPushState(this,"token_received");
    }
    @Override public void onMessageReceived(RemoteMessage message){
        Map<String,String> data=message==null?null:message.getData();
        if(!PushPolicy.isWakeData(data)){
            State.audit(this,"push_ignored","",
                data==null?"no_data":"not_wake_payload");
            return;
        }
        if(!PushPolicy.shouldReconnect(State.connectionLive(this))){
            State.audit(this,"push_wake_noop","",
                "connection_not_live");
            return;
        }
        State.audit(this,"push_wake_reconnect",
            State.sessionId(this),"restart_service");
        try{
            startForegroundService(new Intent(this,LeaseService.class)
                .setAction(LeaseService.ACTION_START));
        }catch(Exception e){
            State.audit(this,"push_wake_reconnect_failed",
                State.sessionId(this),""+e);
        }
    }
}
