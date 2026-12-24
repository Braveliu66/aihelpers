"""Run against start-admin.ps1 -TestDatabase only. Synthetic, local data."""
from pathlib import Path
import secrets
import subprocess
import time
import requests
from argon2 import PasswordHasher
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.twofactor.totp import TOTP
from cryptography.hazmat.primitives.hashes import SHA1

folder = Path(".local/admin")
base = "https://127.0.0.1:18766"
client = requests.Session()
client.trust_env = False
client.headers["Origin"] = base
client.verify = str(folder / "server.pem")

def sql(statement):
    return subprocess.run(["docker", "exec", "-i", "youpu-admin-test-db-test-1", "psql",
        "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d", "aihelper_test"],
        input=statement, encoding="utf8", capture_output=True, check=True).stdout.strip()

def request(path, data=None, expected=200):
    res = client.request("GET" if data is None else "POST",base+"/api/v1/admin/"+path,json=data,timeout=12)
    assert res.status_code == expected, (path,res.status_code,res.text[:90] if res.status_code>=400 else "")
    return res.json()

def setup():
    if sql("select current_database()") != "aihelper_test":
        raise RuntimeError("isolated test database required")
    password=secrets.token_urlsafe(24)
    raw=secrets.token_bytes(20)
    nonce=secrets.token_bytes(12)
    enc=nonce+AESGCM(bytes.fromhex((folder/"master").read_text())).encrypt(nonce,raw,None)
    digest=PasswordHasher(time_cost=2,memory_cost=19456,parallelism=1).hash(password)
    sql(f"""INSERT INTO management.owner(username,hash,secret) VALUES('preview','{digest}',decode('{enc.hex()}','hex'))
        ON CONFLICT(singleton) DO UPDATE SET hash=excluded.hash,secret=excluded.secret,last_step=0;
        UPDATE campus.feed_term SET starts=current_date-30,ends=current_date+30;
        UPDATE campus.feed_source SET enabled=true,approval='isolated',allowed_until=now()+interval '1 day'
          WHERE NOT enabled OR allowed_until<=now();
        INSERT INTO campus.feed_article(school,site,channel,external_id,term_start,published,title,link,facts,expires,body)
          VALUES('hitwh','today','notice','demo',current_date-30,current_date,'公开信息测试','https://example.org','{{}}',now()+interval '1 day','演示正文')
          ON CONFLICT DO NOTHING;
    """)
    otp=TOTP(raw,6,SHA1(),30)
    if time.time()%30>24: time.sleep(30-time.time()%30+0.1)
    return dict(username="preview",password=password,code=otp.generate(int(time.time())).decode())

def smoke():
    login=setup()
    request("overview",expected=401)
    request("resources?live=true",expected=401)
    client.headers["Authorization"]="Bearer "+secrets.token_hex(32)
    request("overview",expected=401)
    del client.headers["Authorization"]
    request("auth/login",{**login,"code":"invalid"},403)
    request("auth/login",login)
    request("auth/login",login,403)
    for path in ["overview","accounts","audit","alerts","resources","thresholds","articles","sources","history?range=15m"]:
        print(path, list(request(path)))
    client.headers["Origin"]="https://example.org"
    request("thresholds/update",dict(key="cpu",value=80,reason="隔离测试"),403)
    client.headers["Origin"]=base
    for value in (83,85):
        request("thresholds/update",dict(key="cpu",value=value,reason="隔离测试"))
        assert any(v["key"]=="cpu" and v["value"]==value for v in request("thresholds")["items"])
    request("thresholds/update",dict(key="cpu",value=200,reason="隔离测试"),400)
    assert len(request("sources")["items"]) == 8
    article=request("articles")["items"][0]
    assert article["body"] is None
    assert request("articles?id="+article["id"])["items"][0]["body"]=="演示正文"
    for span in ["15m","1h","6h","24h","7d","15d","30d","90d"]:
        assert "series" in request("history?range="+span)
    request("history?range=unsupported",expected=400)
    assert len(request("articles")["items"]) == 1
    for paused in (True,False):
        request("sources/pause",dict(channel="notice",paused=paused,reason="隔离测试"))
        assert len(request("articles")["items"]) == 1
    sql("UPDATE campus.feed_source SET allowed_until=now()-interval '1 hour' WHERE channel='fair'")
    request("sources/pause",dict(channel="fair",paused=False,reason="隔离测试"),409)
    username=secrets.token_hex(6)
    user=int(sql(f"INSERT INTO app_account(username,password_hash) VALUES('{username}','test') RETURNING id;"))
    for _ in range(2):
        sql(f"INSERT INTO app_session(digest,account_id) VALUES(sha256(uuidv7()::text::bytea),{user})")
    sessions=lambda:request(f"sessions?id={user}")["items"]
    assert len(sessions())==2
    request("accounts/revoke",dict(id=user,session=sessions()[0]["session"],reason="隔离测试"))
    assert len(sessions())==1
    request("accounts/status",dict(id=user,disabled=True,reason="隔离测试"))
    assert sessions()==[]
    request("accounts/status",dict(id=user,disabled=False,reason="隔离测试"))
    alarm=int(sql("INSERT INTO management.alert(key,level,started) VALUES ('fixture','info',now()) RETURNING id;"))
    for mode in ("confirm","mute"):
        request("alerts/update",dict(id=alarm,action=mode,reason="隔离测试"))
    assert sql(f"SELECT confirmed AND muted_until>now() FROM management.alert WHERE id={alarm}")=="t"
    sql("DELETE FROM management.alert WHERE key='fixture'")
    request("auth/logout",{})
    request("overview",expected=401)
    # 通过原入口冷启动 Grafana，独立的 Grafana 身份验证仍然生效。
    with requests.Session() as grafana:
        grafana.trust_env = False
        url = "http://127.0.0.1:18730"
        assert grafana.get(url+"/api/health",timeout=140).json()["database"] == "ok"
        assert grafana.get(url+"/api/dashboards/uid/youpu",timeout=8).status_code == 401
    print("admin smoke passed")

if __name__=="__main__":
    smoke()
