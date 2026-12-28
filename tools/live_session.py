"""Two emulators next to each other, each with the app; then one action at a time from a person. It never taps by itself.

Other end: the `emu` tool. Every action is answered with a picture and the list of what is on the screen of the phone in use.
`emu adb use 5556` switches to the second phone, `emu adb use 5554` back.
"""
import os, shlex, subprocess, sys, time, urllib.request

BOX = os.environ["LIVE_BOX"]
CHANNEL = "-beacon"  # other end: EMU_CHANNEL=-beacon emu ... (another app may be driven at the same time)
PHONES = ["5554", "5556"]
phone = PHONES[0]


def adb(*args, on=None, text=True):
    return subprocess.run(["adb", "-s", f"emulator-{on or phone}", *args], capture_output=True, text=text, timeout=300)


def upload(path, name):
    subprocess.run(["curl", "-sf", "-m", "30", "-o", "/dev/null", "-F", f"file=@{path};filename={name}", f"{BOX}/vol-upload/upload"])


def command():
    """The one pending action as (number, arguments)."""
    try:
        with urllib.request.urlopen(f"{BOX}/trackers/static/emucmd{CHANNEL}.txt?t={time.time()}", timeout=10) as r:
            number, _, rest = r.read().decode().strip().partition(" ")
            return int(number), shlex.split(rest)
    except (OSError, ValueError):
        return 0, []


def answer(number, text):
    time.sleep(1.5)
    os.makedirs("live-out", exist_ok=True)
    with open("s.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p", text=False).stdout)
    for _ in range(4):
        adb("shell", "rm", "-f", "/sdcard/s.xml")  # a failed dump must never show the previous screen
        adb("shell", "uiautomator", "dump", "/sdcard/s.xml")
        xml = adb("exec-out", "cat", "/sdcard/s.xml").stdout
        if "<node" in xml:
            break
        time.sleep(1)
    for name, body in (("s.xml", xml), ("s.txt", f"[phone {phone}] {text}")):
        with open(name, "w") as f:
            f.write(body)
    for ext in ("png", "xml", "txt"):  # txt last: it tells the other end that the answer is complete
        upload(f"s.{ext}", f"emulive{CHANNEL}-{number}.{ext}")
    os.replace("s.png", f"live-out/{number}.png")
    os.replace("s.xml", f"live-out/{number}.xml")


def ready(p, apk):
    subprocess.run(["adb", "-s", f"emulator-{p}", "wait-for-device"], timeout=600)
    until = time.time() + 600
    while adb("shell", "getprop", "sys.boot_completed", on=p).stdout.strip() != "1":
        if time.time() > until:
            raise SystemExit(f"phone {p} did not start")
        time.sleep(2)
    for _ in range(30):
        done = adb("install", "-r", "-g", apk, on=p)
        if done.returncode == 0:
            break
        time.sleep(3)
    else:
        raise SystemExit(f"phone {p}: {done.stdout}{done.stderr}")
    print("bluetooth", p, adb("shell", "settings", "get", "global", "bluetooth_on", on=p).stdout.strip(), flush=True)


def main():
    global phone
    last = command()[0]  # ignore anything left over from an earlier session
    for p in PHONES:
        ready(p, sys.argv[1])
    print("READY, waiting for actions", flush=True)
    with open("ready.txt", "w") as f:
        f.write(f"baseline {last}\n")
    upload("ready.txt", f"emulive{CHANNEL}-ready.txt")
    heard = time.time()
    while time.time() - heard < 900:
        number, args = command()
        if number <= last:
            time.sleep(1)
            continue
        last, heard = number, time.time()
        print(f"{time.strftime('%T')} {phone} {' '.join(args)}", flush=True)
        if args == ["quit"]:
            answer(number, "bye")
            break
        if len(args) == 2 and args[0] == "use" and args[1] in PHONES:
            phone = args[1]
            answer(number, "in use now")
            continue
        done = adb(*args)
        answer(number, (done.stdout + done.stderr)[-20000:])


try:
    main()
finally:
    for p in PHONES:
        with open(f"logcat{p}.log", "w") as log:
            log.write(adb("logcat", "-d", on=p).stdout)
