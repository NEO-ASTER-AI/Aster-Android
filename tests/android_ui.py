"""Instrument only the ephemeral Android emulator created in apps/android/smoke.sh."""
from pathlib import Path
import os
import re
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET
from mobile_fixture import call

APP = "io.github.neoasterai.aster.uitest"
session = os.environ["ASTER_TEST_SESSION"]
port = os.environ["ASTER_TEST_PORT"]


def adb(*args, **options):
    return subprocess.run(["adb", *map(str, args)], check=True, capture_output=True, **options).stdout


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/aster-test.xml", timeout=20)
    return [n.attrib for n in ET.fromstring(adb("exec-out", "cat", "/sdcard/aster-test.xml")).iter("node")
            if n.get("package") == APP]


def wait(text=None, *, field=None, back=False, attempts=5):
    for attempt in range(attempts):
        items = nodes()
        if field is not None:
            editable = [item for item in items if item["class"].endswith(".EditText")]
            if len(editable) > field:
                return editable[field]
        else:
            for item in items:
                if (back and item["content-desc"] == "返回") or (not back and item["text"] == text):
                    return item
        time.sleep(0.35)
    # Capture only screens after signing in with the test identity.
    if text not in ("连接工作区", "打开会话") and not any(i["password"] == "true" for i in items):
        screenshot("missing-control")
    # Do not dump text fields or the accessibility tree into CI logs.
    raise RuntimeError(f"control unavailable: {text or field or 'back'}")


def tap(node):
    x, y, w, h = map(int, re.findall(r"\d+", node["bounds"]))
    assert x < w and y < h
    adb("shell", "input", "tap", (x+w)//2, (y+h)//2)
    time.sleep(0.32)


def press(text):
    print("Testing", text, flush=True)
    tap(wait(text))


def edit(index, value):
    tap(wait(field=index))
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    adb("shell", "input", "text", value)
    time.sleep(0.4)
    if b"mInputShown=true" in adb("shell", "dumpsys", "input_method"):
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.4)


def screenshot(name):
    time.sleep(0.45)
    (Path("screens") / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def verify_file(contents):
    return call("workspace", action=dict(op="read", path="README.md"), session=session) == contents


def agent_controls():
    def local():
        return next(item["runtime"] for item in call("status")["agent_details"] if item["name"] == "local")
    before = local()["revision"]
    press("Agent 管理")
    wait("暂停调度")
    screenshot("agents")
    press("暂停调度")
    wait("恢复调度")
    assert not local()["enabled"]
    press("管理")
    press("并发上限")
    press("1 个任务")
    wait("0 / 1")
    assert local()["concurrency"] == 1
    press("管理")
    press("重启 Agent")
    wait("确认重启")
    screenshot("agent-confirm")
    press("确认重启")
    wait("●  就绪")
    for _ in range(50):
        if local()["revision"] == before + 3:
            break
        time.sleep(.1)
    assert local()["enabled"] and local()["revision"] == before + 3
    tap(wait(back=True))
    wait("打开会话")


def board_actions():
    # Paired devices share pinned sessions. A disconnected UI must not own a workflow.
    press("更多")
    press("置顶会话")
    wait("已置顶  ·  local  ·  0 轮")
    card, = call("board")
    assert card["pinned"]
    task = dict(id=str(uuid.uuid4()), name="检查清单", nodes=[
        dict(key="scope", step=dict(type="question", question="本次检查应包含哪些模块？"))
    ])
    flow = call("workflow", action=dict(op="save", workflow=task))
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    run = call("workflow", action=dict(op="start", session=session, id=flow["id"],
                                      request_id=str(uuid.uuid4()), input=""))
    for _ in range(70):
        if call("board")[0].get("question_run") == run["id"]:
            break
        time.sleep(0.10)
    assert call("board")[0].get("question_run") == run["id"]
    adb("shell", "am", "start", "-W", "-f", "0x30000000", "-n", APP + "/ai.aster.remote.MainActivity")
    wait("查看提问")
    screenshot("board")
    press("收件箱  ·  1")
    wait("标为已读")
    screenshot("inbox")
    press("查看提问")
    wait("提交回答")
    assert call("inbox")[0]["seen"]
    edit(0, "core")
    screenshot("question")
    press("提交回答")
    wait("工作流完成")
    assert call("workflow", action=dict(op="inspect", run=run["id"]))["run"]["output"] == "core"
    tap(wait(back=True))
    stats = call("create", title="用量检查", agent="structured")["id"]
    call("submit", id=str(uuid.uuid4()), session=stats, prompt="first")
    for _ in range(60):
        if call("usage_report", days=7)["rows"]:
            break
        time.sleep(0.1)
    assert call("usage_report", days=7)["rows"][0]["provider"] == "fixture"
    press("模型用量")
    wait("每日用量")
    screenshot("usage")
    press("前一天")
    wait("当天没有上报记录")
    tap(wait(back=True))
    assert call("board")[0]["session"]["id"] == session


def answer_agent():
    sid = call("create", title="发布说明范围", agent="writer")["id"]
    call("submit", id=str(uuid.uuid4()), session=sid, prompt="mobile")
    edit(0, "writer")
    wait("writer  ·  1 轮")
    press("打开会话")
    wait("确认本次改动范围")
    screenshot("progress-active")
    press("展开")
    wait("执行计划")
    screenshot("progress-plan")
    press("收起")
    press("查看问题")
    assert wait("发送回答")["enabled"] == "false"
    press("文档和代码")
    edit(0, "notes")
    tap(wait(back=True))
    press("查看问题")
    assert wait(field=0)["text"] == "notes"
    screenshot("agent-question")
    press("发送回答")
    wait("已完成")
    turn, = call("history", session=sid)
    assert turn["questions"][0]["state"] == "accepted" and turn["output"] == "answer verified"
    wait("计划  4 / 4    ·    工具  3")
    screenshot("progress-done")
    tap(wait(back=True))
    wait("已置顶  ·  local  ·  0 轮")
    call("archive", session=sid, archived=True)


def steer_turn():
    sid = call("create", title="补充验收", agent="steering")["id"]
    call("submit", id=str(uuid.uuid4()), session=sid, prompt="one")
    edit(0, "steering")
    wait("steering  ·  1 轮")
    press("打开会话")
    wait("排队")
    wait("补充本轮")
    edit(0, "ReviewTests")
    press("补充本轮")
    wait("本轮补充  ·  已送达")
    wait("已完成")
    screenshot("steering")
    turn, = call("history", session=sid)
    receipt, = turn["steering"]
    assert receipt["text"] == "ReviewTests" and receipt["state"] == "injected"
    assert turn["output"] == "ready+accepted"
    tap(wait(back=True))
    wait("已置顶  ·  local  ·  0 轮")
    call("archive", session=sid, archived=True)


def run():
    assert os.environ.get("GITHUB_ACTIONS") == "true"
    assert adb("shell", "getprop", "ro.kernel.qemu").strip() == b"1"
    adb("reverse", f"tcp:{port}", f"tcp:{port}")
    subprocess.run(["adb", "install", sys.argv[1]], check=True)
    adb("shell", "am", "force-stop", APP)
    adb("shell", "am", "start", "-W", "-n", APP + "/ai.aster.remote.MainActivity")
    wait("连接工作区")
    edit(0, "https://localhost:" + port)
    edit(1, os.environ["ASTER_TEST_TOKEN"])
    press("连接工作区")
    wait("打开会话")
    agent_controls()
    board_actions()
    steer_turn()
    answer_agent()
    press("打开会话")
    press("记忆库")
    wait("写作约定")
    screenshot("library")
    press("引用此版本")
    wait("取消引用")
    press("完成")
    edit(0, "Review")
    screenshot("compose")
    button = wait("发送")
    _, top, _, _ = map(int, re.findall(r"\d+", button["bounds"]))
    height = int(adb("shell","wm","size").decode().strip().split("x")[-1])
    assert top > 0.68 * height, "composer is crowding out the conversation"
    press("发送")
    wait("已完成")
    assert call("history", session=session)[0]["memories"]
    screenshot("thread")
    press("工作区")
    press("文件浏览与搜索")
    press("README.md")
    press("编辑文件")
    edit(0, "Ready")
    press("提交修改审批")
    wait("批准一次")
    assert verify_file("Draft"), "change applied before approval"
    screenshot("approval")
    press("批准一次")
    for _ in range(40):
        if verify_file("DraftReady"):
            break
        time.sleep(0.1)
    assert verify_file("DraftReady")
    press("工作区")
    press("终端")
    press("新建终端")
    wait("Ctrl+C")
    edit(0, "pwd")
    press("发送")
    wait("尺寸")
    press("尺寸")
    press("40 × 18")
    time.sleep(1)
    assert any("40 × 18" in item["text"] for item in nodes())
    term, = call("workspace", session=session, action=dict(op="terminals"))
    snapshot = call("workspace", session=session, action=dict(op="terminal_screen", id=term))
    assert snapshot["rows"] == 18 and snapshot["cols"] == 40 and any("pwd" in s for s in snapshot["lines"])
    screenshot("terminal")
    tap(wait(back=True))
    press("连接  ·  " + term[:8])
    wait("关闭")
    press("关闭")
    press("终止")
    wait("新建终端")
    adb("shell", "am", "force-stop", APP)
    adb("reverse", "--remove", f"tcp:{port}")


if __name__ == "__main__":
    run()
