"""Smoke-test GANASUNO on an unlocked Android emulator with the debug APK installed."""
import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.abhi.ganasuno"
REMOTE_DUMP = "/sdcard/ganasuno-smoke.xml"
parser = argparse.ArgumentParser()
parser.add_argument("--adb", default="adb")
parser.add_argument("--serial")
parser.add_argument("--profile-only", action="store_true")
args = parser.parse_args()
command = [args.adb] + (["-s", args.serial] if args.serial else [])


def adb(*parts):
    return subprocess.check_output(
        command + list(parts), text=True, encoding="utf-8", errors="replace",
        stderr=subprocess.STDOUT, timeout=40,
    )


def dump():
    output = adb("shell", "uiautomator", "dump", REMOTE_DUMP)
    if "dumped to:" not in output:
        return []
    return list(ET.fromstring(adb("shell", "cat", REMOTE_DUMP)).iter("node"))


def matches(node, rid=None, text=None, exact=False):
    if rid and node.get("resource-id") != f"{PACKAGE}:id/{rid}":
        return False
    values = (node.get("text", ""), node.get("content-desc", ""))
    return text is None or (text in values if exact else any(text.casefold() in value.casefold() for value in values))


def wait(rid=None, text=None, exact=False):
    for _ in range(8):
        for node in dump():
            if matches(node, rid, text, exact):
                return node
        time.sleep(.4)
    raise AssertionError(f"Missing {rid or text}. Check emulator lock screen and permission prompts.")


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def key(name):
    adb("shell", "input", "keyevent", name)


def enter_field(hint, value):
    field = next(node for node in dump() if node.get("class") == "android.widget.EditText"
                 and matches(node, text=hint, exact=True))
    tap(field)
    adb("shell", "input", "text", value)
    key("KEYCODE_BACK")


def main():
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-n", f"{PACKAGE}/.MainActivity")
    wait("btnProfile")
    home = dump()
    tabs = {node.get("resource-id").rsplit("/", 1)[-1] for node in home
            if node.get("resource-id", "").startswith(f"{PACKAGE}:id/nav")}
    assert tabs == {"navHome", "navSearch", "navLibrary"}, tabs
    assert not any(matches(node, text="Settings", exact=True) for node in home)
    print("PASS Home profile and exactly three bottom tabs", flush=True)

    tap(wait("navSearch"))
    tap(wait("search"))
    adb("shell", "input text tumhe%s; sleep 1; input text hi%s; sleep 1; input text ho; sleep 1")
    query = wait("search", "tumhe hi ho", exact=True)
    assert query.get("focused") == "true", query.attrib
    key("KEYCODE_MOVE_HOME")
    adb("shell", "input keyevent 22 22 22 22 22; input text X; sleep 1; input text Y; sleep 1")
    edited = wait("search", "tumheXY hi ho", exact=True)
    assert edited.get("focused") == "true", edited.attrib
    print("PASS search typing, focus and mid-string cursor across debounce windows", flush=True)

    key("KEYCODE_BACK")  # IME
    tap(wait("navLibrary"))
    for destination in ("Favourites", "Playlists", "Downloads", "Listening History"):
        wait(text=destination)
    tap(wait(text="Settings. Appearance"))
    wait(text="Find a setting", exact=True)
    tap(wait(text="Appearance"))
    nodes = dump()
    assert not any(matches(node, text="Back to Settings") for node in nodes)
    key("KEYCODE_BACK")
    wait("sectionTitle", "Settings", exact=True)
    key("KEYCODE_BACK")
    wait("sectionTitle", "Library", exact=True)
    print("PASS Library-only Settings route, search hint and Android Back", flush=True)

    check_guest_profile()


def check_guest_profile():
    tap(wait("navHome"))
    tap(wait("btnProfile"))
    wait(text="Guest", exact=True)
    tap(wait(text="Log in", exact=True))
    buttons = [node for node in dump()
               if node.get("clickable") == "true" and matches(node, text="Log in", exact=True)]
    tap(buttons[0])
    wait(text="Enter a valid email address.", exact=True)
    tap(wait(text="Forgot password?", exact=True))
    wait(text="Request password reset", exact=True)
    key("KEYCODE_BACK")
    wait(text="Sign in with Google", exact=True)
    tap(wait(text="Create account", exact=True))
    wait(text="Username", exact=True)
    buttons = [node for node in dump()
               if node.get("clickable") == "true" and matches(node, text="Create account", exact=True)]
    tap(buttons[0])
    wait(text="Enter a name with a letter and up to 60 characters.", exact=True)
    tap(wait(text="Continue as Guest", exact=True))
    wait("btnProfile")
    print("PASS guest profile, sign-in routes, input validation and guest access", flush=True)


if __name__ == "__main__":
    try:
        if args.profile_only:
            adb("shell", "am", "start", "-n", f"{PACKAGE}/.MainActivity")
            check_guest_profile()
        else:
            main()
    finally:
        subprocess.run(command + ["shell", "rm", "-f", REMOTE_DUMP], check=False, capture_output=True)
