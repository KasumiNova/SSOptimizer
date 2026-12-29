// 同一次加载导出长图及配套图片。用 Chrome 调试管道，无需启动 HTTP 服务或安装 npm 依赖。
"use strict";
const { join } = require("node:path");
const { spawn } = require("node:child_process");
const { writeFileSync } = require("node:fs");
const [profile, url, report, overview, widthArg, scaleArg, mode] = process.argv.slice(2);
const width = Number(widthArg),
  scale = Number(scaleArg);
const dual = mode === "dual";
const chrome = spawn(
  process.env.CHROME_BIN ||
    (process.platform === "win32"
      ? join(process.env.ProgramFiles, "Google", "Chrome", "Application", "chrome.exe")
      : "google-chrome-stable"),
  [
    "--headless=new",
    "--disable-gpu",
    "--hide-scrollbars",
    "--disable-background-networking",
    "--disable-extensions",
    "--no-first-run",
    "--remote-debugging-pipe",
    "--user-data-dir=" + profile,
    "about:blank",
  ],
  { stdio: ["ignore", "ignore", "pipe", "pipe", "pipe"] },
);
let log = "",
  buffer = "",
  sequence = 0,
  sessionId;
const pending = new Map();
const errors = [];
chrome.stderr.setEncoding("utf8").on("data", (text) => {
  log += text;
});
function send(method, params = {}) {
  const id = ++sequence;
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
    chrome.stdio[3].write(JSON.stringify({ id, method, params, sessionId }) + "\0");
  });
}
const loaded = new Set();
let onLoad, loaderId;
const ready = new Promise((resolve) => {
  onLoad = resolve;
});
chrome.stdio[4].setEncoding("utf8").on("data", (chunk) => {
  const messages = (buffer + chunk).split("\0");
  buffer = messages.pop();
  for (const message of messages) {
    const { id, result, error, method, params } = JSON.parse(message);
    if (method === "Page.lifecycleEvent" && params.name === "load") {
      loaded.add(params.loaderId);
      if (loaderId === params.loaderId) onLoad();
    }
    if (method === "Runtime.exceptionThrown") errors.push(params.exceptionDetails);
    if (!pending.has(id)) continue;
    const entry = pending.get(id);
    pending.delete(id);
    if (error) entry.reject(new Error(JSON.stringify(error)));
    else entry.resolve(result);
  }
});

async function capture() {
  const { targetId } = await send("Target.createTarget", { url: "about:blank" });
  ({ sessionId } = await send("Target.attachToTarget", { targetId, flatten: true }));
  await send("Page.enable");
  await send("Runtime.enable");
  await send("Page.setLifecycleEventsEnabled", { enabled: true });
  // 窄图等比缩小桌面排版，避免把可滚动的手机表格截断。
  let layoutWidth = Math.max(1440, width);
  const sizePage = () =>
    send("Emulation.setDeviceMetricsOverride", {
      width: layoutWidth,
      height: 1200,
      deviceScaleFactor: (scale * width) / layoutWidth,
      mobile: false,
    });
  if (!dual) await sizePage();
  const nav = await send("Page.navigate", { url: url + "?poster" });
  if (nav.errorText) throw new Error(nav.errorText);
  loaderId = nav.loaderId;
  if (!loaded.has(loaderId)) await ready;
  if (dual) {
    const measured = await send("Runtime.evaluate", {
      expression: 'document.querySelector("main").offsetWidth',
    });
    layoutWidth = measured.result.value;
    await sizePage();
  }
  const layout = await send("Runtime.evaluate", {
    expression: `(async()=>{
      await document.fonts.ready;
      await Promise.all([...document.images].map(img=>img.decode()));
      await new Promise(requestAnimationFrame);

      if(![...document.fonts].some(f=>f.family==="Rubik"&&f.status==="loaded")) throw Error("Rubik 字体加载失败");
      if(${dual}) {
        const battles = document.querySelectorAll(".battle");
        if(battles.length<2 || battles.length!==document.querySelectorAll(".spark:has(path[stroke-linejoin])").length
           || [...battles].some(b=>b.querySelectorAll(".chart path[stroke-linejoin]").length!==b.querySelectorAll("tbody tr[data-plotted]").length)
           || !document.querySelector(".start tbody tr") || !document.querySelector(".perf tbody tr"))
          throw Error("多设备战斗曲线或明细缺失");
        const clipped = [...document.querySelectorAll("main, main *")].find(el=>el.clientWidth && el.scrollWidth>el.clientWidth+1);
        if(clipped) throw Error("海报内容超出宽度 " + clipped.tagName + " " + clipped.innerText?.slice(0,60));
      } else {
        const table = document.querySelector(".scroll");
        if(!document.querySelector("#trace path") || !table || table.scrollWidth>table.clientWidth)
          throw Error("帧率曲线或表格未完整绘制");
      }
      return ["main","#cover"].map(s=>Math.ceil(document.querySelector(s).getBoundingClientRect().height));
    })()`,
    awaitPromise: true,
    returnByValue: true,
  });
  if (layout.exceptionDetails) errors.push(layout.exceptionDetails);
  if (errors.length) throw new Error(JSON.stringify(errors));
  const [full, cover] = layout.result.value;
  // JPG 面向上传，最大宽度 1440 像素，复用同一份排版。
  const images = [
    [report, full, false],
    [overview, cover, false],
  ];
  if (dual) images.push([report.replace(/\.png$/i, ".jpg"), full, true]);
  for (const [filename, height, jpeg] of images) {
    const { data } = await send("Page.captureScreenshot", {
      ...(jpeg ? { format: "jpeg", quality: 94 } : { format: "png" }),
      captureBeyondViewport: true,
      clip: { x: 0, y: 0, width: layoutWidth, height, scale: jpeg ? Math.min(1, 1440 / (width * scale)) : 1 },
    });
    writeFileSync(filename, Buffer.from(data, "base64"));
    console.log("[chart] saved " + filename);
  }
}
let done = false;
const timer = setTimeout(() => {
  console.error("Chrome 导出超时");
  chrome.kill("SIGKILL");
}, 30000);
chrome.on("error", (error) => {
  console.error("无法启动 Chrome，请检查 CHROME_BIN", error);
  process.exitCode = 1;
});
chrome.on("close", (code) => {
  clearTimeout(timer);
  if (!done || code !== 0) {
    console.error("Chrome 导出失败", code, log);
    process.exitCode = 1;
  }
});
capture()
  .then(() => {
    done = true;
    return send("Browser.close");
  })
  .catch((error) => {
    console.error(error);
    process.exitCode = 1;
    chrome.kill();
  });
