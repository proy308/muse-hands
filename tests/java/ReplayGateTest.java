import com.prashantroy.musehands.ReplayGate;
import java.util.*;
public class ReplayGateTest {
    static int passed=0;
    static void check(String name,Object actual,Object expected){
        if(!Objects.equals(actual,expected))
            throw new AssertionError(name+": expected "+expected+" got "+actual);
        passed++; System.out.println("PASS "+name);
    }
    static final class FakeStore implements ReplayGate.Store {
        final Map<String,Long> rows=new HashMap<>();
        boolean failInsert=false;
        public void pruneExpired(long now){rows.entrySet().removeIf(e->e.getValue()+5<now);}
        public boolean exists(String id){return rows.containsKey(id);}
        public void insert(String id,long expiresAt) throws Exception{
            if(failInsert) throw new Exception("simulated constraint failure");
            if(rows.putIfAbsent(id,expiresAt)!=null) throw new Exception("duplicate primary key");
        }
    }
    public static void main(String[] args){
        FakeStore store=new FakeStore();
        String id="38f904aa-ba0f-437f-a905-51d7183e75a5";
        check("first command accepted",ReplayGate.checkAndAdd(store,id,1030,1000),true);
        // Physical replay failure root cause was the TEXT-bound prune
        // predicate wiping rows (see tests/test_replay_sql.py); this gate
        // test covers the decision logic only.
        check("same UUID replay rejected",ReplayGate.checkAndAdd(store,id,1030,1001),false);
        check("UUID case variant replay rejected",
              ReplayGate.checkAndAdd(store,id.toUpperCase(Locale.ROOT),1030,1002),false);
        check("different UUID accepted",
              ReplayGate.checkAndAdd(store,"38f904aa-ba0f-437f-a905-51d7183e75a6",1030,1003),true);
        check("expired row pruned after skew",
              ReplayGate.checkAndAdd(store,id,1066,1036),true);
        FakeStore failing=new FakeStore(); failing.failInsert=true;
        check("store failure fails closed",
              ReplayGate.checkAndAdd(failing,id,1030,1000),false);
        check("empty id fails closed",ReplayGate.checkAndAdd(store,"",1030,1000),false);
        System.out.println(passed+" replay gate tests passed");
    }
}
