import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { after, before, test } from "node:test";
import { chromium } from "playwright";
import { preview } from "vite";

let server, browser;
before(async () => {
  server = await preview({
    preview: {
      host: "127.0.0.1",
      port: 0,
      headers: {
        "Content-Security-Policy": [
          "default-src 'self'", "script-src 'self' 'unsafe-inline'", "style-src 'self' 'unsafe-inline'",
          "img-src 'self' data: https:", "font-src 'self' data:", "connect-src 'self'",
        ].join("; "),
      },
    },
  });
  browser = await chromium.launch();
});
after(async () => {
  await browser?.close();
  await server?.close();
});

// Exercise the inline canvas-to-image pattern used by QR templates.
const qr = `const c = document.createElement("canvas");
c.getContext("2d").fillRect(0, 0, 10, 10);
document.getElementById("qr").src = c.toDataURL();`;
const hash = createHash("sha256").update(qr).digest("base64");
const policy = `default-src 'none'; script-src 'sha256-${hash}'; img-src data:; connect-src 'none'`;
const html = `<!DOCTYPE html><html><head><style>body { margin: 20px } @page { margin: 0 } .page { break-before: page }</style></head>
<body><div>TASLAK</div><img id="qr"><script>${qr}</script>
<div class="page">Sayfa 2</div><script>document.title = "unapproved"</script></body></html>`;

async function transform(t, csp) {
  const page = await browser.newPage();
  t.after(() => page.close());
  page.setDefaultTimeout(5000);
  await page.route("**/v1/transform", route => route.fulfill({
    contentType: "text/html",
    headers: csp ? { "content-security-policy": csp } : {},
    body: html,
  }));
  await page.goto(new URL("/transform", server.resolvedUrls.local[0]).href);
  await page.locator('input[type="file"]').first().setInputFiles({
    name: "sample.xml", mimeType: "application/xml", buffer: Buffer.from("<Invoice/>"),
  });
  await page.getByRole("button", { name: "Dönüştür", exact: true }).click();
  await page.frameLocator('iframe[title="HTML Preview"]').getByText("TASLAK").waitFor();
  return page;
}

// Never read application data. Only check whether the browser grants access.
function isolation() {
  const denied = read => {
    try { read(); return false; }
    catch (error) { return error.name === "SecurityError"; }
  };
  return {
    opaque: window.origin === "null",
    domDenied: denied(() => window.parent.document),
    storageDenied: denied(() => window.localStorage),
    margin: getComputedStyle(document.body).margin,
    secondPage: getComputedStyle(document.querySelector(".page")).breakBefore,
    qr: document.querySelector("#qr").naturalWidth > 0,
    title: document.title,
  };
}

const expected = {
  opaque: true, domDenied: true, storageDenied: true, margin: "20px", secondPage: "page", qr: true, title: "",
};

test("preview isolates scripts, preserves approved QR, original source and download", async t => {
  const page = await transform(t, policy);
  const frame = page.frameLocator('iframe[title="HTML Preview"]');
  await frame.locator('#qr[src^="data:image/png"]').waitFor();
  assert.deepEqual(await frame.locator("body").evaluate(isolation), expected);
  await page.getByRole("tab", { name: "HTML" }).click();
  assert.equal(await page.locator("pre code").textContent(), html);
  const download = page.waitForEvent("download");
  await page.getByRole("button", { name: "İndir" }).click();
  assert.equal((await download).suggestedFilename(), "preview.html");
});

test("printing uses an isolated document even from the source tab", async t => {
  const page = await transform(t, policy);
  await page.getByRole("tab", { name: "HTML" }).click();
  await page.addInitScript(`addEventListener("beforeprint", () =>
    console.info("print-state:" + JSON.stringify((${isolation})())))`);
  const printed = page.waitForEvent("console", msg => msg.text().startsWith("print-state:"));
  await page.getByRole("button", { name: "Yazdır" }).click();
  const state = JSON.parse((await printed).text().slice("print-state:".length));
  assert.deepEqual(state, { ...expected, margin: "0px" });
  assert.equal(page.context().pages().length, 1);
  await page.locator('iframe[title="Yazdırma"]').waitFor({ state: "detached" });
});

test("missing CSP keeps static content but grants no document scripts", async t => {
  const page = await transform(t, undefined);
  const frame = page.frameLocator('iframe[title="HTML Preview"]');
  assert.deepEqual(await frame.locator("body").evaluate(isolation), { ...expected, qr: false });
});
