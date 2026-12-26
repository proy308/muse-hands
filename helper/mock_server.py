#!/usr/bin/env python3
"""Local mock implementing same envelope/policy checks, for helper tests only."""
import argparse,base64,json,time
from http.server import BaseHTTPRequestHandler,HTTPServer
DER_PREFIX=bytes.fromhex("302a300506032b6570032100")
class Ctx: pub=None; session="test-session"; seen=set()
def signing_bytes(raw): return b"muse-hands-v1\nPOST\n/v1/command\n"+raw
def strict_loads(raw):
    def hook(pairs):
        o={}
        for k,v in pairs:
            if k in o: raise ValueError("duplicate")
            o[k]=v
        return o
    return json.loads(raw,object_pairs_hook=hook)
def verify(pub,msg,sig):
    import subprocess,tempfile,os
    der=DER_PREFIX+pub
    pem=b"-----BEGIN PUBLIC KEY-----\n"+base64.encodebytes(der)+b"-----END PUBLIC KEY-----\n"
    with tempfile.TemporaryDirectory() as d:
        open(d+"/pub.pem","wb").write(pem); open(d+"/msg","wb").write(msg); open(d+"/sig","wb").write(sig)
        p=subprocess.run(["openssl","pkeyutl","-verify","-pubin","-inkey",d+"/pub.pem","-rawin","-in",d+"/msg","-sigfile",d+"/sig"],capture_output=True)
        return p.returncode==0
class H(BaseHTTPRequestHandler):
    def log_message(self,*a): pass
    def do_POST(self):
        length=int(self.headers.get("Content-Length",0))
        if length>16384:return self.reply(413,{"ok":False,"error":"bad_length"})
        body=self.rfile.read(length)
        sig=base64.urlsafe_b64decode(self.headers.get("X-Muse-Signature","")+"==")
        if not verify(Ctx.pub,signing_bytes(body),sig):
            return self.reply(403,{"ok":False,"error":"bad_signature"})
        try:e=strict_loads(body)
        except Exception:return self.reply(403,{"ok":False,"error":"bad_request"})
        now=int(time.time()); err=None
        if e.get("v")!=1:err="bad_envelope"
        elif e.get("issued_at",0)>now+5:err="issued_in_future"
        elif e.get("expires_at",0)-e.get("issued_at",0)>30:err="bad_expiry_window"
        elif e.get("session")!=Ctx.session:err="wrong_session"
        elif e.get("expires_at",0)<=now:err="command_expired"
        elif e.get("action",{}).get("type") not in ("status","observe_self","wake","observe","open_app","tap_element","long_press_element","set_text","ime_action","scroll","swipe","back","home","wait_for_text","screenshot","tap_at","long_press_at","type_text"):err="action_denied"
        elif e.get("action",{}).get("type") in ("status","observe_self","wake") and e.get("expected_package")!="com.prashantroy.musehands":err="package_denied"
        elif e.get("expected_package") in ("com.whatsapp","com.android.settings"):err="package_blocked"
        elif e.get("id") in Ctx.seen:err="replay"
        if err:return self.reply(403,{"ok":False,"error":err})
        Ctx.seen.add(e["id"])
        action=e["action"]["type"]
        body={"ok":True,"action":action,"phase":2,"mock":True,
              "package":e.get("expected_package")}
        if action=="observe":
            body.update({"snapshot_id":"11111111-1111-4111-8111-111111111111",
                         "total_elements":1,"offset":e["action"].get("offset",0),
                         "returned":1,"truncated":False,"next_offset":None,
                         "elements":[{"id":"e1","role":"button","text":"Search",
                                      "bounds":[0,0,100,50],"clickable":True}]})
        if action=="wait_for_text": body.update({"found":True,"elapsed_ms":1})
        if action=="wake": body.update({"woke":True,"was_screen_on":False,
                                        "was_keyguard_locked":False})
        if action=="screenshot":
            # 1x1 JPEG
            jpg=base64.b64decode("/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////2wBDAf//////////////////////////////////////////////////////////////////////////////////////wAARCAABAAEDASIAAhEBAxEB/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/xAAUAQEAAAAAAAAAAAAAAAAAAAAA/8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAwDAQACEQMRAD8AvwH/2Q==")
            body.update({"snapshot_id":"22222222-2222-4222-8222-222222222222",
                         "width":1080,"height":2340,"screen_hash":"mockhash",
                         "timestamp_ms":int(time.time()*1000),"format":"jpeg",
                         "image_base64":base64.b64encode(jpg).decode()})
        if action in ("tap_at","long_press_at","type_text"):
            body.update({"action_performed":True,
                         "expected_package":e.get("expected_package"),
                         "foreground_package_after":e.get("expected_package"),
                         "package_match_after":True})
        self.reply(200,body)
    def reply(self,code,obj):
        b=json.dumps(obj).encode();self.send_response(code);self.send_header("Content-Type","application/json")
        self.send_header("Content-Length",str(len(b)));self.end_headers();self.wfile.write(b)
if __name__=="__main__":
    ap=argparse.ArgumentParser();ap.add_argument("--port",type=int,default=8765)
    ap.add_argument("--public-key-b64",required=True);ap.add_argument("--session",default="test-session")
    a=ap.parse_args();Ctx.pub=base64.b64decode(a.public_key_b64);Ctx.session=a.session
    print(f"mock on 127.0.0.1:{a.port}",flush=True)
    HTTPServer(("127.0.0.1",a.port),H).serve_forever()
