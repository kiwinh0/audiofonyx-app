#!/usr/bin/env python3
"""Exercise the Android-facing contract against an isolated Audiofonyx binary."""
import argparse
import shutil
import http.cookiejar
import json
import os
import pathlib
import secrets
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request as q


def build_bridge(root):
    """Seed the offline probe from the current product lock without modifying it."""
    scripts = pathlib.Path(__file__).resolve().parent
    probe = scripts / "native-contract-probe"
    project = root / "probe"
    (project / "src").mkdir(parents=True)
    ffi = scripts.parent / "crates/audiofonyx-ffi"
    template = (probe / "Cargo.toml.in").read_text(encoding="utf-8")
    (project / "Cargo.toml").write_text(
        template.replace("__FFI_PATH__", json.dumps(str(ffi), ensure_ascii=False)),
        encoding="utf-8",
    )
    shutil.copyfile(probe / "main.rs", project / "src/main.rs")
    shutil.copyfile(scripts.parent / "Cargo.lock", project / "Cargo.lock")
    target = project / "target"
    subprocess.run(
        ["cargo", "build", "--offline", "--target-dir", str(target)],
        cwd=project, check=True, timeout=600,
    )
    return target / "debug/audiofonyx-ffi-probe"


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("server_binary", type=pathlib.Path)
bridge_options = parser.add_mutually_exclusive_group()
bridge_options.add_argument("--bridge", type=pathlib.Path, help="Use a prebuilt native probe executable.")
bridge_options.add_argument("--build-bridge", action="store_true", help="Build and run the Rust probe offline, seeded from the app Cargo.lock.")
args = parser.parse_args()
binary = args.server_binary.resolve(strict=True)
ffmpeg = shutil.which("ffmpeg")
if not ffmpeg or not shutil.which("ffprobe"):
    parser.error("FFmpeg and FFprobe must be available on PATH.")
with tempfile.TemporaryDirectory(prefix="audiofonyx-native-contract-") as tmp:
    root = pathlib.Path(tmp)
    bridge = build_bridge(root) if args.build_bridge else args.bridge
    (root/"music").mkdir()
    ff = ffmpeg
    subprocess.run([ff,"-v","error","-f","lavfi","-i","color=blue:s=32x32","-frames:v","1","-threads","1",str(root/"cover.png")],check=True)
    subprocess.run([ff,"-v","error","-f","lavfi","-i","sine=frequency=440:duration=1","-i",str(root/"cover.png"),
                    "-map","0:a","-map","1:v","-c:v","copy","-metadata","title=QA Pulse","-metadata","artist=QA Artist",
                    "-metadata","album=QA Album","-id3v2_version","3",str(root/"music"/"qa.mp3")],check=True)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1",0)); port=sock.getsockname()[1]
    addr=f"http://127.0.0.1:{port}"
    env={"PATH":os.defpath + os.pathsep + str(pathlib.Path(ffmpeg).parent) + os.pathsep + str(pathlib.Path(shutil.which("ffprobe")).parent),"HOME":tmp,"TMPDIR":tmp}
    with (root/"server.log").open("w+") as log:
        proc=subprocess.Popen([str(binary),"--addr",f"127.0.0.1:{port}","--data-dir",str(root/"data")],env=env,stdout=log,stderr=log)
        def opener(cookie=False):
            return q.build_opener(q.ProxyHandler({}), *([q.HTTPCookieProcessor(http.cookiejar.CookieJar())] if cookie else []))
        admin, user, public=opener(True), opener(True), opener()
        def call(path, code=200, client=public, method="GET", body=None, token=None, extra=None):
            h={"Origin":addr}
            if body is not None: h["Content-Type"]="application/json"
            if token: h["Authorization"]="Bearer "+token
            h.update(extra or {})
            req=q.Request(addr+"/api/v1/"+path,data=None if body is None else json.dumps(body).encode(),headers=h,method=method)
            try: out=client.open(req,timeout=5)
            except urllib.error.HTTPError as ex: out=ex
            with out:
                data=out.read(); headers=out.headers
                expected = code if isinstance(code, tuple) else (code,)
                assert out.code in expected, (method, path, out.code, expected)
                return (json.loads(data) if headers.get_content_type()=="application/json" else data),headers
        def get(path, **kw): return call(path,**kw)[0]
        try:
            for i in range(80):
                if proc.poll() is not None: raise RuntimeError("Fixture server exited early")
                try: get("health"); break
                except urllib.error.URLError: time.sleep(.15)
            else: raise RuntimeError("Fixture server never became healthy")
            info=get("system/info")
            assert "audiofonyx" in info["name"].lower() and info["api_version"]
            assert get("auth/status")["setup_required"] is True
            creds={"username":"qa_admin","password":secrets.token_urlsafe(27)}
            get("auth/setup",code=201,client=admin,method="POST",body=creds)
            other={"username":"qa_user","password":secrets.token_urlsafe(27)}
            get("users",code=201,client=admin,method="POST",body={**other,"role":"listener"})
            get("auth/login",client=user,method="POST",body=other)
            def mint(client, password):
                result = get("auth/tokens", code=(201, 400), client=client, method="POST",
                             body={"label":"QA ephemeral", "password":password, "scope":"media"})
                if "token" in result:
                    assert result["token_info"]["scope"] == "media"
                    return result
                # Beta.2 rejects the two new fields and uses its historical
                # token contract. Do not retry failed reauthentication.
                assert result.get("error", {}).get("code") == "invalid_json"
                return get("auth/tokens", code=201, client=client, method="POST",
                           body={"label":"QA ephemeral"})
            a,b=mint(admin, creds["password"]),mint(user, other["password"])
            for record,expected in [(a,"qa_admin"),(b,"qa_user")]:
                status=get("auth/status",token=record["token"])
                assert status["authenticated"] and status["user"]["username"]==expected
            at,bt=a["token"],b["token"]
            get("settings/library",client=admin,method="PUT",body={"directories":[{"kind":"music","path":str(root/"music")}]})
            get("library/scan",code=202,client=admin,method="POST")
            for _ in range(80):
                status=get("library/scan",client=admin)
                if status.get("finished_at"): break
                time.sleep(.15)
            assert not status.get("error")
            rows=get("library/tracks",token=bt)["tracks"]
            assert len(rows)==1 and rows[0]["title"]=="QA Pulse", (len(rows),status)
            track=rows[0]["id"]
            prefix="library/tracks/"+track
            assert get(prefix+"/stream",code=401)
            data,headers=call(prefix+"/stream",code=206,token=bt,extra={"Range":"bytes=0-31"})
            assert len(data)==32 and headers["Content-Range"].startswith("bytes 0-31/")
            art,head=call(prefix+"/cover",token=bt)
            assert head.get_content_type().startswith("image/") and len(art)>0
            if bridge:
                bridge_input = {"endpoint": addr, "admin_token": at, "user_token": bt, "track_id": track}
                subprocess.run([str(bridge.resolve(strict=True))], input=json.dumps(bridge_input),
                               text=True, timeout=30, check=True)
            before=get("library/starred",token=at)
            get("library/starred/track/"+track,method="PUT",token=bt)
            assert get("library/starred",token=at)==before
            assert track in json.dumps(get("library/starred",token=bt))
            get("auth/tokens/"+b["token_info"]["id"],client=user,method="DELETE")
            assert get("auth/status",token=bt)["authenticated"] is False
            get(prefix+"/stream",code=401,token=bt)
            get(prefix+"/stream",token=at)
            print("PASS: public discovery, setup, native Bearer identity, catalog, authenticated 206, cover, favorites isolation, scoped token revocation")
        finally:
            proc.terminate(); proc.wait(timeout=10)
