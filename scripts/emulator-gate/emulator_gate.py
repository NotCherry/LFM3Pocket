#!/usr/bin/env python3
"""Hanami nightly emulator gate (cherry-g1).

Boots the seeded AVD headless (userdata seed only, never RAM snapshots),
builds + installs the smoke x86_64 APK preserving seeded app/model state,
then drives scripted UI flows via adb + uiautomator dumps.

Exit codes: 0 pass (WARN allowed), 1 app/assertion failure,
2 named infra failure, 3 deferred (another gate/Gradle/emulator busy).
A JSON bundle (result.json, logcat, failure dumps/screenshots) is written
per run; only the newest --keep bundles are retained.
"""
import argparse, fcntl, json, os, re, shutil, subprocess, sys, time
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

PKG = "dev.notcherry.hanami"
RECALL_ITEMS = ["apple pie recipe", "banana bread", "cherry tart",
                "date scones", "elderflower cordial", "fig salad",
                "ginger cake", "honey cake", "lemon drizzle", "pavlova"]


class Infra(Exception):
    pass


class AppFail(Exception):
    pass


class Gate:
    def __init__(self, args):
        self.a = args
        self.repo = Path(args.repo).expanduser().resolve()
        self.serial = f"emulator-{args.port}"
        self.stages = []
        self.emu = None
        self.airplane_on = False
        self.deadline = time.time() + args.timeout_min * 60
        ts = time.strftime("%Y%m%d-%H%M%S")
        self.bundle = Path(args.artifacts).expanduser() / ts
        self.bundle.mkdir(parents=True, exist_ok=True)
        self.log = open(self.bundle / "gate.log", "a", buffering=1)

    def say(self, msg):
        line = f"[{time.strftime('%H:%M:%S')}] {msg}"
        print(line, flush=True)
        self.log.write(line + "\n")

    def run(self, cmd, timeout=120, check=True, env=None, quiet=False):
        if not quiet:
            self.say("$ " + " ".join(map(str, cmd)))
        p = subprocess.run(cmd, capture_output=True, text=True,
                           timeout=timeout, env=env, cwd=self.repo)
        if p.stdout.strip() and not quiet:
            self.log.write(p.stdout[-4000:] + "\n")
        if p.stderr.strip():
            self.log.write(p.stderr[-4000:] + "\n")
        if check and p.returncode != 0:
            raise Infra(f"command failed rc={p.returncode}: {cmd[0]} "
                        f"{(p.stderr or p.stdout).strip()[-300:]}")
        return p

    def adb(self, *args, timeout=60, check=True, quiet=False):
        return self.run(["adb", "-s", self.serial, *args],
                        timeout=timeout, check=check, quiet=quiet)

    def stage(self, name, fn):
        t0 = time.time()
        try:
            detail = fn() or ""
            status = "WARN" if str(detail).startswith("WARN") else "PASS"
            self.stages.append({"name": name, "status": status,
                                "seconds": round(time.time() - t0, 1),
                                "detail": str(detail)})
            self.say(f"stage {name}: {status} {detail}")
        except Busy as e:
            self.stages.append({"name": name, "status": "DEFERRED",
                                "seconds": round(time.time() - t0, 1),
                                "detail": str(e)[:300]})
            raise
        except Exception as e:
            self.stages.append({"name": name, "status": "FAIL",
                                "seconds": round(time.time() - t0, 1),
                                "detail": f"{type(e).__name__}: {e}"})
            self.say(f"stage {name}: FAIL {e}")
            self.capture(name)
            raise

    # ---------- preflight ----------
    def preflight(self):
        home = Path.home()
        # busy defer: another emulator or an active Gradle build (an idle
        # GradleDaemon persists after builds and is not busy) -> exit 3
        ps = subprocess.run(["pgrep", "-af", "qemu-system|emulator.*-avd|"
                             "org.gradle.launcher|GradleWrapperMain"],
                            capture_output=True, text=True)
        busy = [l for l in ps.stdout.splitlines()
                if "emulator_gate" not in l and "GradleDaemon" not in l]
        if busy:
            raise Busy("; ".join(busy)[:300])
        if not Path("/dev/kvm").exists():
            raise Infra("preflight: /dev/kvm missing")
        if shutil.disk_usage(home).free < 15 * 2**30:
            raise Infra("preflight: <15G disk free")
        mem = Path("/proc/meminfo").read_text()
        avail = int(re.search(r"MemAvailable:\s+(\d+)", mem).group(1))
        if avail < 6 * 2**20:
            raise Infra(f"preflight: only {avail//2**20}G RAM available")
        self.java_home = self.find_java()
        self.emulator = self.find_bin("emulator",
                                      home / "Android/Sdk/emulator/emulator")
        self.find_bin("adb", Path("/usr/bin/adb"))
        avd = home / f".android/avd/{self.a.avd}.avd"
        if not avd.is_dir():
            raise Infra(f"preflight: AVD {self.a.avd} not found at {avd}")
        # forbidden: RAM snapshots bloat the AVD (16G in spike)
        snaps = avd / "snapshots"
        if snaps.is_dir() and any(snaps.iterdir()):
            self.say(f"WARN snapshot dir present ({snaps}); gate boots "
                     "-no-snapshot regardless, consider deleting it")
        self.setup_llama()
        # repo has no gradlew; host Gradle lives under ~/.local/gradle
        self.gradle = os.environ.get("GRADLE_BIN") or shutil.which("gradle")
        if not self.gradle:
            cands = sorted(p for p in list(
                (Path.home() / ".local/gradle").glob("gradle-*/bin/gradle"))
                + list((Path.home() / ".local/opt").glob(
                    "gradle-*/bin/gradle")) if ".bak" not in str(p))
            self.gradle = str(cands[-1]) if cands else None
        if not self.gradle or not Path(self.gradle).exists():
            raise Infra("preflight: gradle not found (GRADLE_BIN, PATH, "
                        "~/.local/gradle/gradle-*/bin/gradle)")
        return f"java={self.java_home} gradle={self.gradle} avd={self.a.avd}"

    def find_bin(self, name, fallback):
        p = shutil.which(name) or (str(fallback) if fallback.exists() else None)
        if not p:
            raise Infra(f"preflight: {name} not found")
        return p

    def find_java(self):
        cands = [os.environ.get("JAVA_HOME"), str(Path.home() /
                 ".local/opt/jdk-17")]
        cands += [str(p) for p in sorted(Path("/usr/lib/jvm").glob("*"))
                  ] if Path("/usr/lib/jvm").is_dir() else []
        for c in cands:
            if c and (Path(c) / "bin/java").exists():
                return c
        raise Infra("preflight: no JDK found (JAVA_HOME, ~/.local/opt/jdk-17, "
                    "/usr/lib/jvm)")

    def setup_llama(self):
        """third_party/llama.cpp is gitignored; symlink a pin-matching copy."""
        dst = self.repo / "third_party/llama.cpp"
        pin = (self.repo / "vendor/LLAMA_CPP_COMMIT").read_text().strip()
        if (dst / "CMakeLists.txt").exists():
            return
        for cand in [Path.home() / "hanami-skeleton/third_party/llama.cpp",
                     Path.home() / "hanami-e2e-fix/third_party/llama.cpp"]:
            if not (cand / "CMakeLists.txt").exists():
                continue
            head = subprocess.run(["git", "-C", str(cand), "rev-parse", "HEAD"],
                                  capture_output=True, text=True).stdout.strip()
            if head != pin:
                self.say(f"llama candidate {cand} pin {head[:9]} != {pin[:9]}")
                continue
            dst.parent.mkdir(exist_ok=True)
            if dst.is_symlink() or dst.exists():
                dst.unlink() if dst.is_symlink() else shutil.rmtree(dst)
            dst.symlink_to(cand)
            self.say(f"symlinked third_party/llama.cpp -> {cand} (pin ok)")
            return
        raise Infra("preflight: third_party/llama.cpp missing and no "
                    f"pin-matching ({pin[:9]}) copy found; run "
                    "scripts/fetch-llama.sh")

    # ---------- build / boot / install ----------
    def build(self):
        if self.a.skip_build:
            apks = sorted(self.repo.glob(
                "app/build/outputs/apk/smoke/debug/*.apk"))
            if not apks:
                raise Infra("build: --skip-build but no smoke APK present")
            self.apk = apks[-1]
            return f"skipped, using {self.apk.name}"
        env = dict(os.environ, JAVA_HOME=self.java_home,
                   PATH=f"{self.java_home}/bin:" + os.environ["PATH"],
                   ANDROID_HOME=str(Path.home() / "Android/Sdk"))
        p = self.run([self.gradle, ":app:assembleSmokeDebug",
                      "--console=plain"], timeout=1800, check=False, env=env)
        if p.returncode != 0:
            raise Infra(f"build: assembleSmokeDebug rc={p.returncode} "
                        f"{(p.stderr or p.stdout).strip()[-300:]}")
        apks = sorted(self.repo.glob("app/build/outputs/apk/smoke/debug/*.apk"),
                      key=lambda x: x.stat().st_mtime)
        if not apks:
            raise Infra("build: no smoke APK produced")
        self.apk = apks[-1]
        with zipfile.ZipFile(self.apk) as z:
            libs = [n for n in z.namelist() if n.startswith("lib/")]
        if not any("x86_64" in n for n in libs):
            raise AppFail(f"build: APK has no x86_64 native lib: {libs}")
        return f"{self.apk.name} {self.apk.stat().st_size//2**20}MB x86_64 ok"

    def boot(self):
        cmd = [self.emulator, "-avd", self.a.avd, "-port", str(self.a.port),
               "-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot",
               "-gpu", "swiftshader_indirect"]
        self.say("$ " + " ".join(cmd))
        self.emu = subprocess.Popen(cmd, stdout=self.log, stderr=self.log)
        t0 = time.time()
        while time.time() - t0 < 240:
            if self.emu.poll() is not None:
                raise Infra(f"boot: emulator exited rc={self.emu.returncode}")
            p = self.adb("shell", "getprop", "sys.boot_completed",
                         timeout=15, check=False)
            if p.stdout.strip() == "1":
                break
            time.sleep(3)
        else:
            raise Infra("boot: sys.boot_completed not 1 within 240s")
        for k in ("window_animation_scale", "transition_animation_scale",
                  "animator_duration_scale"):
            self.adb("shell", "settings", "put", "global", k, "0", check=False)
        self.adb("shell", "settings", "put", "system",
                 "accelerometer_rotation", "0", check=False)
        self.adb("shell", "settings", "put", "system", "user_rotation", "0",
                 check=False)
        self.adb("shell", "setprop", "persist.sys.locale", "en-US",
                 check=False)
        return f"boot_completed in {round(time.time()-t0)}s, portrait, anim off"

    def install_launch(self):
        # -r preserves seeded app data incl. linked GGUF model state
        p = self.adb("install", "-r", str(self.apk), timeout=300, check=False)
        if "Success" not in p.stdout:
            raise Infra(f"install failed: {(p.stdout+p.stderr).strip()[-300:]}")
        self.adb("shell", "am", "force-stop", PKG, check=False)
        # resolve the real LAUNCHER activity (ComposeHostActivity today;
        # MainActivity is not exported as launcher)
        p = self.adb("shell", "cmd", "package", "resolve-activity",
                     "--brief", "-a", "android.intent.action.MAIN",
                     "-c", "android.intent.category.LAUNCHER", PKG,
                     check=False)
        comp = next((l.strip() for l in p.stdout.splitlines()
                     if "/" in l), "")
        if not comp:
            raise Infra(f"install: cannot resolve launcher for {PKG}: "
                        f"{p.stdout.strip()[-200:]}")
        self.adb("shell", "am", "start", "-n", comp, check=False)
        self.wait_text("Chat", 90)
        return f"installed -r (seed preserved), launched {comp}, Chat visible"

    # ---------- UI helpers (plain dump; read enabled off live node) ----------
    def dump(self):
        self.adb("shell", "uiautomator", "dump", "/sdcard/gate.xml",
                 timeout=30, check=False, quiet=True)
        p = self.adb("shell", "cat", "/sdcard/gate.xml", timeout=30,
                     check=False, quiet=True)
        try:
            root = ET.fromstring(p.stdout)
        except ET.ParseError:
            return []
        nodes = []
        for n in root.iter("node"):
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
                         n.get("bounds", ""))
            if not m:
                continue
            x1, y1, x2, y2 = map(int, m.groups())
            nodes.append({"text": n.get("text", ""), "desc": n.get(
                "content-desc", ""), "class": n.get("class", ""),
                "enabled": n.get("enabled") == "true",
                "clickable": n.get("clickable") == "true",
                "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2,
                "bounds": (x1, y1, x2, y2)})
        return nodes

    def texts(self, nodes=None):
        nodes = self.dump() if nodes is None else nodes
        return [n["text"] or n["desc"] for n in nodes if n["text"] or n["desc"]]

    def find(self, label, nodes=None, exact=False):
        nodes = self.dump() if nodes is None else nodes
        for n in nodes:
            for v in (n["text"], n["desc"]):
                if (v == label) if exact else (label in v):
                    return n
        return None

    def wait_text(self, label, timeout, poll=3):
        t0 = time.time()
        while time.time() - t0 < timeout:
            self.check_deadline()
            nodes = self.dump()
            if self.find(label, nodes):
                return nodes
            time.sleep(poll)
        raise AppFail(f"timeout {timeout}s waiting for '{label}'; "
                      f"visible: {self.texts()[:25]}")

    def tap(self, node):
        self.adb("shell", "input", "tap", str(node["cx"]), str(node["cy"]),
                 check=False)
        time.sleep(1.5)

    def tap_text(self, label, timeout=30, exact=False):
        nodes = self.wait_text(label, timeout)
        # prefer exact + clickable + lowest (tab bar) match
        cands = [n for n in nodes if label in (n["text"] or n["desc"])
                 or label in n["desc"]]
        exacts = [n for n in cands if label in (n["text"], n["desc"])]
        self.tap((exacts or cands)[-1])

    def capture(self, name):
        try:
            nodes = self.dump()
            (self.bundle / f"{name}.xml.txt").write_text(
                "\n".join(self.texts(nodes)))
            p = subprocess.run(["adb", "-s", self.serial, "exec-out",
                                "screencap", "-p"], capture_output=True,
                               timeout=30)
            if p.stdout:
                (self.bundle / f"{name}.png").write_bytes(p.stdout)
        except Exception as e:
            self.say(f"capture {name} failed: {e}")

    def check_deadline(self):
        if time.time() > self.deadline:
            raise Infra(f"watchdog: overall timeout {self.a.timeout_min}min")

    def foreground(self):
        p = self.adb("shell", "dumpsys", "window", "windows", timeout=30,
                     check=False)
        return PKG in p.stdout

    def send_message(self, text):
        nodes = self.wait_text("Message", 60)
        comp = next((n for n in nodes if "EditText" in n["class"]), None) \
            or self.find("Message", nodes)
        self.tap(comp)
        self.adb("shell", "input", "text", text.replace(" ", "%s"),
                 check=False)
        time.sleep(1)
        nodes = self.dump()
        send = self.find("Send", nodes, exact=True)
        if not send:
            raise AppFail(f"send button not found; visible {self.texts(nodes)[:25]}")
        if not send["enabled"]:
            raise AppFail("send button disabled (model not ready in seed?)")
        baseline = {"ok": self.texts().count("OK")}
        self.tap(send)
        return baseline

    def wait_turn_done(self, timeout=240, baseline=None):
        """Turn done = status back to 'Response complete', not Generating,
        and (for OK turns) a new exact-OK node vs baseline. Send stays
        disabled with an empty composer, so it is not a completion signal;
        a stale 'Response complete' from the previous turn is not either."""
        t0, seen_generating = time.time(), False
        while time.time() - t0 < timeout:
            self.check_deadline()
            nodes = self.dump()
            txt = self.texts(nodes)
            generating = any("Generating" in t for t in txt)
            complete = any("Response complete" in t for t in txt)
            seen_generating |= generating
            ok_new = baseline is None or txt.count("OK") > baseline["ok"]
            if complete and not generating and ok_new and \
                    (seen_generating or baseline is not None):
                return nodes, round(time.time() - t0)
            time.sleep(3)
        raise AppFail(f"turn not complete within {timeout}s; "
                      f"visible: {self.texts()[:25]}")

    def new_chat(self):
        self.adb("shell", "input", "keyevent", "111", check=False)  # ESC/kb
        time.sleep(1)
        self.tap_text("New chat", 30, exact=True)
        self.wait_text("Message", 30)

    # ---------- flows ----------
    def flow_tabs(self):
        for tab in ("Tasks", "History", "Voice", "Settings", "Chat"):
            self.tap_text(tab, 30, exact=True)
            if not self.foreground():
                raise AppFail(f"app not foreground after tab {tab}")
        return "Tasks/History/Voice/Settings/Chat all foreground"

    def flow_settings_search(self):
        self.tap_text("Settings", 30, exact=True)
        self.tap_text("Search settings", 30)
        self.adb("shell", "input", "text", "ledger", check=False)
        t0 = time.time()
        while time.time() - t0 < 30:
            txt = self.texts()
            if any("No settings match" in t for t in txt):
                self.adb("shell", "input", "keyevent", "4", check=False)
                return ("WARN known-gap: settings search 'ledger' -> "
                        "no-match (documented, reproduced on POCO+emu)")
            if any("ledger" in t.lower() and "Search" not in t
                   for t in txt):
                self.adb("shell", "input", "keyevent", "4", check=False)
                return "settings search 'ledger' returns a result (gap fixed)"
            time.sleep(2)
        raise AppFail(f"settings search gave no result state; {self.texts()[:25]}")

    def flow_composer_newchat(self):
        self.tap_text("Chat", 30, exact=True)
        nodes = self.wait_text("Message", 60)
        comp = next((n for n in nodes if "EditText" in n["class"]), None) \
            or self.find("Message", nodes)
        self.tap(comp)
        self.adb("shell", "input", "text", "gate%sprobe%stext",
                 check=False)
        time.sleep(2)
        p = self.adb("shell", "dumpsys", "input_method", check=False)
        kb = "mInputShown=true" in p.stdout
        if "gate probe text" not in " ".join(self.texts()):
            raise AppFail("typed composer text not visible")
        if not kb:
            raise AppFail("keyboard not shown in portrait composer")
        self.new_chat()
        if "gate probe text" in " ".join(self.texts()):
            raise AppFail("New chat did not clear composer")
        return "composer portrait+keyboard ok, New chat clears"

    def flow_airplane(self):
        try:
            self.adb("shell", "cmd", "connectivity", "airplane-mode",
                     "enable", check=False)
            self.airplane_on = True
            time.sleep(2)
            v = self.adb("shell", "settings", "get", "global",
                         "airplane_mode_on", check=False).stdout.strip()
            if v != "1":
                raise AppFail(f"airplane_mode_on={v}, expected 1")
            if not self.foreground():
                raise AppFail("app lost foreground in airplane mode")
        finally:
            self.restore_airplane()
        v = self.adb("shell", "settings", "get", "global",
                     "airplane_mode_on", check=False).stdout.strip()
        if v != "0":
            raise AppFail(f"airplane not restored, airplane_mode_on={v}")
        return "airplane on/off toggled and restored, app foreground"

    def restore_airplane(self):
        if self.airplane_on:
            self.adb("shell", "cmd", "connectivity", "airplane-mode",
                     "disable", check=False)
            self.airplane_on = False
            time.sleep(2)

    def flow_assistant_role(self):
        # Deterministic default-assistant gate. ROLE_ASSISTANT is
        # requestable="false", so the in-app button opens system settings;
        # what the gate proves here is qualification: the role framework
        # only accepts packages with a valid VoiceInteractionService
        # (supportsAssist + session/recognition services) or ACTION_ASSIST.
        role = "android.app.role.ASSISTANT"
        def holders():
            p = self.adb("shell", "cmd", "role", "get-role-holders", role,
                         check=False)
            return [l.strip() for l in p.stdout.splitlines() if l.strip()]
        prev = holders()
        try:
            p = self.adb("shell", "cmd", "role", "add-role-holder", role,
                         PKG, "0", check=False)
            if p.returncode != 0 or holders() != [PKG]:
                raise AppFail(
                    f"add-role-holder ASSISTANT {PKG} rc={p.returncode} "
                    f"holders={holders()} err={p.stderr.strip()[-200:]}")
            secure = self.adb("shell", "settings", "get", "secure",
                              "assistant", check=False).stdout.strip()
            if "HanamiVoiceInteractionService" not in secure:
                raise AppFail(f"secure assistant={secure!r}, expected "
                              "HanamiVoiceInteractionService")
            picker = self.adb(
                "shell", "cmd", "package", "resolve-activity", "--brief",
                "-a", "android.settings.VOICE_INPUT_SETTINGS",
                check=False).stdout
            if "/" not in picker:
                raise AppFail("VOICE_INPUT_SETTINGS does not resolve; "
                              "in-app button would have nowhere to go")
            return ("qualified for ROLE_ASSISTANT, secure assistant set, "
                    "system picker resolves")
        finally:
            if prev and prev != [PKG]:
                self.adb("shell", "cmd", "role", "add-role-holder", role,
                         prev[0], "0", check=False)
            elif not prev:
                self.adb("shell", "cmd", "role", "remove-role-holder",
                         role, PKG, "0", check=False)
            if holders() != prev:
                self.say(f"WARN assistant holder not restored: "
                         f"{holders()} != {prev}")

    def flow_approve_reject(self):
        self.tap_text("Chat", 30, exact=True)
        self.new_chat()
        self.send_message("Set a timer for 1 minute")
        # card expires in 60s: poll fast, tap Reject immediately
        t0 = time.time()
        while time.time() - t0 < 240:
            self.check_deadline()
            nodes = self.dump()
            rej = self.find("Reject", nodes, exact=True)
            if rej and self.find("Awaiting approval", nodes):
                appeared = round(time.time() - t0)
                self.tap(rej)
                break
            time.sleep(2)
        else:
            raise AppFail(f"Approve card never appeared; {self.texts()[:25]}")
        t0 = time.time()
        while time.time() - t0 < 60:
            txt = " ".join(self.texts())
            if "Declined" in txt or "not executed" in txt:
                return (f"card in {appeared}s, Reject -> declined, "
                        "no side effect")
            time.sleep(2)
        raise AppFail(f"no Declined state after Reject; {self.texts()[:25]}")

    def flow_recall(self):
        self.tap_text("Chat", 30, exact=True)
        self.new_chat()
        times = []
        for item in RECALL_ITEMS:
            base = self.send_message(f"Remember {item}. Reply OK only.")
            nodes, secs = self.wait_turn_done(240, base)
            times.append(secs)
            txt = self.texts(nodes)
            if "OK" not in txt:
                raise AppFail(f"turn '{item}': no exact OK reply; {txt[:25]}")
            joined = " ".join(txt)
            if "REQ-" in joined or "Also requested" in joined:
                raise AppFail(f"turn '{item}': ledger echo/repair leak")
        self.send_message("List everything I asked you to remember, in order.")
        nodes, secs = self.wait_turn_done(360)
        joined = " ".join(self.texts(nodes)).lower()
        missing = [i for i in RECALL_ITEMS
                   if i.split()[0] not in joined]
        if missing:
            raise AppFail(f"recall missing {missing}; final: {joined[-600:]}")
        if "req-" in joined or "also requested" in joined:
            raise AppFail(f"recall has REQ ids / repair duplicate: "
                          f"{joined[-600:]}")
        return (f"EN recall 10/10, each OK, no echo/duplicate/REQ; "
                f"turns {times}s final {secs}s")

    def flow_logcat(self):
        p = self.adb("logcat", "-d", timeout=120, check=False)
        (self.bundle / "logcat.txt").write_text(p.stdout)
        fatals = [l for l in p.stdout.splitlines()
                  if "FATAL EXCEPTION" in l]
        if fatals:
            raise AppFail(f"logcat FATAL EXCEPTION x{len(fatals)}: "
                          f"{fatals[0][:200]}")
        return "0 FATAL EXCEPTION in logcat"

    # ---------- lifecycle ----------
    def teardown(self):
        try:
            self.restore_airplane()
        except Exception:
            pass
        if self.emu and self.emu.poll() is None:
            self.adb("emu", "kill", timeout=15, check=False)
            try:
                self.emu.wait(timeout=30)
            except subprocess.TimeoutExpired:
                self.emu.kill()
        self.say("emulator torn down")

    def retention(self):
        root = Path(self.a.artifacts).expanduser()
        bundles = sorted([d for d in root.iterdir() if d.is_dir()],
                         key=lambda d: d.name)
        for old in bundles[:-self.a.keep] if len(bundles) > self.a.keep else []:
            shutil.rmtree(old, ignore_errors=True)
            self.say(f"retention: deleted old bundle {old.name}")

    def main(self):
        verdict, rc = "PASS", 0
        try:
            self.stage("preflight", self.preflight)
            if self.a.dry_run:
                self.say("dry-run: preflight only")
            else:
                self.stage("build", self.build)
                self.stage("boot", self.boot)
                self.stage("install_launch", self.install_launch)
                self.stage("tabs", self.flow_tabs)
                self.stage("settings_search", self.flow_settings_search)
                self.stage("composer_newchat", self.flow_composer_newchat)
                self.stage("airplane", self.flow_airplane)
                self.stage("assistant_role", self.flow_assistant_role)
                if self.a.fast:
                    self.say("--fast: skipping approve + recall")
                else:
                    self.stage("approve_reject", self.flow_approve_reject)
                    self.stage("recall_en10", self.flow_recall)
                self.stage("logcat", self.flow_logcat)
        except Busy as e:
            verdict, rc = "DEFERRED", 3
            self.say(f"DEFERRED busy: {e}")
        except Infra as e:
            verdict, rc = "INFRA_FAIL", 2
            self.say(f"INFRA_FAIL: {e}")
        except AppFail as e:
            verdict, rc = "APP_FAIL", 1
            self.say(f"APP_FAIL: {e}")
        except Exception as e:  # never report PASS on an unexpected crash
            verdict, rc = "INFRA_FAIL", 2
            self.say(f"INFRA_FAIL unexpected: {type(e).__name__}: {e}")
        finally:
            if not self.a.dry_run:
                self.teardown()
            result = {"verdict": verdict, "exit_code": rc,
                      "mode": "fast" if self.a.fast else "full",
                      "repo": str(self.repo), "avd": self.a.avd,
                      "bundle": str(self.bundle), "stages": self.stages,
                      "finished": time.strftime("%Y-%m-%dT%H:%M:%S%z")}
            (self.bundle / "result.json").write_text(
                json.dumps(result, indent=2))
            self.retention()
            print(json.dumps(result, indent=2))
        return rc


class Busy(Exception):
    pass


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--fast", action="store_true",
                    help="skip real-model approve+recall (per-PR mode)")
    ap.add_argument("--full", action="store_true",
                    help="full nightly mode (default)")
    ap.add_argument("--dry-run", action="store_true",
                    help="preflight only, no build/boot")
    ap.add_argument("--skip-build", action="store_true")
    ap.add_argument("--repo", default=str(Path(__file__).resolve().parents[2]))
    ap.add_argument("--avd", default="hanami-emu-spike")
    ap.add_argument("--port", type=int, default=5556)
    ap.add_argument("--artifacts",
                    default=str(Path.home() / ".local/state/hanami-emu-gate"))
    ap.add_argument("--keep", type=int, default=7)
    ap.add_argument("--timeout-min", type=int, default=45)
    args = ap.parse_args()
    state = Path.home() / ".local/state/hanami-emu-gate"
    state.mkdir(parents=True, exist_ok=True)
    lock = open(state / "gate.lock", "w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        print(json.dumps({"verdict": "DEFERRED", "exit_code": 3,
                          "detail": "another gate run holds the lock"}))
        sys.exit(3)
    sys.exit(Gate(args).main())
