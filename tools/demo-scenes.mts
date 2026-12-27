// Optional test scenes. Only the local scripted provider is extended. Everything
// after its AgentStreamEvent is handled by the unmodified upstream daemon.
import { pathToFileURL } from "node:url";
import { mkdirSync, writeFileSync } from "node:fs";
import { execFileSync } from "node:child_process";
import path from "node:path";

const child = "offline_sessions";
const scriptPath = "assets/store-screenshots/demo/scripted-agents.mts";

let demoId = "";

export async function enableDemoEvents() {
  // Only this process uses scripted quotas. Exercise interleaved per-account
  // and host-wide requests without contacting any real plugin or account.
  const { UsageSession } = await import(pathToFileURL(path.resolve("packages/server/src/server/session/usage/usage-session.ts")).href);
  UsageSession.prototype.handleListReports = async function (msg:any) {
    const requestId = msg.requestId;
    const emit = (type:string, payload:object) => this.options.emit({type:"usage.list_reports."+type,payload:{requestId,...payload}});
    const entry = (sourceId:string, label:string, account:string, used:number) => ({
      id:sourceId+"-"+account,sourceId,sourceLabel:label,account:{label:account},
      providerInstances:[{id:sourceId,label}],fetchedAt:new Date().toISOString(),
      report:{status:"available",planLabel:"Pro",windows:[
        {id:"week",label:"Weekly",usedPct:used,resetsAt:new Date(Date.now()+178500000).toISOString()},
        {id:"5h",label:"5h",remainingPct:85,resetsAt:new Date(Date.now()+7500000).toISOString()}
      ],balances:[{id:"remaining",label:"Credits",remaining:21.5,unit:"credits"}]}
    });
    if(msg.forceRefresh) await new Promise(resolve=>setTimeout(resolve,450));
    if(msg.agentId === demoId) {
      emit("update",{report:entry("codex","OpenAI","Demo",40)});
      emit("update",{report:entry("codex","OpenAI","Demo",msg.forceRefresh?38:37)});
    } else if(!msg.agentId) {
      emit("update",{report:entry("codex","OpenAI","Work",61)});
      emit("update",{report:entry("claude","Claude","Personal",24)});
    }
    emit("response",{error:null});
  };
  const { ScriptedAgentClient } = await import(pathToFileURL(path.resolve(scriptPath)).href);
  const create = ScriptedAgentClient.prototype.createSession;
  ScriptedAgentClient.prototype.createSession = async function (...args: any[]) {
    const session = await create.apply(this, args);
    const step = session.playStep.bind(session);
    const emit = session.emit.bind(session);
    session.emit = (event: any) => {
      if (event.type === "turn_completed" && event.usage) {
        event.usage.contextWindowUsedTokens = 160000;
        event.usage.contextWindowMaxTokens = 200000;
      }
      emit(event);
    };
    session.playStep = (value: any) => {
      if (value.kind !== "demo-child") return step(value);
      emit({ type: "provider_subagent", provider: session.provider, event: value.event });
    };
    return session;
  };
}

export async function stageDemo(host: any, base: string, workspace: any) {
  const second = path.join(base, "Playground");
  mkdirSync(second);
  const git = (...args: string[]) => execFileSync("git", ["-c","user.name=Test","-c","user.email=test@example.invalid", ...args], {cwd:second});
  git("init","-q","-b","main");
  writeFileSync(path.join(second,"README.md"), "# Playground\n");
  git("add",".");
  git("commit","-qm","Initial");
  const alt = await host.checkout(await host.addProject(second), "Playground");
  await host.agent({
    workspace: alt, title: "复查图片上传流程", provider: "claude",
    script: {prompt:"测试上传与预览。",keepRunning:true,stepDelayMs:90,steps:[
      {kind:"tool",name:"read",detail:{type:"read",filePath:"Composer.kt"}},
      {kind:"running-tool",name:"shell",detail:{type:"shell",command:"./gradlew :app:testDebugUnitTest"}}
    ]}
  });
  const id = child;
  const descriptor = { id, type:"upsert", title:child, description:"实现离线缓存和增量同步", status:"running" };
  const sub = (item:any) => ({kind:"demo-child",event:{type:"timeline",id,item}});
  const tool = (index:number,name:string,detail:object,status="completed") =>
    ({type:"tool_call",name,callId:"step-"+index,status,error:null,detail});
  const files = ["PaseoModel.kt", "Timeline.kt", "Storage.kt"];
  const steps = [
    {kind:"tool",name:"read",detail:{type:"read",filePath:files[0]}},
    {kind:"tool",name:"shell",detail:{type:"shell",command:"git status -sb",exitCode:0,output:"## main"}},
    {kind:"tool",name:"read",detail:{type:"read",filePath:files[1]}},
    {kind:"tool",name:"edit",detail:{type:"edit",filePath:"app/build.gradle.kts",oldString:"versionCode = 2",newString:"versionCode = 3"}},
    {kind:"say",text:"我检查了会话列表和时间线的更新逻辑。阅读位置可以用消息 ID 和偏移量保存。"},
    {kind:"tool",name:"spawn_agent",detail:{type:"sub_agent",subAgentType:"worker",description:descriptor.description,childSessionId:id,log:"",actions:[]}},
    {kind:"demo-child",event:descriptor},
    sub({type:"user_message",text:"离线时保留已读消息和草稿，联网后继续同步。"}),
    ...files.map((filePath,i)=>sub(tool(i,"read",{type:"read",filePath}))),
    sub(tool(4,"shell",{type:"shell",command:"git status -sb",exitCode:0,output:"## main"})),
    sub({type:"assistant_message",text:"我把会话缓存按主机和工作区隔离。接下来要验证重连时的消息去重。"}),
    sub(tool(5,"shell",{type:"shell",command:"./gradlew :app:testDebugUnitTest"},"running")),
    {kind:"say",text:"离线会话已交给子代理。你可以继续在这里发消息，或者点下方的运行状态查看它的进度。"}
  ];
  // The parent turn finishes. The child should remain visible independently.
  const primary = await host.agent({
    workspace, title:"离线会话与重连", provider:"codex",
    script:{prompt:"把离线缓存交给子代理，主会话继续用。",steps,stepDelayMs:150}
  });
  demoId = primary.id;
  if(!demoId) throw new Error("No fixture agent id");
  // A deterministic live update for an already-open parent, triggered by the test.
  await host.agent({
    workspace, title:"子代理事件测试", provider:"codex",
    script:{prompt:"pn-demo-start",stepDelayMs:80,steps:[
      {kind:"demo-child",event:{...descriptor,id:"event_probe"}},
      {kind:"say",text:"事件测试准备就绪。"}
    ]}
  });
  // Scripted sessions share this host's provider queue, so this prompt is also
  // understood by the parent which owns event_probe. The extra agent is disposable.
  await host.agent({
    workspace:alt, title:"订阅与历史同步",provider:"codex",
    script:{prompt:"pn-demo-update",stepDelayMs:90,steps:[
      {kind:"demo-child",event:{type:"timeline",id:"event_probe",item:{type:"assistant_message",text:"Live update"}}},
      {kind:"demo-child",event:{type:"upsert",id:"event_probe",title:"event_probe",description:"自动化验证",status:"completed"}},
      {kind:"say",text:"已完成。"}
    ]}
  });
}
