const term = new Terminal({
  fontSize: 12, lineHeight: 1.15, cursorBlink: true, scrollback: 4000, disableStdin: true,
  theme: {background:"#101216",foreground:"#e7e9f2",cursor:"#9cbcff"},
  linkHandler: { activate() {} }
});
const fit = new FitAddon.FitAddon();
term.loadAddon(fit);
term.open(document.getElementById("term"));
let inputEpoch = "";
let restoring = 0;
window.setInputEpoch = epoch => {
  inputEpoch = epoch;
  term.options.disableStdin = !epoch;
  if (!epoch) term.blur();
};
window.frame = (data, restore) => {
  // A snapshot replaces the retained screen. Put the ANSI full reset in the write
  // queue so pending bytes from the old connection are drained before replacement.
  if (restore) { restoring++; term.write("\x1bc"); }
  term.write(Uint8Array.from(atob(data), c => c.charCodeAt(0)), () => {
    if (restore) restoring--;
  });
};
term.onData(s => { if (inputEpoch && !restoring) Session.send(inputEpoch, s); });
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
