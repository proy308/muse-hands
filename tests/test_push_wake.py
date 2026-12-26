#!/usr/bin/env python3
"""Offline tests for helper/push_wake.py: JWT shape + RS256
signature verifiable with openssl, message body is a bare wake
ping with no command content. No network, no real credentials."""
import importlib.util, json, pathlib, subprocess, sys, tempfile, time

ROOT = pathlib.Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location(
    "push_wake", ROOT / "helper/push_wake.py")
pw = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pw)

passed = 0
def check(name, cond):
    global passed
    if not cond:
        raise AssertionError(name)
    passed += 1
    print("PASS " + name)

with tempfile.TemporaryDirectory() as d:
    key = f"{d}/sa.pem"
    subprocess.run(["openssl", "genrsa", "-out", key, "2048"],
                   check=True, capture_output=True)
    sa = {"client_email": "test@example.iam.gserviceaccount.com",
          "private_key": pathlib.Path(key).read_text(),
          "project_id": "test-project",
          "token_uri": "https://oauth2.googleapis.com/token"}
    now = int(time.time())
    jwt = pw.make_jwt(sa, now)
    parts = jwt.split(".")
    check("jwt has 3 parts", len(parts) == 3)
    import base64
    def ub64(s):
        return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))
    header = json.loads(ub64(parts[0]))
    claims = json.loads(ub64(parts[1]))
    check("jwt alg rs256", header.get("alg") == "RS256")
    check("jwt iss is service account", claims.get("iss") == sa["client_email"])
    check("jwt scope is fcm send", claims.get("scope") == pw.SCOPE)
    check("jwt exp one hour", claims.get("exp") - claims.get("iat") == 3600)
    msg = f"{d}/msg"; sig = f"{d}/sig"
    pathlib.Path(msg).write_bytes((parts[0] + "." + parts[1]).encode())
    pathlib.Path(sig).write_bytes(ub64(parts[2]))
    pub = f"{d}/pub.pem"
    subprocess.run(["openssl", "rsa", "-in", key, "-pubout", "-out", pub],
                   check=True, capture_output=True)
    p = subprocess.run(["openssl", "dgst", "-sha256", "-verify", pub,
                        "-signature", sig, msg], capture_output=True)
    check("jwt signature verifies", p.returncode == 0)
    body = pw.build_message("device-token-123", now)
    m = body["message"]
    check("message high priority", m["android"]["priority"] == "HIGH")
    check("message data is bare wake",
          m["data"] == {"type": "wake", "sent_at": str(now)})
    check("message has no notification payload", "notification" not in m)
    check("message token addressed", m["token"] == "device-token-123")
print(f"{passed} push wake tests passed")
