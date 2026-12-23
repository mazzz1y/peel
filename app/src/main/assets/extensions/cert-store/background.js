"use strict";

// Unprivileged half of the Peel certificate store: relays the PEM list Kotlin
// pushes over native messaging into the privileged peelCerts experiment API,
// and acks so Kotlin knows trust is in place before the first page load.

const NATIVE_APP = "certStore";

let port = null;
// One at a time: each sync decides what to delete from what the previous one installed.
let queue = Promise.resolve();

function connect() {
  try {
    port = browser.runtime.connectNative(NATIVE_APP);
  } catch (e) {
    setTimeout(connect, 1000);
    return;
  }
  const source = port;
  source.onMessage.addListener((msg) => {
    queue = queue.then(() => handleNativeMessage(msg, source)).catch(() => {});
  });
  port.onDisconnect.addListener(() => {
    port = null;
    setTimeout(connect, 1000);
  });
  try {
    port.postMessage({ type: "hello" });
  } catch (e) {
    // The port died between connect and hello; onDisconnect will retry.
  }
}

async function handleNativeMessage(msg, source) {
  if (!msg || typeof msg !== "object") {
    return;
  }
  // Without a list there is nothing to go by; an empty one means remove everything.
  if (msg.cmd !== "sync" || !Array.isArray(msg.certs)) {
    return;
  }

  const seq = typeof msg.seq === "number" ? msg.seq : -1;

  let result = { installed: [], errors: [] };
  let failure = null;
  try {
    result = await browser.peelCerts.sync(msg.certs);
  } catch (e) {
    failure = String(e);
  }

  if (seq < 0 || source !== port) {
    return;
  }
  try {
    source.postMessage({
      type: "sync-ack",
      seq,
      installed: result.installed || [],
      errors: result.errors || [],
      failure,
    });
  } catch (e) {
    // Kotlin will retry on reconnect.
  }
}

connect();
