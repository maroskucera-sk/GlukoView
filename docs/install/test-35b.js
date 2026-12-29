import { ESPLoader, Transport } from "./vendor/esptool-js-0.5.7.js?v=6";

const DUO = { vid: 0x303a, pid: 0x1001, name: "Duo" };
const statusEl = document.getElementById("status");
const barEl = document.getElementById("bar");
const logEl = document.getElementById("log");
let busy = false;

function say(text) {
  statusEl.textContent = text;
}

function log(line) {
  const text = String(line ?? "").replace(/\u001b\[[0-9;]*m/g, "");
  if (!text.trim()) return;
  logEl.hidden = false;
  logEl.textContent += (logEl.textContent ? "\n" : "") + text.trim();
  logEl.scrollTop = logEl.scrollHeight;
}

function md5hex(bytes) {
  let buffer;
  if (typeof bytes === "string") {
    const out = new Uint8Array(bytes.length);
    for (let i = 0; i < bytes.length; i++) out[i] = bytes.charCodeAt(i) & 255;
    buffer = out.buffer;
  } else {
    buffer = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
  }
  return SparkMD5.ArrayBuffer.hash(buffer);
}

function raceMs(promise, ms) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error("reset-timeout")), ms);
    promise.then(
      (value) => {
        clearTimeout(timer);
        resolve(value);
      },
      (error) => {
        clearTimeout(timer);
        reject(error);
      },
    );
  });
}

async function restartDuo(transport) {
  const port = transport.device;
  if (transport.reader) {
    try { await raceMs(transport.reader.cancel(), 800); } catch { /* čítanie už mohlo skončiť */ }
    try { transport.reader.releaseLock(); } catch { /* zámok už nie je náš */ }
    transport.reader = undefined;
  }
  const both = (dtr, rts) => port.setSignals({ dataTerminalReady: dtr, requestToSend: rts });
  const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
  await both(false, true);
  await wait(200);
  await both(false, false);
  await wait(200);
  try { await raceMs(port.close(), 1500); } catch { /* port sa zatvorí odpojením */ }
}

function setBusy(on) {
  busy = on;
  document.getElementById("btn-test").disabled = on;
  document.getElementById("btn-restore").disabled = on;
}

async function loadParts(folder) {
  const manifestUrl = new URL(`${folder}/manifest.json?v=1`, import.meta.url);
  const manifest = await (await fetch(manifestUrl)).json();
  const parts = [];
  for (const part of manifest.builds[0].parts) {
    const response = await fetch(new URL(`${part.path}?v=${encodeURIComponent(manifest.version)}`, manifestUrl));
    if (!response.ok) throw new Error(`Chýba súbor ${part.path}. / Missing ${part.path}.`);
    parts.push({
      data: new Uint8Array(await response.arrayBuffer()),
      address: part.offset,
    });
  }
  return parts;
}

async function flash(folder, restoring) {
  if (busy) return;
  if (!navigator.serial) {
    say("Otvor túto stránku v Chrome alebo Edge na počítači. / Open this page in Chrome or Edge on a computer.");
    return;
  }
  setBusy(true);
  logEl.hidden = true;
  logEl.textContent = "";
  barEl.hidden = false;
  barEl.value = 0;
  let transport = null;
  let wrote = false;
  try {
    say("Načítavam súbory. / Loading files.");
    const parts = await loadParts(folder);
    const total = parts.reduce((sum, part) => sum + part.data.length, 0);
    say("Vyber port Duo. / Choose the Duo port.");
    const port = await navigator.serial.requestPort({
      filters: [{ usbVendorId: DUO.vid, usbProductId: DUO.pid }],
    });
    const info = port.getInfo();
    if (info.usbVendorId !== DUO.vid || info.usbProductId !== DUO.pid) {
      throw new Error("Toto nie je Duo. / This is not the Duo board.");
    }
    transport = new Transport(port, false);
    const loader = new ESPLoader({
      transport,
      baudrate: 115200,
      romBaudrate: 115200,
      serialOptions: { bufferSize: 131072 },
      terminal: {
        clean() {},
        writeLine(line) { log(line); },
        write(line) { log(line); },
      },
    });
    say("Pripájam dosku. / Connecting.");
    const chip = await loader.main();
    if (!String(chip).includes("ESP32-S3")) {
      throw new Error("Pripojený čip nie je ESP32-S3. / The connected chip is not an ESP32-S3.");
    }
    say("Pripravujem zápis. Prehliadač môže chvíľu nereagovať. / Preparing the write. The browser may pause briefly.");
    log("Stub beží, začínam zápis. / Stub is running, starting the write.");
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    say("Nahrávam. Neodpájaj kábel. / Flashing. Do not unplug.");
    await loader.writeFlash({
      fileArray: parts,
      flashSize: "16MB",
      flashMode: "keep",
      flashFreq: "keep",
      eraseAll: false,
      compress: true,
      reportProgress(_fileIndex, written, fileTotal) {
        const before = parts.slice(0, _fileIndex).reduce((sum, part) => sum + part.data.length, 0);
        barEl.value = Math.min(100, ((before + written) / total) * 100);
        if (fileTotal) say(`Nahrávam ${Math.round(barEl.value)} %. / Flashing ${Math.round(barEl.value)}%.`);
      },
      calculateMD5Hash: md5hex,
    });
    wrote = true;
    barEl.value = 100;
    log("Zápis overený. / Write verified.");
    say("Zápis overený, púšťam dosku. / Write verified, releasing the board.");
    let restartFailed = false;
    try {
      await raceMs(restartDuo(transport), 5000);
    } catch {
      restartFailed = true;
    }
    transport = null;
    const done = restoring
      ? "Hotovo. Na doske je znova pôvodný firmvér. Odfoť displej. / Done. The original firmware is back. Photograph the screen."
      : "Hotovo. Pozri sa na displej a odfoť ho. / Done. Look at the screen and photograph it.";
    log(done);
    log("Ak ostane len čierne podsvietenie, odpoj kábel na 3 sekundy. / If only the black backlight stays on, unplug the cable for 3 seconds.");
    if (restartFailed) {
      log("Reštart z prehliadača sa nepodaril, po odpojení sa program spustí sám. / The browser restart failed. The program starts after you unplug.");
    }
    say(done);
  } catch (error) {
    const message = error && error.message ? error.message : String(error);
    if (/No port selected|cancel/i.test(message)) {
      say("Zrušené. / Cancelled.");
    } else if (wrote) {
      say("Súbory sú nahraté, ale reštart zlyhal. Odpoj a znova pripoj kábel. / Files are written, but the restart failed. Unplug and reconnect.");
      log(message);
    } else {
      say(message + " Pri Duo podrž BOOT, stlač RESET a pusti BOOT. / On Duo, hold BOOT, press RESET, release BOOT.");
      log(message);
    }
    if (transport) {
      try { await transport.disconnect(); } catch { /* port už môže byť zatvorený */ }
    }
  } finally {
    setBusy(false);
  }
}

if (md5hex(new TextEncoder().encode("abc")) !== "900150983cd24fb0d6963f7d28e17f72") {
  say("Kontrola súčtu na tejto stránke nesedí. Nahrávanie je zastavené. / The checksum on this page is wrong. Flashing is stopped.");
  setBusy(true);
} else {
  document.getElementById("btn-test").addEventListener("click", () => flash("test-35b/duo", false));
  document.getElementById("btn-restore").addEventListener("click", () => flash("duo", true));
}
