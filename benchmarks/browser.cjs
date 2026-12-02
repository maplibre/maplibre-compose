// Run the shared browser workload and retain its measurement log.
const fs = require("node:fs");
const path = require("node:path");
const { chromium } = require(process.argv[2]);

async function taskDurationSeconds(cdp) {
  const { metrics } = await cdp.send("Performance.getMetrics");
  const entry = metrics.find((metric) => metric.name === "TaskDuration");
  return entry ? entry.value : null;
}

(async () => {
  const browser = await chromium.launch({
    headless: false,
    args: [
      "--disable-background-timer-throttling",
      "--disable-renderer-backgrounding",
    ],
  });
  const logs = [];
  let timeout;
  try {
    const page = await browser.newPage({
      viewport: { width: 640, height: 480 },
      deviceScaleFactor: 1,
    });
    const cdp = await page.context().newCDPSession(page);
    await cdp.send("Performance.enable");
    let finish;
    const completed = new Promise((resolve) => {
      finish = resolve;
    });
    let startTask = null;
    let endTask = null;
    timeout = setTimeout(() => finish(false), 120000);
    page.on("console", (message) => {
      const text = message.text();
      logs.push(text);
      if (text === "MAP_BENCHMARK MEASURE") {
        startTask = taskDurationSeconds(cdp);
      }
      if (text.startsWith("MAP_BENCHMARK FRAMESTATS ") && endTask === null) {
        endTask = taskDurationSeconds(cdp);
      }
      if (text.includes("MAP_BENCHMARK DONE")) finish(true);
      if (text.includes("MAP_BENCHMARK ERROR")) finish(false);
    });
    page.on("pageerror", (error) => {
      logs.push(`MAP_BENCHMARK ERROR ${error}`);
      finish(false);
    });
    const url = new URL(process.argv[5]);
    url.searchParams.set("benchmark", process.argv[4]);
    await page.goto(url.href);
    const ok = await completed;
    if (ok && startTask !== null && endTask !== null) {
      // Main-thread active time (JS, Wasm, Skiko, WebGL calls) during the measured window.
      const [started, ended] = await Promise.all([startTask, endTask]);
      if (started !== null && ended !== null) {
        const cpuMs = Math.max(0, (ended - started) * 1000);
        logs.push(`MAP_BENCHMARK CPU ${cpuMs.toFixed(3)}`);
      }
    }
    if (!ok) throw new Error("Benchmark failed or timed out; inspect app.log");
  } finally {
    clearTimeout(timeout);
    fs.writeFileSync(path.join(process.argv[3], "app.log"), logs.join("\n"));
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
