// Run via the upstream checkout's tsx. No access to the user's daemon or real provider CLIs.
import { pathToFileURL } from "node:url";
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
const upstream = process.cwd();
const { startDemoHost } = await import(pathToFileURL(path.join(upstream, "assets/store-screenshots/demo/demo-host.mts")).href);
const base = mkdtempSync(path.join(tmpdir(), "paseo-native-test-"));
const cwd = path.join(base, "PaseoNative");
mkdirSync(cwd);
const git = (...args:string[]) => execFileSync("git", ["-c","user.name=Test","-c","user.email=test@example.invalid", ...args],{cwd});
git("init","-q","-b","main");
writeFileSync(path.join(cwd, "README.md"), "# Paseo Native\n");
git("add",".");git("commit","-qm","Initial revision");
writeFileSync(path.join(cwd, "README.md"), "# Paseo Native\n\nAndroid · Kotlin · Compose\n");
const scenes = process.env.PN_DEMO === "1" ? await import("./demo-scenes.mts") : undefined;
await scenes?.enableDemoEvents();
const host = await startDemoHost({home:path.join(base,"home"),port:Number(process.env.PN_PORT || 7864),appVersion:"0.22.4",providers:["codex","claude"],plugins:{}});
const project = await host.addProject(cwd);
const workspace = await host.checkout(project,"Paseo Native");
const messages = [
  ["适配横屏导航","大屏幕上，文件和会话可以并排放在同一个页面。"],
  ["改善长会话的滚动定位","使用稳定的消息 ID 保存阅读位置。"],
  ["检查深色模式","请确认是否运行单元测试。"],
  ["优化 Android 玻璃材质","我把聊天区和悬浮控件分开绘制了。现在滚动长消息时，标题和操作按钮会保持清晰。\n\n## 这次改了什么\n\n- **顶栏** 在前 40 dp 内收拢成一座玻璃岛。\n- **输入框** 会跟着键盘升起，保留草稿。\n- **回到底部** 按钮在翻阅历史时出现。\n\n下面是滚动进度的计算方式。\n\n```kotlin\nval progress = (offset / distance)\n    .coerceIn(0f, 1f)\n```\n\n## 接下来怎么验证\n\n试试连续收起和展开输入法，然后切换深浅色。注意最后一条消息和按钮之间的距离。\n\n| 组件 | 状态 |\n| --- | --- |\n| 顶栏 | 跟随滚动 |\n| 输入框 | 支持多行 |\n| 侧栏 | 记住选择 |\n\n所有调整都保留了原有的点击区域。"]
];
for (const [i,[title,text]] of messages.entries()) {
  const steps:any[] = [{kind:"say",text}];
  if(i===2) steps.push({kind:"ask",name:"Bash",title:"Run unit tests",detail:{type:"shell",command:"./gradlew test"}});
  await host.agent({workspace,provider:i%2?"codex":"claude",title,script:{prompt:i===3?"帮我把 Android 聊天页的玻璃效果再优化一下。":title,steps,keepRunning:i===2}});
}
await scenes?.stageDemo(host,base,workspace);
if(process.env.PN_RICH === "1") await (await import("./rich-scenes.mts")).stageRich(host, workspace);
// Optional local notification smoke test. Type a command on the demo host's stdin.
if (process.env.PN_ALERTS === "1") {
  const { createInterface } = await import("node:readline");
  let count = 0;
  createInterface({ input: process.stdin }).on("line", async (line) => {
    const command = line.trim();
    if (!["finish", "approval", "monitor"].includes(command)) return;
    const approval = command === "approval";
    const title = approval ? "验证构建结果" : command === "monitor" ? "同步项目进度" : "完成界面检查";
    await host.agent({
      workspace, provider: "codex", title,
      script: {
        prompt: title + " " + (++count),
        steps: [
          { kind: "wait", ms: command === "monitor" ? 45000 : 1200 },
          ...(approval
            ? [{kind: "ask", name: "Bash", title: "运行单元测试", detail: { type: "shell", command: "./gradlew test" }}]
            : [{kind: "say", text: "检查完成，所有用例均已通过。"}])
        ] as any[],
      },
    });
  });
}
console.log("Fixture ready",cwd);
setInterval(()=>{},60000);
