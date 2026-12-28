const { test } = require("node:test");
const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const { runInNewContext } = require("node:vm");
const { Terminal } = require("../../main/assets/xterm.js");

function harness(t) {
  const sent = [];
  const commits = [];
  const sizes = [];
  const window = {};
  let terminal, resize;
  let viewport = [80, 24];
  // Use the bundled parser and write queue. The test has no browser layout or WebView.
  runInNewContext(readFileSync(require.resolve("../../main/assets/screen.js"), "utf8"), {
    Terminal: class extends Terminal {
      open() { terminal = this; }
      blur() {}
    },
    FitAddon: { FitAddon: class { activate() {} dispose() {} fit() { terminal.resize(...viewport); } } },
    ResizeObserver: class { constructor(fn) { resize = fn; } observe() {} },
    document: { getElementById() {} },
    Session: {
      send: (epoch, text) => sent.push([epoch, text]),
      resize: (cols, rows) => sizes.push([cols, rows]),
      replayed: (id, ok) => commits.push([id, ok]),
    },
    window, atob, Uint8Array, TextDecoder, clearTimeout() {}, setTimeout(fn) { fn(); },
  });
  t.after(() => terminal.dispose());
  const flush = () => new Promise(done => terminal.write("", done));
  const line = (index = 0) => terminal.buffer.active.getLine(index).translateToString(true);
  const frame = (text, opcode = 1, id = "") => window.frame(Buffer.from(text).toString("base64"), opcode, id);
  const fit = (cols, rows) => { viewport = [cols, rows]; resize(); };
  const begin = id => frame(JSON.stringify({ cols: 6, rows: 4, retainedHistoryLines: 0 }), 6, id);
  return { terminal, window, frame, begin, flush, line, sent, commits, sizes, fit };
}

test("local command mode blocks direct typing without interrupting replay", async t => {
  const { terminal, window, frame, flush, line, sent, commits } = harness(t);
  window.setInputEpoch("one");
  frame("screen", 5, "snapshot");
  window.setInputEpoch("one", false);
  await flush();
  assert.deepEqual(commits, [["snapshot", true]]);
  assert.equal(line(), "screen");
  terminal.input("\x1b[A");
  window.setInputEpoch("one", true);
  terminal.input("b");
  assert.deepEqual(sent, [["one", "b"]]);
});

test("offline input is dropped and a reconnect snapshot replaces queued output", async t => {
  const { terminal, window, frame, flush, line, sent } = harness(t);
  window.setInputEpoch("one");
  frame("retained", 5, "initial");
  await flush();
  terminal.input("a");
  window.setInputEpoch("");
  terminal.input("offline");
  assert.equal(line(), "retained");
  assert.deepEqual(sent, [["one", "a"]]);

  frame(" stale bytes");
  frame("retained", 5, "reconnect");
  window.setInputEpoch("two");
  terminal.input("during restore");
  frame(" tail");
  await flush();
  terminal.input("b");
  assert.equal(line(), "retained tail");
  assert.deepEqual(sent, [["one", "a"], ["two", "b"]]);
});

test("a partial replay preserves the retained screen and cannot cross a reconnect", async t => {
  const { window, terminal, frame, begin, line, sent, flush, commits } = harness(t);
  window.setInputEpoch("one");
  frame("kept");
  begin("old");
  frame("discard", 7);
  terminal.input("blocked");
  await flush();
  assert.equal(line(), "kept");
  window.setInputEpoch("");
  frame("", 8);
  begin("new");
  frame("ok", 7);
  frame("", 8);
  await flush();
  window.setInputEpoch("two");
  terminal.input("ready");
  assert.deepEqual(sent, [["two", "ready"]]);
  assert.equal(line(), "ok");
  assert.deepEqual(commits, [["new", true]]);
});

test("chunked ANSI restores at wire width then fits before live output", async t => {
  const { window, terminal, frame, begin, line, sent, flush, commits, fit, sizes } = harness(t);
  window.setInputEpoch("one");
  begin("snap");
  fit(12, 4);
  assert.deepEqual(sizes, []);
  // Source row 3 moves to row 2 when the first two rows reflow at 12 columns.
  const data = Buffer.from("\x1b[31m中文1234\x1b[0m\x1b[3;1Hend\x1b[6n");
  for (const byte of data) frame([byte], 7);
  frame("", 8);
  terminal.input("too soon");
  frame(" live");
  await flush();
  assert.deepEqual(commits, [["snap", true]]);
  assert.deepEqual(sizes, [[12, 4]]);
  assert.deepEqual(sent, []);
  assert.equal(line(), "中文1234");
  assert.equal(line(1), "end live");
  assert.equal(terminal.buffer.active.getLine(0).getCell(0).getFgColor(), 1);
  fit(6, 4);
  assert.equal(line(), "中文12");
  assert.equal(line(1), "34");
});

test("legacy snapshots preserve grid and scrollback soft wraps, wide cells and hard breaks", async t => {
  const { frame, line, flush, commits, fit, terminal } = harness(t);
  fit(12, 4);
  const cells = text => Array.from(text, char => ({ char }));
  const snapshot = {
    cols: 4, rows: 4,
    scrollback: [cells("abcd")], scrollbackWrapped: [true],
    grid: [[{ char: "中", bold: true }, { char: "" }, ...cells("ef")], cells("gh"), cells("ok"), []],
    gridWrapped: [true, false, false, false],
    cursor: { row: 3, col: 0 },
  };
  frame(JSON.stringify(snapshot), 4, "grid");
  await flush();
  assert.deepEqual(commits, [["grid", true]]);
  assert.equal(line(), "abcd中efgh");
  assert.ok(terminal.buffer.active.getLine(0).getCell(4).isBold());
  assert.equal(line(1), "ok");
});

test("bad metadata and orphan chunks cannot replace the terminal", async t => {
  const { frame, flush, commits, line } = harness(t);
  frame("retained");
  frame('{"cols":2,"rows":1,"retainedHistoryLines":-1}', 6, "bad");
  frame("ignored", 7);
  frame("", 8);
  await flush();
  assert.deepEqual(commits, [["bad", false]]);
  assert.equal(line(), "retained");
});

test("older grid snapshots without wrap flags keep hard line boundaries", async t => {
  const { frame, line, flush, fit } = harness(t);
  fit(12, 4);
  frame(JSON.stringify({
    cols: 4, rows: 4, scrollback: [],
    grid: ["abcd", "ef", "", ""].map(text => Array.from(text, char => ({ char }))),
    cursor: { row: 2, col: 0 },
  }), 4, "old");
  await flush();
  assert.equal(line(), "abcd");
  assert.equal(line(1), "ef");
});

test("an empty replay clears the old screen and restores input", async t => {
  const { window, terminal, frame, begin, line, sent, flush, commits } = harness(t);
  window.setInputEpoch("current");
  frame("old");
  begin("empty");
  frame("", 8);
  await flush();
  assert.equal(line(), "");
  assert.deepEqual(commits, [["empty", true]]);
  terminal.input("ready");
  assert.deepEqual(sent, [["current", "ready"]]);
});
