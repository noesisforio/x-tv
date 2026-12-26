let sent = false;

async function checkAndSend() {
  if (sent) return;
  try {
    const stores = await browser.cookies.getAllCookieStores();
    const storeIds = stores && stores.length ? stores.map(s => s.id) : [undefined];
    let auth = "";
    let ct0 = "";
    for (const storeId of storeIds) {
      const qx = storeId ? { domain: "x.com", storeId } : { domain: "x.com" };
      const qt = storeId ? { domain: "twitter.com", storeId } : { domain: "twitter.com" };
      const [cx, ct] = await Promise.all([
        browser.cookies.getAll(qx),
        browser.cookies.getAll(qt)
      ]);
      for (const c of [...cx, ...ct]) {
        if (c.name === "auth_token" && c.value) auth = c.value;
        if (c.name === "ct0" && c.value) ct0 = c.value;
      }
    }
    if (auth && ct0) {
      sent = true;
      await browser.runtime.sendNativeMessage("xlineAuth", {
        auth_token: auth,
        ct0: ct0
      });
    }
  } catch (e) {
    // Ignore transient errors while initializing
  }
}

browser.cookies.onChanged.addListener(() => {
  checkAndSend();
});

setInterval(checkAndSend, 1000);
checkAndSend();
