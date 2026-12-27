// Only this file and the bundled mermaid build execute. Never mount diagram markup as live HTML.
(async () => {
  const host = document.getElementById("diagram");
  const fail = () => { host.textContent = host.dataset.error; };
  window.addEventListener("error", fail);
  try {
    const dark = document.documentElement.classList.contains("dark");
    const source = new TextDecoder().decode(Uint8Array.from(atob(host.dataset.input), c => c.charCodeAt(0)));
    host.removeAttribute("data-input");
    globalThis.mermaid.initialize({
      startOnLoad: false,
      theme: dark ? "dark" : "default",
      securityLevel: "strict",
      maxTextSize: 8192,
      maxEdges: 160,
      htmlLabels: false,
      flowchart: { htmlLabels: false },
      suppressErrorRendering: true
    });
    const {svg} = await globalThis.mermaid.render("flow", source);
    const parsed = new DOMParser().parseFromString(svg, "image/svg+xml");
    const root = parsed.documentElement;
    if (root.localName !== "svg" || root.namespaceURI !== "http://www.w3.org/2000/svg") return fail();
    const excluded = /^(?:script|foreignObject|iframe|object|embed|image|feImage|animate.*|set|audio|video)$/i;
    for (const node of parsed.querySelectorAll("*")) {
      if (node.namespaceURI !== root.namespaceURI || excluded.test(node.localName)) {
        node.remove();
        continue;
      }
      for (const attr of [...node.attributes]) {
        if (/^on/i.test(attr.name) || (attr.localName === "href" && !attr.value.startsWith("#")))
          node.removeAttributeNode(attr);
      }
    }
    const view = root.getAttribute("viewBox")?.trim().split(/[,\s]+/).map(Number);
    if (!view || view.length !== 4 || !view.every(Number.isFinite) ||
        view[2] <= 0 || view[3] <= 0 || Math.max(view[2], view[3]) > 14000) return fail();
    const image = new Image();
    image.alt = "Mermaid";
    image.onerror = fail;
    image.onload = () => host.replaceChildren(image);
    image.src = "data:image/svg+xml;charset=utf-8," + encodeURIComponent(new XMLSerializer().serializeToString(root));
  } catch { fail(); }
})();
