exportFunction(function (value) {
  if (!window.navigator.userActivation?.hasBeenActive || document.visibilityState !== "visible") {
    return false;
  }

  const durations = Array.isArray(value) ? value : [value];
  const length = durations.length;
  if (length > 20) return false;

  const pattern = [];
  for (let index = 0; index < length; index++) {
    const duration = durations[index];
    if (!Number.isFinite(duration) || duration < 0 || duration > 10000) return false;
    pattern.push(Math.floor(duration));
  }

  browser.runtime.sendNativeMessage("peelVibration", { pattern }).catch(() => {});
  return true;
}, window.wrappedJSObject.navigator, { defineAs: "vibrate" });
