const { test } = require("node:test");
const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const { runInNewContext } = require("node:vm");
const { Terminal } = require("../../main/assets/xterm.js");

test("offline input is dropped and a reconnect snapshot replaces queued output", async () => {
  const sent = [];
  const window = {};
  let terminal;
  // Use the bundled parser and write queue. The test has no browser layout or WebView.
  runInNewContext(readFileSync(require.resolve("../../main/assets/screen.js"), "utf8"), {
    Terminal: class extends Terminal {
      open() { terminal = this; }
      blur() {}
    },
    FitAddon: { FitAddon: class { activate() {} dispose() {} } },
    ResizeObserver: class { observe() {} },
    document: { getElementById() {} },
    Session: { send: (epoch, text) => sent.push([epoch, text]) },
    window, atob, Uint8Array,
  });
  const flush = () => new Promise(done => terminal.write("", done));
  const line = () => terminal.buffer.active.getLine(0).translateToString(true);
  const frame = (text, restore) => window.frame(Buffer.from(text).toString("base64"), restore);
  try {
    window.setInputEpoch("one");
    frame("retained", true);
    await flush();
    terminal.input("a");
    window.setInputEpoch("");
    terminal.input("offline");
    assert.equal(line(), "retained");
    assert.deepEqual(sent, [["one", "a"]]);

    frame(" stale bytes", false);
    frame("retained", true);
    window.setInputEpoch("two");
    terminal.input("during restore");
    frame(" tail", false);
    await flush();
    terminal.input("b");
    assert.equal(line(), "retained tail");
    assert.deepEqual(sent, [["one", "a"], ["two", "b"]]);
  } finally {
    terminal.dispose();
  }
});
