// Optional PN_RICH=1 fixtures. All source files are generated in the disposable demo workspace.
import { execFileSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
import path from "node:path";

function pdf() {
  const body = "0.98 0.97 0.94 rg 0 0 500 640 re f\n0.84 0.34 0.18 rg 30 485 64 8 re f\n0.13 0.12 0.11 rg BT /A 24 Tf 30 515 Td (Paseo Native) Tj /A 12 Tf 0 -68 Td (Rich media test document) Tj ET\n";
  const objs = [
    "<< /Type /Catalog /Pages 2 0 R >>",
    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 500 640] /Contents 4 0 R /Resources << /Font << /A 5 0 R >> >> >>",
    "<< /Length " + body.length + " >>\nstream\n" + body + "endstream",
    "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
  ];
  let out = "%PDF-1.4\n";
  const positions = ["0000000000 65535 f "];
  for (const [i, o] of objs.entries()) {
    positions.push(String(out.length).padStart(10,"0")+" 00000 n ");
    out += i+1 + " 0 obj\n" + o + "\nendobj\n";
  }
  const x = out.length;
  out += "xref\n0 6\n"+positions.join("\n")+"\ntrailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n"+x+"\n%%EOF\n";
  return out;
}

export async function stageRich(host: any, workspace: { cwd: string }) {
  const cwd = workspace.cwd;
  const file = (name: string) => path.join(cwd, name);
  const media = (...args: string[]) =>
    execFileSync("ffmpeg", ["-v", "error", "-threads", "1", "-f", "lavfi", "-i", ...args], {cwd});
  media("testsrc2=size=640x360:rate=24","-frames:v","1","sample image.png");
  media("testsrc2=size=640x360:rate=24","-t","5","-c:v","libx264","-preset","ultrafast","-threads","1","-movflags","+faststart","demo.mp4");
  media("sine=frequency=262:sample_rate=44100","-af","volume=0.1","-t","4","-c:a","aac","intro.m4a");
  writeFileSync(file("report.pdf"), pdf());
  writeFileSync(file("Motion.kt"), [
    "package demo.motion", "", "import kotlin.math.sqrt", "", "// 位移经限制后驱动圆角与阴影", 
    "fun lift(y: Float): Float {", "    val p = (y / 40f).coerceIn(0f, 1f)", "    return sqrt(p)", "}", ""
  ].join("\n"));
  const source = pathToFileURL(file("Motion.kt")).href;
  const photo = pathToFileURL(file("sample image.png")).href;
  const scenes = [
    ["长消息与未闭合代码", "pn-lines", [
      ...Array.from({length:55},(_,i)=>"### 第 "+(i+1)+" 段\n\n滚动上方的长文本。保留 **粗体**、~~删除线~~、`inline` 与 [源文件](./Motion.kt#L6)。"),
      "```kotlin\nval clipped = offset.coerceIn(0f, 40f)"
    ]],
    ["流程图与静态内容", "pn-chart", [
      "### 消息从哪里来？",
      "```mermaid\nflowchart LR\n  A[Host] --> B[Daemon]\n  B --> C[Android]\n  C --> D[Cache]\n```",
      "```html\n<section><h3>本地预览</h3><p>仅保留 <b>静态文档</b>。</p><script>document.write('SHOULD_NOT_RUN')</script></section>\n```"
    ]],
    ["本地图片与媒体", "预览工作区里的几份附件。", [
      "### 预览附件",
      "![测试图]("+photo+")",
      "[视频](./demo.mp4)", "[音频](./intro.m4a)", "[文档](./report.pdf)"
    ]],
    ["公式与计算", "解释一下高斯积分。", [
      "### 高斯积分",
      "记 $I$ 为下式的值，将 $I^2$ 改写为极坐标下的二重积分。",
      "$$\nI = \\int_{-\\infty}^{\\infty} e^{-x^2} \\, dx\n$$",
      "$$\nI^2 = 2\\pi \\int_0^{\\infty} r e^{-r^2} \\,dr = \\pi\n$$",
      "原积分为正，因此 $I=\\sqrt{\\pi}$。"
    ]],
    ["代码与文件定位", "看看动效曲线的实现。", [
      "### 顶栏收拢",
      "前 **40 dp** 内，位移经过 `sqrt` 平滑处理。",
      "```kotlin\nfun lift(y: Float): Float {\n    val p = (y / 40f).coerceIn(0f, 1f)\n    return sqrt(p)\n}\n```",
      "```diff\n-    return p\n+    return sqrt(p)\n```",
      "查看 [Motion.kt 第 6–9 行]("+source+"#L6-L9) 或 [项目文档](./README.md)。"
    ]],
    ["对比交互方案", "整理一下不同状态的操作。", [
      "## 会话状态",
      "对话按 **工作区** 保存。断开后，仍能阅读已缓存的记录。",
      "| 状态 | 浏览历史 | 操作 |\n| :--- | :---: | ---: |\n| 在线 | 全部记录 | **发送** |\n| 重连中 | 已缓存 | 保存草稿 |\n| 离线 | 已缓存 | [查看文档](./README.md) |",
      "> 当前的阅读位置会跟着会话一起保存。",
      "- [x] 支持按行定位\n- [ ] 补充边界用例"
    ]]
  ] as const;
  for(const [title,prompt,parts] of scenes) {
    await host.agent({workspace, provider:"codex", title,
      script: { prompt, steps:[{kind:"say",text:parts.join("\n\n")}], stepDelayMs:45 }
    });
    await new Promise(resolve => setTimeout(resolve, 195));
  }
}

