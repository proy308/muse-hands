#!/usr/bin/env python3
"""Muse-side helper. Signs Ed25519 envelopes with OpenSSL; no third-party Python deps.
Persistent config (~/.config/muse-hands/config.json) holds endpoint/session/key/proxy
so future Muse turns connect without a screenshot of the phone."""
import argparse, base64, hashlib, json, os, socket, subprocess, sys, tempfile, time, urllib.parse, uuid, pathlib

SELF_PACKAGE="com.prashantroy.musehands"

def b64u(b): return base64.urlsafe_b64encode(b).decode().rstrip("=")
def signing_bytes(raw):
    return b"muse-hands-v1\nPOST\n/v1/command\n"+raw
def fingerprint(raw):
    h=hashlib.sha256(raw).digest()[:8]
    return ":".join(f"{b:02x}" for b in h)
def run(cmd, inp=None):
    p=subprocess.run(cmd,input=inp,capture_output=True)
    if p.returncode: raise SystemExit(p.stderr.decode(errors='replace') or "command failed")
    return p.stdout
def keygen(args):
    key=pathlib.Path(args.key); pub=pathlib.Path(args.public_out)
    if key.exists() and not args.force: raise SystemExit(f"refusing to overwrite {key}; use --force")
    key.parent.mkdir(parents=True,exist_ok=True)
    pub.parent.mkdir(parents=True,exist_ok=True)
    old_umask=os.umask(0o077)
    try:
        run(["openssl","genpkey","-algorithm","ED25519","-out",str(key)])
    finally:
        os.umask(old_umask)
    os.chmod(key,0o600)
    der=run(["openssl","pkey","-in",str(key),"-pubout","-outform","DER"])
    raw=der[-32:]
    pub.write_text(base64.b64encode(raw).decode()+"\n")
    print(json.dumps({"private_key":str(key),"public_key_b64":base64.b64encode(raw).decode(),
                      "fingerprint":fingerprint(raw),"pairing_payload":json.dumps({"v":1,"name":"Muse","public_key_b64":base64.b64encode(raw).decode(),"fingerprint":fingerprint(raw)})},indent=2))
def sign(key,msg):
    with tempfile.NamedTemporaryFile(delete=False) as f:
        f.write(msg); name=f.name
    try:
        return run(["openssl","pkeyutl","-sign","-inkey",key,"-rawin","-in",name])
    finally: os.unlink(name)
def make_envelope(args):
    now=int(time.time())+args.issued_offset
    action={"type":args.action}
    if getattr(args,"approved",False): action["approved"]=True
    if getattr(args,"snapshot",None): action["snapshot_id"]=args.snapshot
    if getattr(args,"element",None): action["element"]=args.element
    if args.action=="observe":
        if getattr(args,"offset",0): action["offset"]=args.offset
        if getattr(args,"limit",None): action["limit"]=args.limit
    if args.action in ("set_text","wait_for_text"):
        action["text"]=args.text
    if args.action=="scroll": action["direction"]=args.direction
    if args.action=="swipe":
        action.update({"x1":args.x1,"y1":args.y1,"x2":args.x2,"y2":args.y2,
                       "duration_ms":args.duration_ms or 300})
    if args.action=="wait_for_text": action["timeout_ms"]=args.timeout_ms
    if args.action in ("tap_at","long_press_at"):
        action.update({"x":args.x,"y":args.y,
                       "coordinate_space":args.coordinate_space})
        # Omit duration by default: phone default is a 120ms tap.
        # The old helper forced 300ms, a stationary near-long-press
        # that canvas apps may ignore as a tap.
        if args.duration_ms is not None:
            action["duration_ms"]=args.duration_ms
        action["label"]=args.label.strip()
        if getattr(args,"consequential",False):
            action["consequential"]=True
    if args.action=="type_text": action["text"]=args.text
    env={"v":1,"id":args.id or str(uuid.uuid4()),"issued_at":now,"expires_at":now+args.ttl,
         "session":args.session,"expected_package":args.package,"action":action}
    raw=json.dumps(env,separators=(",",":"),ensure_ascii=False).encode()
    return env,raw,b64u(sign(args.key,signing_bytes(raw)))
def status_is_200(status):
    parts=status.split()
    return len(parts)>=2 and parts[1]=="200"
DEFAULT_CONFIG=os.path.expanduser("~/.config/muse-hands/config.json")
def load_config(args):
    # Explicit url+session must not inherit proxy/key from an
    # unrelated saved config (broke helper tests once a persistent
    # config existed, and could route a test phone via prod proxy).
    explicit=getattr(args,"url",None) and getattr(args,"session",None)
    path=getattr(args,"config",None) or os.environ.get(
        "MUSE_HANDS_CONFIG",None if explicit else DEFAULT_CONFIG)
    cfg={}
    if path and os.path.exists(path):
        cfg=json.loads(pathlib.Path(path).read_text())
    for field in ("url","session","key","proxy"):
        if not getattr(args,field,None) and cfg.get(field):
            setattr(args,field,cfg[field])
    if not getattr(args,"key",None):
        args.key=os.path.expanduser("~/.config/muse-hands/ed25519.pem")
    if not getattr(args,"url",None) or not getattr(args,"session",None):
        raise SystemExit("need --url and --session, or a config file "
                         f"({path}); create one with: s22ctl config "
                         "--url http://<ip>:8765/v1/command "
                         "--session <id> [--proxy http://<host>:3130]")
    return args
def write_config(args):
    path=pathlib.Path(args.out or DEFAULT_CONFIG)
    path.parent.mkdir(parents=True,exist_ok=True)
    cfg={"url":args.url,"session":args.session,
         "key":args.key or os.path.expanduser(
             "~/.config/muse-hands/ed25519.pem")}
    if args.proxy: cfg["proxy"]=args.proxy
    old_umask=os.umask(0o077)
    try: path.write_text(json.dumps(cfg,indent=2)+"\n")
    finally: os.umask(old_umask)
    os.chmod(path,0o600)
    print(json.dumps({"config":str(path),"url":cfg["url"],
                      "session":cfg["session"],
                      "proxy":cfg.get("proxy")},indent=2))
def send(args):
    load_config(args)
    env,raw,sig=make_envelope(args)
    if args.print_envelope:
        print(json.dumps({"body":env,"signature":sig},indent=2)); return
    u=urllib.parse.urlparse(args.url)
    if u.scheme!="http" or not u.hostname: raise SystemExit("url must be http://<s22-tailnet-ip>:8765/v1/command")
    target_host=u.hostname; target_port=u.port or 80; path=u.path or "/v1/command"
    if path!="/v1/command": raise SystemExit("path must be /v1/command")
    request=(f"POST /v1/command HTTP/1.1\r\nHost: {target_host}:{target_port}\r\n"
             f"Content-Type: application/json\r\nContent-Length: {len(raw)}\r\n"
             f"X-Muse-Signature: {sig}\r\nConnection: close\r\n\r\n").encode()+raw
    if args.proxy:
        pu=urllib.parse.urlparse(args.proxy)
        proxy_host=pu.hostname; proxy_port=pu.port or 3130
        sock=socket.create_connection((proxy_host,proxy_port),timeout=15)
        connect=f"CONNECT {target_host}:{target_port} HTTP/1.1\r\nHost: {target_host}:{target_port}\r\n\r\n".encode()
        sock.sendall(connect)
        resp=b""
        while b"\r\n\r\n" not in resp and len(resp)<8192:
            chunk=sock.recv(4096)
            if not chunk: break
            resp+=chunk
        status=resp.split(b"\r\n",1)[0].decode(errors="replace")
        if not status_is_200(status):
            raise SystemExit(f"proxy CONNECT failed: {status}")
        # Any bytes after CONNECT headers would be tunnel data; Phase 0 server sends none before request.
    else:
        sock=socket.create_connection((target_host,target_port),timeout=15)
    with sock:
        sock.sendall(request)
        chunks=[]
        while True:
            chunk=sock.recv(16384)
            if not chunk: break
            chunks.append(chunk)
    data=b"".join(chunks)
    head,_,body=data.partition(b"\r\n\r\n")
    status=head.split(b"\r\n",1)[0].decode(errors="replace")
    if args.action=="screenshot" and status_is_200(status):
        obj=json.loads(body)
        b64=obj.pop("image_base64",None)
        if not b64: raise SystemExit("screenshot response had no image")
        jpeg=base64.b64decode(b64)
        if not jpeg.startswith(b"\xff\xd8"):
            raise SystemExit("screenshot payload is not JPEG")
        out=pathlib.Path(args.out)
        out.parent.mkdir(parents=True,exist_ok=True)
        out.write_bytes(jpeg); os.chmod(out,0o600)
        obj["saved_to"]=str(out); obj["bytes"]=len(jpeg)
        print(json.dumps(obj))
        return
    print(body.decode(errors="replace"))
    if not status_is_200(status):
        raise SystemExit(status)
def main():
    ap=argparse.ArgumentParser(prog="s22ctl")
    sub=ap.add_subparsers(dest="cmd",required=True)
    k=sub.add_parser("keygen"); k.add_argument("--key",default=os.path.expanduser("~/.config/muse-hands/ed25519.pem"))
    k.add_argument("--public-out",default="public-key.b64"); k.add_argument("--force",action="store_true"); k.set_defaults(fn=keygen)
    c=sub.add_parser("config",help="write persistent endpoint/session/key/proxy config")
    c.add_argument("--url",required=True); c.add_argument("--session",required=True)
    c.add_argument("--key"); c.add_argument("--proxy")
    c.add_argument("--out",help="default ~/.config/muse-hands/config.json")
    c.set_defaults(fn=write_config)
    commands={"status":"status","observe-self":"observe_self",
              "wake":"wake",
              "observe":"observe","open-app":"open_app","tap":"tap_element",
              "long-press":"long_press_element","set-text":"set_text",
              "ime-action":"ime_action","scroll":"scroll","swipe":"swipe",
              "back":"back","home":"home","wait-for-text":"wait_for_text",
              "screenshot":"screenshot","tap-at":"tap_at",
              "long-press-at":"long_press_at","type-text":"type_text"}
    for name,action in commands.items():
        s=sub.add_parser(name)
        s.add_argument("--url",help="or from --config / ~/.config/muse-hands/config.json")
        s.add_argument("--session",help="or from config")
        s.add_argument("--config",help="persistent config file path")
        s.add_argument("--key",help="or from config")
        s.add_argument("--proxy",help="Explicit HTTP CONNECT proxy, Muse Tailscale route e.g. http://proxy-host:3130")
        s.add_argument("--package",default=SELF_PACKAGE,
                       help="expected/target package (required for app actions)")
        s.add_argument("--id")
        s.add_argument("--approved",action="store_true",
                       help="Prashant approved consequential action in chat")
        s.add_argument("--snapshot",help="snapshot_id from observe")
        s.add_argument("--element",help="element id, e.g. e17")
        s.add_argument("--offset",type=int,default=0)
        s.add_argument("--limit",type=int)
        s.add_argument("--text")
        s.add_argument("--direction",default="forward",
                       choices=["forward","backward","up","down","left","right"])
        s.add_argument("--x1",type=int,default=500); s.add_argument("--y1",type=int,default=700)
        s.add_argument("--x2",type=int,default=500); s.add_argument("--y2",type=int,default=300)
        s.add_argument("--duration-ms",type=int,default=None,help="omit for phone default (120ms tap / 600ms long press / 300ms swipe)")
        s.add_argument("--timeout-ms",type=int,default=5000)
        s.add_argument("--x",type=int,default=500); s.add_argument("--y",type=int,default=500)
        s.add_argument("--coordinate-space",default="normalized",
                       choices=["normalized","pixel"])
        s.add_argument("--label",help="what is at these coordinates")
        s.add_argument("--consequential",action="store_true",
                       help="label action consequential; needs --approved")
        s.add_argument("--out",help="screenshot output JPEG path")
        s.add_argument("--ttl",type=int,default=30); s.add_argument("--issued-offset",type=int,default=0)
        s.add_argument("--print-envelope",action="store_true")
        s.set_defaults(fn=send,action=action)
    args=ap.parse_args()
    if getattr(args,"action",None)=="screenshot" and not args.out:
        raise SystemExit("screenshot requires --out <file.jpg>")
    if getattr(args,"action",None) in ("tap_at","long_press_at") \
            and not (args.label and args.label.strip()):
        raise SystemExit("tap-at/long-press-at requires non-empty "
                         "--label describing what is at the coordinates")
    if getattr(args,"action",None) in ("tap_at","long_press_at") \
            and args.consequential and not args.approved:
        raise SystemExit("consequential coordinate action requires "
                         "--approved after Prashant approves in chat")
    args.fn(args)
if __name__=="__main__": main()
