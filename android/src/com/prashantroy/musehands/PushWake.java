package com.prashantroy.musehands;

import android.content.Context;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;

/**
 * Firebase bootstrap for the wake channel, deliberately manual.
 *
 * No FirebaseInitProvider is declared in the manifest: with the
 * checked-in placeholder config, Firebase is never initialised,
 * never touches the network, and v0.4.0 behaves exactly like
 * v0.3.5. Only when build.sh baked real values from Prashant's
 * google-services.json (PushPolicy.configState == configured)
 * does ensureInit build FirebaseOptions from those resources,
 * initialise the default app, and fetch the FCM token.
 *
 * Every Firebase call is guarded: any failure is recorded in
 * State push state/error and audited, and never propagates into
 * the bridge. The push channel is a recovery aid, not a
 * dependency of the signed-command path.
 */
public final class PushWake {
    private PushWake(){}
    private static volatile boolean attempted=false;

    public static String resource(Context c,String name){
        try{
            int id=c.getResources().getIdentifier(name,"string",
                c.getPackageName());
            return id==0?"":c.getString(id);
        }catch(Exception e){ return ""; }
    }
    public static String configState(Context c){
        return PushPolicy.configState(
            resource(c,"google_app_id"),
            resource(c,"gcm_defaultSenderId"),
            resource(c,"google_api_key"),
            resource(c,"google_project_id"));
    }
    public static synchronized void ensureInit(Context c){
        if(attempted) return;
        attempted=true;
        try{
            String state=configState(c);
            if(!PushPolicy.STATE_CONFIGURED.equals(state)){
                State.setPushState(c,
                    PushPolicy.STATE_NOT_CONFIGURED);
                return;
            }
            if(FirebaseApp.getApps(c).isEmpty()){
                FirebaseOptions options=new FirebaseOptions.Builder()
                    .setApplicationId(resource(c,"google_app_id"))
                    .setProjectId(resource(c,"google_project_id"))
                    .setApiKey(resource(c,"google_api_key"))
                    .setGcmSenderId(resource(c,"gcm_defaultSenderId"))
                    .build();
                FirebaseApp.initializeApp(c,options);
            }
            State.setPushState(c,"initialised");
            FirebaseMessaging.getInstance().getToken()
                .addOnCompleteListener(task->{
                    if(task.isSuccessful()
                            &&task.getResult()!=null){
                        State.setPushToken(c,task.getResult());
                        State.setPushState(c,"token_received");
                        State.setPushError(c,"");
                    }else{
                        Exception e=task.getException();
                        State.setPushState(c,"token_failed");
                        State.setPushError(c,e==null?"unknown"
                            :e.toString());
                        State.audit(c,"push_token_failed","",
                            e==null?"unknown":""+e);
                    }
                });
        }catch(Throwable t){
            // Push must never break the bridge.
            State.setPushState(c,"init_failed");
            State.setPushError(c,""+t);
            State.audit(c,"push_init_failed","",""+t);
        }
    }
}
