"use strict";

// Privileged half of the proxy router.
//
// proxy.onRequest names a request's sandbox only through its tab. A service worker's request has
// no tab and is reported as unsandboxed, so routing by tab sends it around the proxy. The request
// itself always carries its sandbox, in an attribute only privileged code can read.

/* global ExtensionCommon, ChromeUtils */

const { ProxyChannelFilter } = ChromeUtils.importESModule(
  "resource://gre/modules/ProxyChannelFilter.sys.mjs"
);

// GeckoView stores a session's contextId as "gvctx" and the hex of its bytes. Peel's are UUIDs.
const SAFE_CONTEXT_ID = /^gvctx((?:[0-7][0-9a-f])+)$/;

// Null for no sandbox. One that cannot be read is still a sandbox, just none with a route: Gecko
// connects directly after an exception here. The window is asked too, for a request the engine
// makes on a page's behalf without marking it.
function sandboxOf(channel) {
  try {
    const safe =
      channel.loadInfo?.originAttributes?.geckoViewSessionContextId ||
      channel.browserElement?.browsingContext?.originAttributes?.geckoViewSessionContextId;
    if (!safe) return null;
    const hex = SAFE_CONTEXT_ID.exec(safe)?.[1];
    return hex ? hex.replace(/../g, (byte) => String.fromCharCode(parseInt(byte, 16))) : "";
  } catch (_) {
    return "";
  }
}

class SandboxProxyFilter extends ProxyChannelFilter {
  getRequestData(channel, extraData) {
    return { url: channel.finalURL, sandbox: sandboxOf(channel), ...extraData };
  }
}

this.peelProxy = class extends ExtensionCommon.ExtensionAPI {
  getAPI(context) {
    const { extension } = context;
    return {
      peelProxy: {
        onRequest: new ExtensionCommon.EventManager({
          context,
          name: "peelProxy.onRequest",
          register: (fire) => {
            const filter = new SandboxProxyFilter(context, extension, (data) => fire.sync(data), {
              urls: extension.allowedOrigins,
            });
            return () => filter.destroy();
          },
        }).api(),
      },
    };
  }
};
