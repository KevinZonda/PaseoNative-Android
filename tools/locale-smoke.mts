// Run on a disposable emulator with the APK installed. Never accept an invitation.
import { execFileSync } from "node:child_process";
import { setTimeout as sleep } from "node:timers/promises";
import assert from "node:assert/strict";

const [serial, kind] = process.argv.slice(2);
assert(/^emulator-\d+$/.test(serial) && ["debug", "release"].includes(kind),
  "Specify an emulator serial and debug or release");
const pkg = "com.kevinzonda.paseo" + (kind === "debug" ? ".debug" : "");
function shell(...args: string[]) {
  return execFileSync("adb", ["-s", serial, "shell", ...args], {
    encoding: "utf8", timeout: 20000, maxBuffer: 8 * 1024 * 1024,
  }).trim();
}
const getLocales = () => shell("cmd", "locale", "get-app-locales", pkg).match(/\[([^\]]*)\]/)?.[1];
function setLocales(tags: string) {
  shell("cmd", "locale", "set-app-locales", pkg, ...(tags ? ["--locales", tags] : []));
}
const initial = getLocales();
assert(initial !== undefined && /^[a-zA-Z0-9,-]*$/.test(initial));
const offer = Buffer.from(JSON.stringify({
  v: 3, serverId: "smoke-test", invite: "test-only-invite",
  daemonPublicKeyB64: Buffer.from(Array.from({length: 32}, (_, i) => i)).toString("base64"),
  relay: { endpoint: "relay.example:443", routeId: "rt-" + "a".repeat(52), useTls: true },
})).toString("base64url");
function openLink() {
  shell("am", "start", "-W", "-a", "android.intent.action.VIEW",
    "-d", "paseo://pair#offer=" + offer, "-p", pkg);
}
async function check(title: string) {
  for (let i = 0; i < 5; i++) {
    await sleep(650);
    const tree = execFileSync("adb", ["-s", serial, "exec-out", "uiautomator", "dump", "/dev/stdout"], {
      encoding: "utf8", timeout: 20000, maxBuffer: 8 * 1024 * 1024,
    });
    if (tree.includes(title) && tree.includes("smoke-test") && tree.includes("relay.example")) {
      assert(!tree.includes("test-only-invite"));
      console.log("Verified", title);
      return;
    }
  }
  throw Error("Missing pairing review in " + title);
}
try {
  shell("am", "force-stop", pkg);
  setLocales("en");
  openLink();
  await check("Review pairing link");
  setLocales("zh-CN");
  await check("核对配对链接");
  shell("input", "keyevent", "BACK");
  await sleep(900);
  openLink();
  await check("核对配对链接");
  shell("input", "keyevent", "BACK");
} finally {
  setLocales(initial);
}
