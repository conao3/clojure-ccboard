// Runs a shadow-cljs :browser-test build in headless Chrome or Chromium and
// exits with a non-zero code unless every test passed.
import { spawnSync, spawn } from "node:child_process";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";

const root = path.resolve(process.argv[2] ?? "target/test/frontend");
const types = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" };

const browser = [
  process.env.CHROME_BIN,
  "chromium",
  "google-chrome",
  "google-chrome-stable",
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
].find((name) => name && spawnSync(name, ["--version"]).status === 0);

if (!browser) {
  console.error("No Chrome or Chromium found. Install one, or set CHROME_BIN to its path.");
  process.exit(1);
}

const server = http.createServer((req, res) => {
  const { pathname } = new URL(req.url, "http://127.0.0.1");
  const file = path.join(root, pathname === "/" ? "index.html" : pathname);
  fs.readFile(file, (error, body) => {
    res.writeHead(error ? 404 : 200, {
      "Content-Type": types[path.extname(file)] ?? "application/octet-stream",
    });
    res.end(error ? "" : body);
  });
});

server.listen(0, "127.0.0.1", () => {
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), "ccboard-browser-"));
  // The page is local and trusted, and CI machines often forbid the sandbox.
  const child = spawn(
    browser,
    [
      "--headless",
      "--no-sandbox",
      "--disable-gpu",
      `--user-data-dir=${profile}`,
      "--virtual-time-budget=60000",
      "--dump-dom",
      `http://127.0.0.1:${server.address().port}/`,
    ],
    { stdio: ["ignore", "pipe", "ignore"], timeout: 120000, killSignal: "SIGKILL" },
  );
  let dom = "";
  child.stdout.setEncoding("utf-8");
  child.stdout.on("data", (text) => (dom += text));
  child.on("close", () => {
    server.close();
    fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5 });
    const passed = /<output[^>]*data-status="passed"/.test(dom);
    const text = dom.replace(/<(style|script)[\s\S]*?<\/\1>/g, "").replace(/<[^>]+>/g, "\n");
    const lines = text.split("\n").map((line) => line.trim()).filter(Boolean);
    const summary = lines.find((line) => /^\d+ tests?\b/.test(line));
    console.log(passed ? summary : lines.join("\n") || "The browser returned no page.");
    process.exitCode = passed && summary ? 0 : 1;
  });
});
