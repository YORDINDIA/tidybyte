// Intercept every subprocess from the capture CLI. The fixture never starts a
// simulator, runs a build, sleeps, or accesses the host's developer tools.
import childProcess from "node:child_process";
import { copyFileSync, writeFileSync } from "node:fs";
import { syncBuiltinESMExports } from "node:module";
import { basename } from "node:path";

const { runtime, devices, ports, screenshots, failed = [], trace } = JSON.parse(process.env.SCREENSHOT_FIXTURE);
const commands = [];
process.on("exit", () => writeFileSync(trace, JSON.stringify(commands)));

function command(executable, args) {
  commands.push([executable, ...args]);
  if (["xcodebuild", "sleep", "/usr/libexec/PlistBuddy"].includes(executable)) return "";
  if (executable !== "xcrun" || args[0] !== "simctl") throw new Error(`unexpected command: ${executable} ${args}`);
  const [, action, id, operation, selector, path] = args;
  if (action === "list") {
    if (id === "devices") return JSON.stringify({ devices: { [runtime]: devices } });
    if (id === "runtimes") return JSON.stringify({ runtimes: [{ identifier: runtime, version: "27.1", isAvailable: true }] });
    if (id === "devicetypes") return JSON.stringify({ devicetypes: [{ identifier: "com.apple.CoreSimulator.SimDeviceType.iPhone-Duo" }] });
  }
  if (action === "create") {
    const udid = `created-${devices.length}`;
    devices.push({ name: id, deviceTypeIdentifier: operation, udid, state: "Shutdown" });
    return udid;
  }
  if (action === "io" && operation === "enumerate") return ports;
  if (action === "io" && operation === "screenshot") {
    const image = screenshots[path ? selector : basename(selector)];
    if (image) copyFileSync(image, path ?? selector);
    return "";
  }
  if (["boot", "bootstatus", "shutdown", "status_bar", "uninstall", "install", "privacy", "launch", "openurl"].includes(action)) return "";
  throw new Error(`unexpected simctl call: ${args.join(" ")}`);
}

childProcess.execFileSync = command;
childProcess.spawnSync = (executable, args) => {
  const stdout = command(executable, args);
  const status = args[3] === "screenshot" && failed.includes(basename(args.at(-1))) ? 1 : 0;
  return { status, stdout, stderr: status ? "simulated capture failure" : "" };
};
syncBuiltinESMExports();
