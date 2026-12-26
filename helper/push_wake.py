#!/usr/bin/env python3
"""Send an FCM wake ping to the S22 Muse Hands app (v0.4.0).

The ping is a doorbell, not a key: a high-priority data message
{"type":"wake"} and nothing else. It can only make the phone app
restart its persistent connection (and only if Prashant left one
live). All real commands still go over the signed Tailscale
channel via s22ctl.py and are validated phone-side as before.

Auth: Firebase service-account key that Prashant generates in his
own Firebase console. Expected at
~/.config/muse-hands/firebase-service-account.json (mode 0600,
never commit it, never paste it into chat). The device FCM token
comes from the phone: read it from `s22ctl.py status` (push_token)
and pass --token, or keep it in
~/.config/muse-hands/push-token.txt and use the default
--token-file.

Usage:
  python3 helper/push_wake.py [--token <fcm-token>]
      [--service-account ~/.config/muse-hands/firebase-service-account.json]
"""
import argparse, base64, json, os, pathlib, subprocess, sys, tempfile, time
import urllib.request

DEFAULT_SA = os.path.expanduser(
    "~/.config/muse-hands/firebase-service-account.json")
DEFAULT_TOKEN_FILE = os.path.expanduser(
    "~/.config/muse-hands/push-token.txt")
SCOPE = "https://www.googleapis.com/auth/firebase.messaging"

def b64u(b):
    return base64.urlsafe_b64encode(b).decode().rstrip("=")

def load_service_account(path):
    doc = json.loads(pathlib.Path(path).read_text())
    for field in ("client_email", "private_key", "project_id"):
        if not doc.get(field):
            raise SystemExit(f"service account file missing {field}")
    return doc

def sign_rs256(key_pem, data):
    with tempfile.NamedTemporaryFile(delete=False) as f:
        f.write(key_pem.encode()); name = f.name
    os.chmod(name, 0o600)
    try:
        p = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", name],
            input=data, capture_output=True)
        if p.returncode:
            raise SystemExit("openssl sign failed: "
                             + p.stderr.decode(errors="replace"))
        return p.stdout
    finally:
        os.unlink(name)

def make_jwt(sa, now):
    header = {"alg": "RS256", "typ": "JWT"}
    claims = {"iss": sa["client_email"], "scope": SCOPE,
              "aud": sa.get("token_uri",
                            "https://oauth2.googleapis.com/token"),
              "iat": now, "exp": now + 3600}
    signing_input = (b64u(json.dumps(header, separators=(",", ":")).encode())
                     + "." + b64u(json.dumps(
                         claims, separators=(",", ":")).encode()))
    sig = sign_rs256(sa["private_key"], signing_input.encode())
    return signing_input + "." + b64u(sig)

def get_access_token(sa, now):
    jwt = make_jwt(sa, now)
    body = ("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type"
            "%3Ajwt-bearer&assertion=" + jwt).encode()
    req = urllib.request.Request(
        sa.get("token_uri", "https://oauth2.googleapis.com/token"),
        data=body,
        headers={"Content-Type": "application/x-www-form-urlencoded"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read())["access_token"]

def build_message(token, now):
    return {"message": {
        "token": token,
        "data": {"type": "wake", "sent_at": str(now)},
        "android": {"priority": "HIGH"}}}

def send_wake(sa, token, now=None):
    now = int(time.time()) if now is None else now
    access = get_access_token(sa, now)
    url = ("https://fcm.googleapis.com/v1/projects/"
           f"{sa['project_id']}/messages:send")
    req = urllib.request.Request(
        url, data=json.dumps(build_message(token, now)).encode(),
        headers={"Authorization": "Bearer " + access,
                 "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return json.loads(resp.read())
    except urllib.error.HTTPError as e:
        raise SystemExit(f"FCM send failed {e.code}: "
                         + e.read().decode(errors="replace"))

def main():
    ap = argparse.ArgumentParser(prog="push_wake")
    ap.add_argument("--service-account", default=DEFAULT_SA)
    ap.add_argument("--token", help="device FCM token (from s22ctl status)")
    ap.add_argument("--token-file", default=DEFAULT_TOKEN_FILE)
    args = ap.parse_args()
    token = args.token
    if not token and args.token_file and os.path.exists(args.token_file):
        token = pathlib.Path(args.token_file).read_text().strip()
    if not token:
        raise SystemExit("need --token or a token file at "
                         f"{args.token_file} (get the token from "
                         "`s22ctl.py status`, field push_token)")
    sa = load_service_account(args.service_account)
    result = send_wake(sa, token)
    print(json.dumps({"sent": True,
                      "message": result.get("name"),
                      "project": sa["project_id"]}, indent=2))

if __name__ == "__main__":
    main()
