package com.prashantroy.musehands;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
public class ReplayDb extends SQLiteOpenHelper {
    public ReplayDb(Context c){super(c,"replay.db",null,1);}
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE replay(command_id TEXT PRIMARY KEY, expires_at INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int o,int n){}
    /**
     * Persisted replay check. Query and insert run in one transaction.
     * Actual v0.1.1/v0.1.2 root cause (Gemini-verified): the prune
     * predicate bound now as TEXT against the affinity-free expression
     * expires_at + 5, so integer < text was always true and every row
     * was pruned before exists() ran. The earlier INSERT OR IGNORE
     * rowid theory was refuted when v0.1.2 still replayed. Explicit
     * query plus insertOrThrow is kept as hygiene. Fail closed on any
     * database error.
     */
    public synchronized boolean checkAndAdd(String id,long expiresAt,long now){
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try{
            boolean fresh=ReplayGate.checkAndAdd(new ReplayGate.Store(){
                @Override public void pruneExpired(long n){
                    // CAST is load-bearing: Android binds delete() args as
                    // TEXT, and the expression expires_at + 5 has no column
                    // affinity, so in SQLite integer < text is always true
                    // and every replay row was pruned before exists() ran.
                    db.delete("replay","expires_at + 5 < CAST(? AS INTEGER)",
                            new String[]{String.valueOf(n)});
                }
                @Override public boolean exists(String canonicalId){
                    try(Cursor c=db.rawQuery(
                            "SELECT 1 FROM replay WHERE command_id=? COLLATE NOCASE LIMIT 1",
                            new String[]{canonicalId})){
                        return c.moveToFirst();
                    }
                }
                @Override public void insert(String canonicalId,long exp){
                    ContentValues v=new ContentValues();
                    v.put("command_id",canonicalId);
                    v.put("expires_at",exp);
                    db.insertOrThrow("replay",null,v);
                }
            },id,expiresAt,now);
            if(fresh) db.setTransactionSuccessful();
            return fresh;
        }catch(Exception e){
            return false;
        }finally{
            db.endTransaction();
        }
    }
}
