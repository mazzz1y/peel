"use strict";

// Per-sandbox proxy routing for Peel.
//
// Kotlin assigns each webapp / group a stable contextId (its UUID), sets it as the GeckoSession's
// contextId, and pushes a table of routes by contextId over the native messaging port at connect
// time. peelProxy.onRequest (parent.js) names the contextId of every request, a service worker's
// included.
//
// FAIL-CLOSED: a sandbox without a matching route is unreachable. Likewise, while no routes have
// been received (e.g. the native port just disconnected) every sandboxed request is unreachable.
// Non-sandbox requests always go DIRECT.

const NATIVE_APP = "proxyRouter";

let port = null;
let routes = new Map();

const DIRECT = { type: "direct" };
// 0.0.0.0:1 is unreachable; produces NS_ERROR_PROXY_CONNECTION_REFUSED.
const FAIL_CLOSED = { type: "http", host: "0.0.0.0", port: 1, failoverTimeout: 5 };

function connect() {
  try { port = browser.runtime.connectNative(NATIVE_APP); }
  catch (_) { setTimeout(connect, 1000); return; }
  port.onMessage.addListener(handleNativeMessage);
  port.onDisconnect.addListener(() => {
    port = null;
    // Invalidate routes so a sandboxed request during the reconnect window
    // fails closed instead of matching a stale (potentially mis-configured)
    // table that may no longer reflect Kotlin's intent.
    routes = new Map();
    setTimeout(connect, 1000);
  });
  try { port.postMessage({ type: "hello" }); } catch (_) { }
}

function handleNativeMessage(msg) {
  if (!msg || typeof msg !== "object") return;
  if (msg.cmd === "set-routes") {
    const next = new Map();
    const r = msg.routes || {};
    for (const k of Object.keys(r)) next.set(k, normalizeConfig(r[k]));
    routes = next;
    const seq = typeof msg.seq === "number" ? msg.seq : -1;
    if (seq >= 0 && port) {
      try { port.postMessage({ type: "routes-ack", seq: seq }); } catch (_) { }
    }
  }
}

function normalizeConfig(cfg) {
  if (!cfg || typeof cfg !== "object") return null;
  if (cfg.type === "direct") return { type: "direct" };
  return {
    type: cfg.type || "http",
    host: cfg.host || "",
    port: cfg.port || 0,
    username: cfg.username || null,
    password: cfg.password || null,
    remoteDns: !!cfg.remoteDns,
    bypass: Array.isArray(cfg.bypass) ? cfg.bypass : [],
  };
}

function safeHostFromUrl(url) {
  if (!url || typeof url !== "string") return "";
  try { return new URL(url).hostname || ""; } catch (_) { return ""; }
}

function ipv6ToBytes(ip) {
  // The URL parser rejects malformed addresses and leaves only hex groups with one "::".
  const canonical = safeHostFromUrl("http://[" + ip.replace(/^\[|\]$/g, "") + "]/");
  if (!canonical) return null;
  const parts = canonical.slice(1, -1).split("::");
  const head = parts[0] ? parts[0].split(":") : [];
  const tail = parts[1] ? parts[1].split(":") : [];
  const groups = head.concat(new Array(8 - head.length - tail.length).fill("0"), tail);
  return groups.flatMap((group) => {
    const v = parseInt(group, 16);
    return [v >> 8, v & 0xff];
  });
}

function ipToBytes(ip) {
  if (ip.indexOf(":") !== -1) return ipv6ToBytes(ip);
  if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(ip)) return null;
  const bytes = ip.split(".").map(Number);
  return bytes.every((b) => b <= 255) ? bytes : null;
}

function cidrMatch(host, cidr) {
  const slash = cidr.indexOf("/");
  if (slash < 0) return false;
  const prefix = cidr.substring(slash + 1).trim();
  if (!/^\d{1,3}$/.test(prefix)) return false;
  const bits = Number(prefix);
  const hostBytes = ipToBytes(host);
  const netBytes = ipToBytes(cidr.substring(0, slash).trim());
  if (!hostBytes || !netBytes) return false;
  if (hostBytes.length !== netBytes.length) return false;
  if (bits > hostBytes.length * 8) return false;
  const full = bits >> 3;
  const rem = bits & 7;
  for (let i = 0; i < full; i++) {
    if (hostBytes[i] !== netBytes[i]) return false;
  }
  if (rem === 0) return true;
  if (full >= hostBytes.length) return true;
  const mask = (0xff << (8 - rem)) & 0xff;
  return (hostBytes[full] & mask) === (netBytes[full] & mask);
}

function matchBypass(host, list) {
  if (!list || list.length === 0) return false;
  const h = host.toLowerCase();
  // The URL parser keeps an IPv6 address in brackets, which a list entry may lack.
  const plain = (name) => name.replace(/^\[|\]$/g, "");
  for (let i = 0; i < list.length; i++) {
    const r = (list[i] || "").trim().toLowerCase();
    if (!r) continue;
    if (r.indexOf("*.") === 0) {
      if (h === r.substring(2) || h.endsWith(r.substring(1))) return true;
    } else if (r.indexOf("/") !== -1) {
      if (cidrMatch(h, r)) return true;
    } else if (plain(h) === plain(r)) {
      return true;
    }
  }
  return false;
}

function buildProxyInfo(cfg, url) {
  if (!cfg) return null;
  if (cfg.type === "direct") return DIRECT;
  const host = safeHostFromUrl(url);
  if (host && matchBypass(host, cfg.bypass)) return DIRECT;
  // Gecko drops a proxy it finds invalid and connects directly, so such a route is blocked here.
  if (typeof cfg.host !== "string" || !cfg.host || /\s/.test(cfg.host)) return null;
  if (!Number.isInteger(cfg.port) || cfg.port < 1 || cfg.port > 65535) return null;
  const isSocks = cfg.type === "socks" || cfg.type === "socks4" || cfg.type === "socks5";
  const info = {
    type: cfg.type === "socks5" ? "socks" : cfg.type,
    host: cfg.host,
    port: cfg.port,
    failoverTimeout: 10,
  };
  if (cfg.username) info.username = cfg.username;
  if (cfg.password) info.password = cfg.password;
  if (isSocks) info.proxyDNS = !!cfg.remoteDns;
  return info;
}

browser.peelProxy.onRequest.addListener(({ url, sandbox }) => {
  if (sandbox === null) return DIRECT;
  try {
    return buildProxyInfo(routes.get(sandbox), url || "") || FAIL_CLOSED;
  } catch (_) {
    return FAIL_CLOSED;
  }
});

connect();
