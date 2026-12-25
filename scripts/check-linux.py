"""Smoke-test the isolated fixture only. Never connect to a daily database or a school."""
from http.client import HTTPSConnection

import base64
import json
import secrets
import ssl
import time
import uuid

from linux import HOME, sql


def main():
    if (HOME / "pair-name").read_text() != "fixture":
        raise SystemExit("Fixture pairing required")
    pair = HOME / "fixture"
    remote = "127.0.0.1"
    ctx = ssl.create_default_context(cafile=str(pair / "ca.pem"))
    def call(path, status=200, body=None, auth=None):
        conn = HTTPSConnection(remote, 18773, context=ctx, timeout=7)
        headers = {"Content-Type": "application/json"}
        if auth:
            headers["Authorization"] = "Bearer " + auth
        try:
            conn.request("POST" if body else "GET", "/api/v1/" + path, body, headers)
            result = conn.getresponse()
            if result.status != status:
                raise RuntimeError(f"Expected {status}, got {result.status} for {path}")
            return result.readline() if path.startswith("friendship/events") else result.read()
        finally:
            conn.close()

    try:
        call("health")
    except ssl.SSLError as e:
        if e.reason not in ("TLSV13_ALERT_CERTIFICATE_REQUIRED", "SSLV3_ALERT_HANDSHAKE_FAILURE"):
            raise
    else:
        raise RuntimeError("Unpaired request accepted")
    ctx.load_cert_chain(pair / "client.pem", HOME / "lab.key")
    if not json.loads(call("health"))["ok"]:
        raise RuntimeError("DB unavailable")
    call("auth/register", 404, b"{}")
    call("me", 401)
    admin = HTTPSConnection(remote, 18766, context=ssl.create_default_context(cafile=str(HOME / "admin-ca.pem")))
    admin.request("GET", "/")
    if admin.getresponse().status != 200:
        raise RuntimeError("admin unavailable")
    admin.close()
    print("mTLS, registration, anonymous session, admin HTTPS OK")
    fake = "lab-" + secrets.token_hex(8)
    token = secrets.token_hex(32)
    item = uuid.uuid4()
    size = 262144
    # An opaque synthetic image payload tests byte-for-byte transfer, not decoding.
    sql("db", f"""BEGIN;
        INSERT INTO app_account(username,school_subject) VALUES ('{fake}',sha256(convert_to('{fake}','UTF8')));
        INSERT INTO app_session(digest,account_id,school_login)
            SELECT sha256(convert_to('{token}','UTF8')),id,true FROM app_account WHERE username='{fake}';
        INSERT INTO academic.enrollment_verification(account,subject,gender,enrolled,checked_at,valid_until)
            SELECT id,school_subject,'male',true,now(),now()+interval '1 hour' FROM app_account WHERE username='{fake}';
        INSERT INTO friendship.profile(account) SELECT id FROM app_account WHERE username='{fake}';
        INSERT INTO friendship.event(account,kind) SELECT id,'expiry' FROM app_account WHERE username='{fake}';
        INSERT INTO market.profile(account_id) SELECT id FROM app_account WHERE username='{fake}';
        INSERT INTO market.grp(id,seller,school) SELECT '{item}',id,'hitwh' FROM app_account WHERE username='{fake}';
        INSERT INTO market.item(id,scope,title,price,category,condition,description,place,photo)
            VALUES ('{item}','campus','fixture',1,'test','test','','',decode(repeat('ab',{size}),'hex'));
        COMMIT;""")
    try:
        start = time.monotonic()
        data = json.loads(call("market/photo/" + str(item), auth=token))
        if base64.b64decode(data["jpeg"]) != b"\xab" * size:
            raise RuntimeError("Image mismatch")
        print("256 KiB photo transfer ms", round(1000 * (time.monotonic()-start)))
        for _ in range(2):
            start = time.monotonic()
            event = call("friendship/events?after=0", auth=token)
            if not event.startswith(b"id:"):
                raise RuntimeError("Missing event ID")
            print("SSE resume ms", round(1000 * (time.monotonic()-start)))
    finally:
        sql("db", f"""DELETE FROM market.grp WHERE id='{item}';
            DELETE FROM market.profile WHERE account_id=(SELECT id FROM app_account WHERE username='{fake}');
            DELETE FROM app_account WHERE username='{fake}'""")


if __name__ == "__main__":
    main()
