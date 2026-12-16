/** srcdoc does not inherit the transform response headers. Only reuse its script hashes. */
export function isolatedDocument(html: string, csp: string, print = false): string {
  const directive = csp.split(";").find(part => /^script-src\s/i.test(part.trim()));
  const scripts = directive?.trim().split(/\s+/).filter(token =>
    /^'sha256-[A-Za-z0-9+/]{43}='$/.test(token)
  ) ?? [];

  let printSetup = "";
  if (print) {
    const nonce = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(16))));
    scripts.push(`'nonce-${nonce}'`);
    printSetup = `<script nonce="${nonce}">
        addEventListener("load", () => {
          const style = document.createElement("style");
          style.textContent = "@page { margin: 15mm } body { margin: 0 }";
          document.head.appendChild(style);
          setTimeout(() => window.print(), 0);
        }, { once: true });
        addEventListener("afterprint", () => parent.postMessage("print-finished", "*"), { once: true });
      </script>`;
  }

  const policy = [
    "default-src 'none'", "base-uri 'none'", "form-action 'none'", "connect-src 'none'",
    "img-src 'self' data: https:", "font-src 'self' data:", "style-src 'self' 'unsafe-inline'",
    "script-src " + (scripts.join(" ") || "'none'"),
  ].join("; ");

  // Install the policy before any template content. Preserve the original document mode.
  const doctype = html.match(/^\s*<!doctype\s+html\s*>/i)?.[0] ?? "";
  return `${doctype}<meta http-equiv="Content-Security-Policy" content="${policy}">` +
    `<meta name="referrer" content="no-referrer">${printSetup}${html.slice(doctype.length)}`;
}
