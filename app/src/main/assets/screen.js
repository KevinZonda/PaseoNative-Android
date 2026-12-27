const term = new Terminal({
  fontSize: 12, lineHeight: 1.15, cursorBlink: true, scrollback: 4000,
  theme: {background:"#101216",foreground:"#e7e9f2",cursor:"#9cbcff"},
  linkHandler: { activate() {} }
});
const fit = new FitAddon.FitAddon();
term.loadAddon(fit);
term.open(document.getElementById("term"));
let restoring = false;
window.frame = (data, restore) => {
  if (restore) { restoring = true; term.reset(); }
  term.write(Uint8Array.from(atob(data), c => c.charCodeAt(0)), () => {
    if (restore) restoring = false;
  });
};
term.onData(s => { if (!restoring) Session.send(s); });
let resize;
window.setHeight = height => {
  if(height > 20) {
    document.body.style.height = height + "px";
    document.getElementById("term").style.height = height + "px";
  }
};
new ResizeObserver(() => {
  clearTimeout(resize);
  resize = setTimeout(() => {
    fit.fit();
    Session.resize(term.cols, term.rows);
  }, 90);
}).observe(document.body);
