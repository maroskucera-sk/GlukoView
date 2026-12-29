const PORTS = [
  { vid: 0x1a86, pid: 0x55d3, name: "Solo" },
  { vid: 0x303a, pid: 0x1001, name: "Duo" },
];

const btn = document.getElementById("btn");
const statusEl = document.getElementById("status");
const resultEl = document.getElementById("result");
const verdictEl = document.getElementById("verdict");
const detailEl = document.getElementById("detail");
const detailEnEl = document.getElementById("detail-en");
const logEl = document.getElementById("log");

function say(text) {
  statusEl.textContent = text;
}

function boardOf(info) {
  return PORTS.find((item) => item.vid === info.usbVendorId && item.pid === info.usbProductId) || null;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function openQuiet(port) {
  if (!port.readable) {
    await port.open({ baudRate: 115200, bufferSize: 131072 });
  }
  try {
    await port.setSignals({ dataTerminalReady: false, requestToSend: false });
  } catch {
    /* Niektoré porty signály nevedia nastaviť. Čítanie môže pokračovať. */
  }
}

async function closeQuiet(port) {
  if (!port) return;
  try { await port.close(); } catch { /* port už mohol zmiznúť po resete */ }
}

async function findGrantedPort(vid, pid) {
  const ports = await navigator.serial.getPorts();
  return ports.find((port) => {
    const info = port.getInfo();
    return info.usbVendorId === vid && info.usbProductId === pid;
  }) || null;
}

function usefulLines(text) {
  return text.split(/\r?\n/).map((line) => line.trim()).filter((line) =>
    /ESP-ROM:|rst:|\[board\]|\[ui\]|\[boot\]|detect:|panel=|touch 0x|language:|legal:|GVBOARD:|GlukoView|Ver\. /.test(line)
  );
}

function verdict(text, boardName) {
  if (text.includes("detect: AXS@0x3B")) {
    return {
      title: "Doska sa spoznala ako 3.5B.",
      detail: "Firmvér našiel dotyk 0x3B a zvolil displej 3.5B. Ak je obraz stále zlý, chyba je až v štarte displeja.",
      en: "The firmware found touch 0x3B and selected the 3.5B display.",
    };
  }
  if (text.includes("detect: no 0x3B")) {
    return {
      title: "Firmvér dosku zobral ako staršiu 3.5.",
      detail: "Dotyk 0x3B pri štarte neodpovedal. Na doske 3.5B potom ostane šum a dotyk nereaguje.",
      en: "Touch 0x3B did not answer, so the firmware selected the older 3.5 display.",
    };
  }
  if (boardName === "Solo") {
    return {
      title: "Pripojené je kruhové Solo.",
      detail: "Táto kontrola hľadá rozpoznanie širokej dosky Duo. Na Solo tieto riadky nie sú.",
      en: "The connected board is the round Solo. This check looks for the wide Duo display detect lines.",
    };
  }
  if (/ESP-ROM:|rst:|\[board\]|\[ui\]|\[boot\]/.test(text)) {
    return {
      title: "Doska poslala výpis, rozpoznanie displeja v ňom ale nie je.",
      detail: "Odfoť celý výsledok. Podľa neho sa dá pozrieť, kde sa štart zastavil.",
      en: "The board sent a log, but the display detect line is missing.",
    };
  }
  return {
    title: "Z dosky neprišiel žiadny výpis.",
    detail: "Program sa nespustil, alebo doska ostala v nahrávaní. Odpoj kábel na 3 sekundy, pripoj ho a skús kontrolu znova.",
    en: "No log arrived. Unplug the cable for 3 seconds, plug it back in and run the check again.",
  };
}

function startPump(port, chunks) {
  const state = { stop: false, error: null, reader: null, done: null };
  state.done = (async () => {
    const reader = port.readable.getReader();
    state.reader = reader;
    const decoder = new TextDecoder();
    try {
      while (!state.stop) {
        const got = await reader.read();
        if (got.done) break;
        if (got.value) chunks.push(decoder.decode(got.value, { stream: true }));
      }
    } catch (error) {
      state.error = error;
    } finally {
      try { reader.releaseLock(); } catch { /* čítanie už skončilo odpojením */ }
    }
  })();
  return state;
}

async function stopPump(state) {
  if (!state) return;
  state.stop = true;
  try { await state.reader.cancel(); } catch { /* port už mohol zmiznúť */ }
  try { await state.done; } catch { /* čítanie skončilo chybou portu */ }
}

async function runCheck() {
  if (!navigator.serial) {
    say("Otvor túto stránku v Chrome alebo Edge na počítači.");
    return;
  }
  btn.disabled = true;
  resultEl.classList.remove("show");
  logEl.textContent = "";
  let port = null;
  const chunks = [];
  try {
    say("Vyber port dosky.");
    port = await navigator.serial.requestPort({
      filters: PORTS.map((item) => ({ usbVendorId: item.vid, usbProductId: item.pid })),
    });
    const info = port.getInfo();
    const board = boardOf(info);
    const boardName = board ? board.name : "neznáma";
    say(`Port ${boardName}. Stlač na doske RESET a počkaj.`);
    await openQuiet(port);

    const started = Date.now();
    let sawBoot = false;
    let pump = startPump(port, chunks);
    while (Date.now() - started < 25000) {
      if (pump.error || !port.readable) {
        await stopPump(pump);
        await closeQuiet(port);
        say("Doska sa reštartuje. Čakám, kým sa znova pripojí.");
        port = null;
        const waitUntil = Date.now() + 8000;
        while (!port && Date.now() < waitUntil) {
          await sleep(250);
          port = await findGrantedPort(info.usbVendorId, info.usbProductId);
        }
        if (!port) throw new Error("Doska sa po resete znova nepripojila. Odpoj kábel, pripoj ho a skús to znova.");
        await openQuiet(port);
        pump = startPump(port, chunks);
      }
      const text = chunks.join("");
      if (!sawBoot && /ESP-ROM:|rst:|\[board\]|detect:/.test(text)) {
        sawBoot = true;
        say("Výpis prišiel. Ešte chvíľu čítam.");
      }
      if (sawBoot && (text.includes("detect:") || /\[ui\]|language:|legal:/.test(text))) {
        const tail = Date.now() + 2500;
        while (Date.now() < tail && !pump.error) await sleep(200);
        break;
      }
      await sleep(200);
    }
    await stopPump(pump);

    await closeQuiet(port);
    const text = chunks.join("");
    const lines = usefulLines(text);
    const view = verdict(text, boardName);
    verdictEl.textContent = view.title;
    detailEl.textContent = view.detail;
    detailEnEl.textContent = view.en;
    logEl.textContent = [
      `port: ${boardName}`,
      `usb: ${info.usbVendorId.toString(16)}:${info.usbProductId.toString(16)}`,
      "",
      lines.length ? lines.join("\n") : "(žiadny rozpoznaný riadok)",
    ].join("\n");
    resultEl.classList.add("show");
    say("Hotovo. Odfoť výsledok nižšie.");
  } catch (error) {
    const message = error && error.message ? error.message : String(error);
    if (/No port selected|cancel/i.test(message)) say("Zrušené.");
    else say(message);
    await closeQuiet(port);
  } finally {
    btn.disabled = false;
  }
}

btn.addEventListener("click", runCheck);
