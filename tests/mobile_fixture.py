#!/usr/bin/env python3
"""Private HTTPS fixture for native UI tests. No trust anchors in distributed apps."""
import contextlib
import hashlib
import http.client
import http.server
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import sqlite3
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]


def certificates(folder):
    extensions = """[req]
distinguished_name = dn
[dn]
[root]
basicConstraints=critical,CA:TRUE,pathlen:0
keyUsage=critical,keyCertSign,cRLSign
subjectKeyIdentifier=hash
[leaf]
authorityKeyIdentifier=keyid:always
subjectKeyIdentifier=hash
subjectAltName=DNS:localhost,IP:127.0.0.1
basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
"""
    (folder / "test.conf").write_text(extensions)

    def run(*args):
        subprocess.run(["openssl", *args], cwd=folder, check=True, capture_output=True)

    run("req", "-x509", "-newkey", "rsa:2048", "-sha256", "-nodes", "-days", "1",
        "-subj", "/CN=Aster local test", "-config", "test.conf", "-extensions", "root",
        "-keyout", "test.key", "-out", "test.pem")
    run("req", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=localhost",
        "-config", "test.conf", "-keyout", "server.key", "-out", "server.csr")
    run("x509", "-req", "-in", "server.csr", "-CA", "test.pem", "-CAkey", "test.key",
        "-set_serial", "2", "-sha256", "-days", "1", "-extensions", "leaf",
        "-extfile", "test.conf", "-out", "server.pem")
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(folder / "server.pem", folder / "server.key")
    return context


class PairTest:
    """Only the isolated test gateway can issue a simulator invitation.
    Nothing distributed in Aster knows about this fixture."""
    def __init__(self, controller):
        self.controller = controller
        self.proof = secrets.token_hex(32)
        self.tickets = {}
        self.devices = []

    def invite(self):
        ticket = request("/v1/call", dict(method="invite", role="maintainer"), self.controller)
        self.tickets[ticket["id"]] = ticket["code"]
        return dict(id=ticket["id"], code=ticket["code"])

    def authorize(self, ticket, key):
        if ticket.get("name") != "Simulator" or ticket.get("id") not in self.tickets:
            return
        assert secrets.compare_digest(self.tickets.pop(ticket["id"]), ticket["code"])
        request("/v1/call", dict(method="status"), key["token"], expected=401)
        request("/v1/call", dict(method="authorize_device", id=key["id"],
                                 fingerprint=key["fingerprint"]), self.controller)
        self.devices.append(key)

    def close(self):
        for key in self.devices:
            request("/v1/call", dict(method="pair_revoke", id=key["id"]), self.controller)
            request("/v1/call", dict(method="status"), key["token"], expected=401)


class Proxy(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        test = getattr(self.server, "pair_test", None)
        if not test or self.path != "/fixture/invitation" or not secrets.compare_digest(
                self.headers.get("Authorization", ""), "Bearer " + test.proof):
            return self.send_error(404)
        body = json.dumps(test.invite()).encode()
        self.send_response(200)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if self.path not in ("/v1/call", "/v1/pair"):
            self.send_error(404)
            return
        size = int(self.headers.get("Content-Length", "0"))
        if not 0 < size < 9 * 1024 * 1024:
            self.send_error(413)
            return
        request = self.rfile.read(size)
        with contextlib.closing(http.client.HTTPConnection(*self.server.upstream, timeout=20)) as peer:
            peer.request("POST", self.path, request, {
                "Content-Type": "application/json", "Authorization": self.headers.get("Authorization", "")
            })
            response = peer.getresponse()
            content = response.read()
            if self.path == "/v1/pair" and response.status == 200 and hasattr(self.server, "pair_test"):
                self.server.pair_test.authorize(json.loads(request), json.loads(content)["data"])
            self.send_response(response.status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(content)))
            self.end_headers()
            with contextlib.suppress(BrokenPipeError, ConnectionResetError, ssl.SSLError):
                self.wfile.write(content)


def request(path, payload, token=None, expected=200):
    context = ssl.create_default_context(cafile=os.environ["ASTER_TEST_CA"])
    context.verify_flags |= ssl.VERIFY_X509_STRICT
    headers = {"Content-Type": "application/json"}
    if token is not None:
        headers["Authorization"] = "Bearer " + token
    with contextlib.closing(http.client.HTTPSConnection(
            "localhost", int(os.environ["ASTER_TEST_PORT"]), timeout=6, context=context)) as client:
        client.request("POST", path, json.dumps(payload), headers=headers)
        response = client.getresponse()
        assert response.status == expected, (path, response.status, expected)
        return json.loads(response.read()).get("data") if expected == 200 else None


def call(method, **kwargs):
    return request("/v1/call", dict(method=method, **kwargs), os.environ["ASTER_TEST_TOKEN"])


def enroll(controller, role="maintainer", variable="ASTER_TEST_TOKEN"):
    # Keep the test controller credential out of the mobile client and its test process.
    invitation = request("/v1/call", dict(method="invite", role=role), controller)
    ticket = dict(id=invitation["id"], code=invitation["code"], name="Aster UI test")
    device = request("/v1/pair", ticket)
    request("/v1/pair", ticket, expected=401)
    request("/v1/call", dict(method="status"), device["token"], expected=401)
    request("/v1/call", dict(method="authorize_device", id=device["id"],
                             fingerprint=device["fingerprint"]), controller)
    os.environ[variable] = device["token"]
    if os.environ.get("GITHUB_ACTIONS") == "true":
        print("::add-mask::" + device["token"], flush=True)
    assert request("/v1/call", dict(method="status"), device["token"])["role"] == role
    request("/v1/call", dict(method="devices"), device["token"], expected=403)
    return device["id"]


def revoke(controller, device, variable="ASTER_TEST_TOKEN"):
    request("/v1/call", dict(method="pair_revoke", id=device), controller)
    request("/v1/call", dict(method="status"), os.environ.pop(variable), expected=401)
    print("PASS: one-time enrollment, approval, restricted device and revocation", flush=True)


def start(folder, controller, with_projects=False):
    with socket.socket() as reserve:
        reserve.bind(("127.0.0.1", 0))
        address, port = reserve.getsockname()
    project = folder / "project"
    project.mkdir()
    def git(*args, cwd=project):
        subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True)
    git("init", "-q")
    git("config", "user.name", "Aster Fixture")
    git("config", "user.email", "fixture@example.invalid")
    (project / "README.md").write_text("Draft")
    git("add", "README.md")
    git("commit", "-q", "-m", "Initial fixture")
    branch = subprocess.run(["git", "symbolic-ref", "--quiet", "--short", "HEAD"],
                            cwd=project, check=True, capture_output=True, text=True).stdout.strip()
    remote = folder / "remote.git"
    git("init", "-q", "--bare", str(remote), cwd=folder)
    git("remote", "add", "origin", str(remote))
    git("config", f"branch.{branch}.remote", "origin")
    git("config", f"branch.{branch}.merge", f"refs/heads/{branch}")
    os.environ["ASTER_TEST_GIT_REPO"] = str(project)
    os.environ["ASTER_TEST_GIT_REMOTE"] = str(remote)
    os.environ["ASTER_TEST_GIT_BRANCH"] = branch
    (folder / "server.toml").write_text(f"""listen="{address}:{port}"
database="test.sqlite"
parallel=2
allow_project_registration=true
managed_project_access=true
[agents.local]
program="/bin/cat"
cwd="{folder}/project"
protocol="text"
timeout_secs=10
[agents.steering]
program="{sys.executable}"
args=["{ROOT}/tests/acp_steering.py"]
protocol="acp"
cwd="{folder}/project"
timeout_secs=120
[agents.writer]
program="{sys.executable}"
args=["{ROOT}/tests/acp_questions.py"]
protocol="acp"
cwd="{folder}/project"
timeout_secs=240
[agents.structured]
program="{sys.executable}"
args=["{ROOT}/tests/agent_events.py","claude"]
protocol="claude"
cwd="{folder}/project"
provider="fixture"
env={{TEST_CONFIG="configured"}}
timeout_secs=10
[access.local]
read_files=true
write_files=true
git=true
git_write=true
shell="/bin/sh"
""")
    if with_projects:
        (folder / "branch").mkdir()
        (folder / "branch" / "README.md").write_text("Project checkout")
    process = subprocess.Popen(
        [ROOT / "target" / "debug" / "aster-server", "server.toml"], cwd=folder,
        env={**os.environ, "ASTER_TOKEN": controller})
    return (address, port), process


def android_copy(root):
    # A throwaway project; never edit the normal manifest or any artifact staging area.
    folder = root / "android-tests"
    for name in ("src", "build.gradle.kts", "settings.gradle.kts"):
        source = ROOT / name
        if source.is_dir():
            shutil.copytree(source, folder / name, ignore=shutil.ignore_patterns("build"))
        else:
            shutil.copyfile(source, folder / name)
    gradle = folder / "build.gradle.kts"
    # The ordinary APK and fixture can be built with distinct debug keystores.
    regular = 'applicationId = "io.github.neoasterai.aster"'
    assert gradle.read_text().count(regular) == 1
    gradle.write_text(gradle.read_text().replace(regular, 'applicationId = "io.github.neoasterai.aster.uitest"'))
    main = folder / "src/main"
    xml = main / "res/xml"
    raw = main / "res/raw"
    xml.mkdir(parents=True, exist_ok=True)
    raw.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(root / "test.pem", raw / "fixture_ca.pem")
    (xml / "test_network.xml").write_text("""<network-security-config>
  <domain-config cleartextTrafficPermitted="false">
    <domain>localhost</domain>
    <trust-anchors><certificates src="@raw/fixture_ca"/></trust-anchors>
  </domain-config>
</network-security-config>""")
    manifest = main / "AndroidManifest.xml"
    definition = manifest.read_text()
    assert 'android:launchMode="singleTask"' in definition
    assert 'android:scheme="aster" android:host="pair"' in definition
    assert 'android.intent.action.VIEW' in definition
    manifest.write_text(definition.replace(
        "<application ", '<application android:networkSecurityConfig="@xml/test_network" ', 1))
    return folder


def workspace_activity(session):
    # Keep the workspace under test at the front even after another agent completes.
    call("pin", session=session, pinned=True)
    second = call("create", title="用量检查", agent="structured")["id"]
    call("submit", id=str(uuid.uuid4()), session=second, prompt="first")
    task = dict(id=str(uuid.uuid4()), name="检查清单", nodes=[
        dict(key="scope", step=dict(type="question", question="本次检查应包含哪些模块？"))
    ])
    flow = call("workflow", action=dict(op="save", workflow=task))
    run = call("workflow", action=dict(op="start", session=session, id=flow["id"],
                                      request_id=str(uuid.uuid4()), input=""))
    for _ in range(100):
        if (call("board")[0].get("question_run") == run["id"] and
                call("usage_report", days=7)["rows"]):
            return run["id"]
        time.sleep(0.1)
    raise AssertionError("missing question or usage data")


def stale_session(folder, title, project, stored_project=None, stored_agent=None):
    session = call("create", title=title, agent="local", project=project)
    db = sqlite3.connect(folder / "test.sqlite", timeout=10)
    try:
        with db:
            if stored_project is not None:
                db.execute("UPDATE sessions SET project=? WHERE id=?", (stored_project, session["id"]))
            if stored_agent is not None:
                db.execute("UPDATE sessions SET agent=? WHERE id=?", (stored_agent, session["id"]))
    finally:
        db.close()
    return session["id"]


def verify_project_access(controller, folder):
    root = folder / "registered"
    root.mkdir()
    (root / "README.md").write_text("Managed project")
    admin = request("/v1/call", dict(method="status"), controller)
    assert admin["managed_project_access"] is True
    assert admin["configured_projects"] == []
    request("/v1/call", dict(method="register_project", id="fixture", title="Fixture project",
                             root=str(root), agents=["local"]), controller)
    admin = request("/v1/call", dict(method="status"), controller)
    assert admin["projects"] == [dict(id="fixture", title="Fixture project", agents=["local"])]
    assert admin["managed_project_access"] is True
    assert admin["configured_projects"] == []
    caps = admin["project_access"]["fixture"]
    assert caps["files"] and caps["write_files"] and caps["git"] and caps["git_write"]
    assert caps["terminal"] and not caps["worktrees"]
    status = call("status")
    assert status["managed_project_access"] is False
    assert status["configured_projects"] == []
    caps = status["project_access"]["fixture"]
    assert caps["files"] and caps["write_files"] and caps["git"] and caps["git_write"]
    assert caps["terminal"] and not caps["worktrees"]
    project_session = call("create", title="项目验收", agent="local", project="fixture")
    assert project_session["project"] == "fixture"
    assert call("workspace", session=project_session["id"],
                action=dict(op="read", path="README.md")) == "Managed project"
    request("/v1/call", dict(method="set_project_access", project="fixture",
                             access=dict(read_files=True, write_files=False, git_read=True,
                                         git_write=False, terminal=False)), controller)
    admin = request("/v1/call", dict(method="status"), controller)
    assert admin["managed_project_access"] is True
    assert admin["configured_projects"] == ["fixture"]
    status = call("status")
    assert status["managed_project_access"] is False
    assert status["configured_projects"] == ["fixture"]
    for info in (admin, status):
        caps = info["project_access"]["fixture"]
        assert caps["files"] is True and caps["write_files"] is False
        assert caps["git"] is True and caps["git_write"] is False
        assert caps["terminal"] is False and caps["worktrees"] is False
    assert status["access"]["local"]["write_files"] is True
    assert status["access"]["local"]["git_write"] is True
    assert status["access"]["local"]["terminal"] is True
    request("/v1/call", dict(method="workspace", session=project_session["id"],
                             action=dict(op="write", path="README.md", expected="Managed project",
                                         content="Changed")),
            os.environ["ASTER_TEST_TOKEN"], expected=400)
    assert (root / "README.md").read_text() == "Managed project"
    request("/v1/call", dict(method="create", title="失效项目", agent="local", project="missing"),
            controller, expected=400)
    request("/v1/call", dict(method="create", title="移除 Agent", agent="writer", project="fixture"),
            controller, expected=400)
    stale = {
        "invalid project": stale_session(folder, "失效项目会话", "fixture", stored_project="missing"),
        "removed agent": stale_session(folder, "移除 Agent 会话", "fixture", stored_agent="writer"),
    }
    for name, sid in stale.items():
        request("/v1/call", dict(method="workspace", session=sid,
                                 action=dict(op="read", path="README.md")),
                os.environ["ASTER_TEST_TOKEN"], expected=400)
        print(f"PASS: stale workspace denied ({name})", flush=True)


def verify_inbox_and_decision(session):
    approval = call("workspace", session=session,
                    action=dict(op="create_file", path="check-approval.txt", content="x"))
    assert approval["state"] == "pending"
    notices = call("inbox")
    waiting = next(n for n in notices
                   if n["kind"] == "PermissionRequested" and n.get("reference") == approval["id"])
    assert waiting["waiting"] is True
    call("decide", id=approval["id"], allow=False)
    notices = call("inbox")
    assert next(n for n in notices if n["seq"] == waiting["seq"])["waiting"] is False
    decided = next(a for a in call("approvals", session=session) if a["id"] == approval["id"])
    assert decided["state"] == "rejected" and decided["decision"] is False


def run(folder, mode):
    controller = secrets.token_hex(24)
    os.environ["ASTER_TEST_CA"] = str(folder / "test.pem")
    tls = certificates(folder)
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), Proxy) as gateway:
        gateway.socket = tls.wrap_socket(gateway.socket, server_side=True)
        os.environ["ASTER_TEST_PORT"] = str(gateway.server_port)
        gateway.upstream, process = start(folder, controller, with_projects=mode == "jvm")
        thread = threading.Thread(target=gateway.serve_forever, daemon=True)
        thread.start()
        try:
            for _ in range(100):
                if process.poll() is not None:
                    raise RuntimeError("Server stopped during startup")
                try:
                    with socket.create_connection(gateway.upstream, timeout=0.3):
                        break
                except OSError:
                    time.sleep(0.08)
            device_id = enroll(controller)
            assert set(call("status")["agents"]) == {"local", "structured", "steering", "writer"}
            session = call("create", title="界面验收", agent="local")["id"]
            os.environ["ASTER_TEST_SESSION"] = session
            call("memory", session=session, action=dict(op="save", scope="session",
                 title="写作约定", text="Keep the review short."))
            if mode == "android":
                project = android_copy(folder)
                subprocess.run(["gradle", "-p", project, "assembleDebug"], check=True)
                apk, = (project / "build/outputs/apk/debug").glob("*.apk")
                subprocess.run([sys.executable, ROOT / "tests/android_ui.py", apk], check=True)
            elif mode == "jvm":
                request("/v1/call", dict(method="register_project", id="review", title="Review project",
                                         root=str(folder / "branch"), agents=["local"]), controller)
                request("/v1/call", dict(method="set_project_access", project="review",
                                         access=dict(read_files=True, write_files=False, git_read=True,
                                                     git_write=False, terminal=False)), controller)
                status = call("status")
                assert status["configured_projects"] == ["review"]
                caps = status["project_access"]["review"]
                assert caps["files"] is True and caps["write_files"] is False
                assert caps["git"] is True and caps["git_write"] is False
                assert caps["terminal"] is False and caps["worktrees"] is False
                assert status["access"]["local"]["write_files"] is True
                assert status["access"]["local"]["git_write"] is True
                os.environ["ASTER_TEST_STALE_PROJECT"] = stale_session(
                    folder, "失效项目会话", "review", stored_project="missing")
                os.environ["ASTER_TEST_STALE_AGENT"] = stale_session(
                    folder, "移除 Agent 会话", "review", stored_agent="writer")
                reader = enroll(controller, "viewer", "ASTER_TEST_VIEWER")
                base = ROOT / "target/android-jvm"
                sdk = base / "sdk"
                image, = sdk.glob("android-all-instrumented-*.jar")
                digest = hashlib.sha256()
                with image.open("rb") as source:
                    for block in iter(lambda: source.read(1024 * 1024), b""):
                        digest.update(block)
                if digest.hexdigest() != "725bfeef52877008fda3ee2ab764577f50d4195ac8954ee54b937f1266bf48bb":
                    raise ValueError("Unexpected Robolectric API 35 image")
                subprocess.run([
                    "java", "--enable-native-access=ALL-UNNAMED",
                    "-Duser.home=" + str(base), "-Drobolectric.offline=true",
                    "-Drobolectric.dependency.dir=" + str(sdk),
                    "-cp", os.pathsep.join([str(base / "classes"), str(base / "lib/*")]),
                    "org.junit.runner.JUnitCore", "ai.aster.remote.RemoteUiTest",
                ], check=True)
                revoke(controller, reader, "ASTER_TEST_VIEWER")
            elif mode == "check":
                verify_project_access(controller, folder)
                test = gateway.pair_test = PairTest(controller)
                for proof, expected in [("invalid",404), (test.proof,200)]:
                    with contextlib.closing(http.client.HTTPSConnection(
                            "localhost", gateway.server_port, context=ssl.create_default_context(cafile=os.environ["ASTER_TEST_CA"]))) as peer:
                        peer.request("GET", "/fixture/invitation", headers={"Authorization":"Bearer "+proof})
                        response = peer.getresponse()
                        assert response.status == expected
                        if expected == 200:
                            ticket = json.loads(response.read())
                device = request("/v1/pair", dict(**ticket, name="Simulator"))
                assert request("/v1/call", dict(method="status"), device["token"])["role"] == "maintainer"
                request("/v1/pair", dict(**ticket, name="Simulator"), expected=401)
                test.close()
                print("PASS: simulator-only invitation, enrollment, approval, reuse denial and revocation")
                run_id = workspace_activity(session)
                assert call("board")[0]["session"]["id"] == session
                notices = call("inbox")
                waiting = next(n for n in notices
                               if n["kind"] == "WorkflowQuestion" and n.get("reference") == run_id)
                assert waiting["waiting"] is True
                call("workflow", action=dict(op="answer", run=run_id, node="scope", text="core"))
                notices = call("inbox")
                assert next(n for n in notices if n["seq"] == waiting["seq"])["waiting"] is False
                verify_inbox_and_decision(session)
                assert call("workspace", session=session, action=dict(op="read", path="README.md")) == "Draft"
                assert (android_copy(folder) / "src/main/res/raw/fixture_ca.pem").is_file()
                revoke(controller, device_id)
                print("PASS: TLS fixture, Server, scoped memory and isolated Android manifest")
                return
            else:
                raise ValueError("choose check, android or jvm")
            tasks = call("history", session=session)
            assert any(t["state"] == "completed" and t.get("memories") and
                       "Keep the review short." in t["output"] for t in tasks), "task not received"
            assert (folder / "project" / "README.md").read_text() == "DraftReady", "approval missing"
            assert any(t["state"] == "completed" and t["decision"]
                       for t in call("approvals", session=session))
            revoke(controller, device_id)
            print("PASS: native HTTPS login, note selection, task execution, approval and file change")
        finally:
            gateway.shutdown()
            thread.join(timeout=3)
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="aster-native-") as folder_name:
        run(Path(folder_name).resolve(), sys.argv[1] if len(sys.argv) > 1 else "check")
