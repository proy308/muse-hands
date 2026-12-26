#!/usr/bin/env python3
import json,pathlib,subprocess,sys,tempfile,time,urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
def run(cmd,check=True):
    p=subprocess.run(cmd,capture_output=True,text=True)
    if check and p.returncode: raise SystemExit(f"failed {cmd}\n{p.stdout}\n{p.stderr}")
    return p
with tempfile.TemporaryDirectory() as d:
    key=f"{d}/key.pem"; pub=f"{d}/pub.b64"
    out=json.loads(run([sys.executable,str(ROOT/"helper/s22ctl.py"),"keygen","--key",key,"--public-out",pub]).stdout)
    mock=subprocess.Popen([sys.executable,str(ROOT/"helper/mock_server.py"),"--port","18765","--public-key-b64",out["public_key_b64"],"--session","test-session"],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
    try:
        time.sleep(0.5)
        base=[sys.executable,str(ROOT/"helper/s22ctl.py"),"status","--url","http://127.0.0.1:18765/v1/command","--session","test-session","--key",key,"--id","11111111-1111-4111-8111-111111111111"]
        r=run(base); assert json.loads(r.stdout)["ok"],r.stdout; print("PASS helper status")
        r=run(base,check=False); assert "replay" in r.stdout,r.stdout; print("PASS helper replay rejected")
        wrong=[sys.executable,str(ROOT/"helper/s22ctl.py"),"status","--url","http://127.0.0.1:18765/v1/command","--session","nope","--key",key]
        r=run(wrong,check=False); assert "wrong_session" in r.stdout; print("PASS wrong session rejected")
        expired=[sys.executable,str(ROOT/"helper/s22ctl.py"),"status","--url","http://127.0.0.1:18765/v1/command","--session","test-session","--key",key,"--issued-offset","-120"]
        r=run(expired,check=False); assert "command_expired" in r.stdout; print("PASS expired command rejected")
        # wrong key
        key2=f"{d}/key2.pem"; pub2=f"{d}/pub2.b64"
        run([sys.executable,str(ROOT/"helper/s22ctl.py"),"keygen","--key",key2,"--public-out",pub2])
        wk=[sys.executable,str(ROOT/"helper/s22ctl.py"),"status","--url","http://127.0.0.1:18765/v1/command","--session","test-session","--key",key2]
        r=run(wk,check=False); assert "bad_signature" in r.stdout; print("PASS wrong key rejected")
        obs=[sys.executable,str(ROOT/"helper/s22ctl.py"),"observe","--url","http://127.0.0.1:18765/v1/command","--session","test-session","--key",key,"--package","com.example.app","--limit","50"]
        r=run(obs); body=json.loads(r.stdout); assert body["ok"] and body["elements"][0]["text"]=="Search"; print("PASS helper observe")
        tap=[sys.executable,str(ROOT/"helper/s22ctl.py"),"tap","--url","http://127.0.0.1:18765/v1/command","--session","test-session","--key",key,"--package","com.example.app","--snapshot","11111111-1111-4111-8111-111111111111","--element","e1","--approved"]
        r=run(tap); assert json.loads(r.stdout)["action"]=="tap_element"; print("PASS helper tap approved")
        # Persistent config: write once, reuse without url/session.
        cfg=f"{d}/config.json"
        run([sys.executable,str(ROOT/"helper/s22ctl.py"),"config","--url","http://127.0.0.1:18765/v1/command","--session","test-session","--key",key,"--out",cfg])
        r=run([sys.executable,str(ROOT/"helper/s22ctl.py"),"status","--config",cfg])
        assert json.loads(r.stdout)["ok"],r.stdout; print("PASS helper persistent config")
        # Screenshot saves JPEG file, prints metadata only.
        shot=f"{d}/shot.jpg"
        r=run([sys.executable,str(ROOT/"helper/s22ctl.py"),"screenshot","--config",cfg,"--package","com.tesco.grocery.view","--out",shot])
        body=json.loads(r.stdout)
        assert body["saved_to"]==shot and "image_base64" not in body,body
        assert pathlib.Path(shot).read_bytes().startswith(b"\xff\xd8")
        print("PASS helper screenshot saves jpeg metadata only")
        # Coordinate tap bound to screenshot snapshot.
        r=run([sys.executable,str(ROOT/"helper/s22ctl.py"),"tap-at","--config",cfg,"--package","com.tesco.grocery.view","--snapshot",body["snapshot_id"],"--x","320","--y","45","--label","In-store tab"])
        assert json.loads(r.stdout)["action"]=="tap_at",r.stdout
        print("PASS helper tap-at")
        # Consequential coordinate tap without approval refused locally.
        r=run([sys.executable,str(ROOT/"helper/s22ctl.py"),"tap-at","--config",cfg,"--package","com.tesco.grocery.view","--snapshot",body["snapshot_id"],"--x","500","--y","900","--label","Checkout","--consequential"],check=False)
        assert r.returncode!=0 and "approved" in (r.stdout+r.stderr),r.stdout+r.stderr
        print("PASS helper consequential tap-at needs approval")
        # Coordinate tap without label refused locally (v0.3.1).
        r=run([sys.executable,str(ROOT/"helper/s22ctl.py"),"tap-at","--config",cfg,"--package","com.tesco.grocery.view","--snapshot",body["snapshot_id"],"--x","320","--y","45"],check=False)
        assert r.returncode!=0 and "label" in (r.stdout+r.stderr),r.stdout+r.stderr
        print("PASS helper tap-at requires label")
        r=run([sys.executable,str(ROOT/"helper/s22ctl.py"),"type-text","--config",cfg,"--package","com.tesco.grocery.view","--text","oats"])
        assert json.loads(r.stdout)["action"]=="type_text",r.stdout
        print("PASS helper type-text")
        # v0.4.0 wake command: self-package only, returns woke status.
        r=run([sys.executable,str(ROOT/"helper/s22ctl.py"),"wake","--config",cfg])
        wake_body=json.loads(r.stdout)
        assert wake_body["ok"] and wake_body["action"]=="wake" and wake_body["woke"],wake_body
        print("PASS helper wake")
        # Wake aimed at another package is denied (self only).
        r=run([sys.executable,str(ROOT/"helper/s22ctl.py"),"wake","--config",cfg,"--package","com.tesco.grocery.view"],check=False)
        assert "package_denied" in r.stdout,r.stdout
        print("PASS helper wake self only")
        # v0.3.2: tap-at omits duration by default (phone 80ms tap),
        # explicit duration is preserved.
        env=json.loads(run([sys.executable,str(ROOT/"helper/s22ctl.py"),"tap-at","--config",cfg,"--package","com.tesco.grocery.view","--snapshot",body["snapshot_id"],"--x","500","--y","458","--label","Search","--print-envelope"]).stdout)
        assert "duration_ms" not in env["body"]["action"],env
        print("PASS helper tap-at omits duration default")
        env=json.loads(run([sys.executable,str(ROOT/"helper/s22ctl.py"),"tap-at","--config",cfg,"--package","com.tesco.grocery.view","--snapshot",body["snapshot_id"],"--x","500","--y","458","--label","Search","--duration-ms","100","--print-envelope"]).stdout)
        assert env["body"]["action"]["duration_ms"]==100,env
        print("PASS helper tap-at explicit duration")
    finally:
        mock.terminate()
print("17 helper tests passed")
