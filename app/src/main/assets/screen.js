const term = new Terminal({
  fontSize: 12, lineHeight: 1.15, cursorBlink: true, scrollback: 4000, disableStdin: true,
  theme: {background:"#101216",foreground:"#e7e9f2",cursor:"#9cbcff"},
  linkHandler: { activate() {} }
});
const fit = new FitAddon.FitAddon();
term.loadAddon(fit);
term.open(document.getElementById("term"));
let inputEpoch = "";
let directInput = true;
let replay = null;
let committing = "";
const busy = () => !!(replay || committing);
const syncInput = () => { term.options.disableStdin = !inputEpoch || !directInput || busy(); };
window.setInputEpoch = (epoch, direct = true) => {
  inputEpoch = epoch;
  directInput = direct;
  if (!epoch) {
    replay = null;
    committing = "";
  }
  if (!epoch || !direct) term.blur();
  syncInput();
};
term.onData(s => { if (inputEpoch && directInput && !busy()) Session.send(inputEpoch, s); });

function fitViewport() {
  if (busy()) return;
  fit.fit();
  Session.resize(term.cols, term.rows);
}

// Keep the previous screen through a dropped download. Once complete, put the
// reset, source dimensions, raw UTF-8 chunks and viewport fit in xterm write
// order. Live bytes queued immediately after ReplayEnd see the fitted size.
function commit({ token, cols, rows, chunks }) {
  replay = null;
  committing = token;
  syncInput();
  term.write("\x1bc", () => {
    if (cols && rows) term.resize(cols, rows);
  });
  for (const bytes of chunks) term.write(bytes);
  term.write("", () => {
    if (committing !== token) {
      // A disconnect during the write queue still needs to undo the source size.
      fitViewport();
      return;
    }
    committing = "";
    fitViewport();
    syncInput();
    Session.replayed(token, true);
  });
}

function metadata(bytes) {
  const state = JSON.parse(new TextDecoder().decode(bytes));
  const { cols, rows } = state;
  if (!Number.isInteger(cols) || cols < 1 || cols > 1024 ||
      !Number.isInteger(rows) || rows < 1 || rows > 1024) throw Error("Invalid replay size");
  return state;
}

const Output = 1, Snapshot = 4, Restore = 5, ReplayBegin = 6, ReplayData = 7, ReplayEnd = 8;
const maxReplayBytes = 16 * 1024 * 1024;
window.frame = (data, opcode, token) => {
  const bytes = Uint8Array.from(atob(data), c => c.charCodeAt(0));
  try {
    switch (opcode) {
      case Output:
        term.write(bytes);
        break;
      case Snapshot: {
        const state = metadata(bytes);
        commit({ token, cols: state.cols, rows: state.rows, chunks: [snapshotAnsi(state)] });
        break;
      }
      case Restore:
        commit({ token, chunks: [bytes] });
        break;
      case ReplayBegin: {
        const { cols, rows, retainedHistoryLines } = metadata(bytes);
        if (!Number.isInteger(retainedHistoryLines) || retainedHistoryLines < 0)
          throw Error("Invalid replay history");
        replay = { token, cols, rows, chunks: [], size: 0 };
        syncInput();
        break;
      }
      case ReplayData:
        if (!replay || !bytes.length) break;
        replay.size += bytes.length;
        if (replay.size > maxReplayBytes || replay.chunks.length >= 16384)
          throw Error("Replay too large");
        replay.chunks.push(bytes);
        break;
      case ReplayEnd:
        if (replay) commit(replay);
        break;
    }
  } catch {
    const failed = token || replay?.token;
    replay = null;
    if (failed) Session.replayed(failed, false);
  }
};

// Older hosts send a cell grid. Emit a full-width run for each soft wrap so
// xterm records the continuation itself, including across the scrollback seam.
function snapshotAnsi({ scrollback, grid, scrollbackWrapped, gridWrapped, cursor, cols, rows }) {
  if (!Array.isArray(scrollback) || !Array.isArray(grid) || grid.length > rows ||
      !Number.isInteger(cursor.row) || !Number.isInteger(cursor.col)) throw Error("Invalid grid");
  const hasWraps = (!scrollback.length || scrollbackWrapped?.length === scrollback.length) &&
    gridWrapped?.length === grid.length;
  // Without wrap flags preserve the old grid verbatim, even if wide glyphs
  // plus their placeholders occupy more cells than the source width.
  const parts = hasWraps ? [] : ["\x1b[?7l"];
  let style = "";
  function draw(lines, wrapped, history) {
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      if (!Array.isArray(line) || line.length > cols) throw Error("Invalid row");
      const soft = hasWraps && wrapped[i] === true;
      let length = soft ? cols : line.length;
      while (!soft && length && line[length - 1].char === " " && !cellStyle(line[length - 1])) length--;
      for (let j = 0; j < length; j++) {
        const cell = line[j] ?? { char: " " };
        if (cell.char === "") continue; // second cell of a wide glyph
        const next = cellStyle(cell);
        if (next !== style) parts.push("\x1b[0" + next + "m");
        style = next;
        parts.push(cell.char.replace(/[\x00-\x1f\x7f-\x9f]/g, " "));
      }
      if (!soft && (history || i < lines.length - 1)) parts.push("\r\n");
    }
  }
  draw(scrollback, scrollbackWrapped, true);
  draw(grid, gridWrapped, false);
  if (!hasWraps) parts.push("\x1b[?7h");
  parts.push("\x1b[0m");
  const shape = { block: 1, underline: 3, bar: 5 }[cursor.style];
  if (Number.isInteger(shape)) parts.push("\x1b[" + (shape + (cursor.blink === false ? 1 : 0)) + " q");
  parts.push("\x1b[" + (cursor.row + 1) + ";" + (cursor.col + 1) + "H", cursor.hidden ? "\x1b[?25l" : "\x1b[?25h");
  return parts.join("");
}

function cellStyle(cell) {
  let codes = "";
  if (cell.bold) codes += ";1";
  if (cell.dim) codes += ";2";
  if (cell.italic) codes += ";3";
  if (cell.underline) codes += ";4";
  if (cell.inverse) codes += ";7";
  if (cell.strikethrough) codes += ";9";
  for (const key of ["fg", "bg"]) {
    const mode = cell[key + "Mode"], color = cell[key];
    if (!Number.isInteger(color)) continue;
    const base = key === "fg" ? 30 : 40;
    if (mode === 1) codes += ";" + (base + (color >= 8 ? 60 : 0) + (color & 7));
    if (mode === 2) codes += ";" + (base + 8) + ";5;" + (color & 255);
    if (mode === 3) codes += ";" + (base + 8) + ";2;" + [color >> 16 & 255, color >> 8 & 255, color & 255].join(";");
  }
  return codes;
}

let resize;
window.setHeight = height => {
  if(height > 20) {
    document.body.style.height = height + "px";
    document.getElementById("term").style.height = height + "px";
  }
};
new ResizeObserver(() => {
  clearTimeout(resize);
  resize = setTimeout(fitViewport, 90);
}).observe(document.body);
