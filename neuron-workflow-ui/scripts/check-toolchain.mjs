import { spawnSync } from "node:child_process";

const requireJava = process.argv.includes("--java");

function fail(message) {
  console.error(`[toolchain] ${message}`);
  process.exitCode = 1;
}

function parseVersion(value, label) {
  const match = String(value).trim().match(/^(\d+)\.(\d+)(?:\.(\d+))?/);
  if (!match) throw new Error(`${label} version is not parseable: ${value}`);
  return { major: Number(match[1]), minor: Number(match[2]), patch: Number(match[3] || 0) };
}

function isSupportedNode(version) {
  return (version.major === 20 && version.minor >= 19)
    || (version.major === 22 && version.minor >= 13)
    || version.major >= 24;
}

function commandOutput(command, args) {
  const isWindowsShim = process.platform === "win32" && ["mvn", "npm"].includes(command);
  const executable = isWindowsShim ? (process.env.ComSpec || "cmd.exe") : command;
  const commandArgs = isWindowsShim
    ? ["/d", "/s", "/c", `${command}.cmd ${args.join(" ")}`]
    : args;
  const result = spawnSync(executable, commandArgs, { encoding: "utf8" });
  if (result.error || result.status !== 0) {
    throw new Error(`${command} ${args.join(" ")} failed: ${result.error?.message || result.stderr || result.status}`);
  }
  return `${result.stdout || ""}\n${result.stderr || ""}`;
}

try {
  const nodeVersion = parseVersion(process.versions.node, "Node");
  if (!isSupportedNode(nodeVersion)) {
    throw new Error(`unsupported Node ${process.versions.node}; use 20.19+, 22.13+ or 24+`);
  }

  const npmRaw = commandOutput("npm", ["--version"]);
  const npmVersion = parseVersion(npmRaw, "npm");
  if (npmVersion.major < 10) {
    throw new Error(`unsupported npm ${npmRaw.trim()}; npm 10+ is required`);
  }

  console.log(`[toolchain] Node ${process.versions.node}, npm ${npmRaw.trim()}`);

  if (requireJava) {
    const javaRaw = commandOutput("java", ["-version"]);
    const javaMatch = javaRaw.match(/version\s+"(\d+)/);
    if (!javaMatch || Number(javaMatch[1]) !== 21) {
      throw new Error(`direct java must be Java 21; detected ${javaRaw.trim()}`);
    }
    const mavenRaw = commandOutput("mvn", ["-version"]);
    const mavenMatch = mavenRaw.match(/Java version:\s*([0-9]+)/);
    if (!mavenMatch || Number(mavenMatch[1]) !== 21) {
      throw new Error(`Maven JVM must be Java 21; detected ${mavenRaw.trim()}`);
    }
    console.log(`[toolchain] direct Java ${javaMatch[1]}, Maven JVM ${mavenMatch[1]}`);
  }
} catch (error) {
  fail(error instanceof Error ? error.message : String(error));
}
