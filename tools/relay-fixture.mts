// Loopback-only interoperability fixture using the official responder, not a live account.
import { pathToFileURL } from "node:url";
import { createRequire } from "node:module";
import { randomBytes, verify, createPublicKey } from "node:crypto";
import path from "node:path";
import { writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
const fromSource=(name:string)=>import(pathToFileURL(path.resolve("packages/relay/src",name+".ts")).href);
const {WebSocketServer}=createRequire(path.resolve("package.json"))("ws");
const { openDaemonSecureChannel }=await fromSource("secure-channel");
const { exportPublicKey, generateKeyPair }=await fromSource("crypto");
const daemonKeyPair=generateKeyPair();
const key=exportPublicKey(daemonKeyPair.publicKey);
const port = Number(process.env.PN_RELAY_PORT || 7865);
const offer={v:3,serverId:"fixture",daemonPublicKeyB64:key,minimumSecurityMode:"protected",
  relay:{endpoint:"127.0.0.1:"+port,useTls:false,routeId:"rt-"+"a".repeat(52)}};
const server=new WebSocketServer({host:"127.0.0.1",port});
server.on("listening",()=>writeFileSync(path.join(tmpdir(),"pn-relay-offer"+(process.env.PN_RELAY_PORT ? "-"+port : "")),"https://app.paseo.sh/#offer="+Buffer.from(JSON.stringify(offer)).toString("base64url")));
server.on("connection",async (socket,req)=>{
  if(!req.url.includes("serverId="+offer.relay.routeId))return socket.close();
  const transport:any={
    send:(d:any)=>socket.send(d),
    close:(code:number,reason:string)=>socket.close(code,reason)
  };
  socket.on("message",(d:any,b:boolean)=>transport.onmessage?.({data:b?Uint8Array.from(d).buffer:d.toString(),isBinary:b}));
  socket.on("close",(code:number)=>transport.onclose?.(code,""));
  const nonce=randomBytes(16).toString("base64");
  let device;
  let proved=false;
  const channel=await openDaemonSecureChannel(transport,{daemonKeyPair,minimumMode:"protected",events:{
    onmessage:(data:string)=>{
      const j=JSON.parse(data);
      if(j.type==="hello"){
        device=j.device.publicKeyB64;
        channel.send(JSON.stringify({type:"hello.challenge",daemonPublicKeyB64:key,nonce,serverId:"fixture"}));
      } else if(j.type==="hello.proof"){
        const pub=createPublicKey({key:{kty:"OKP",crv:"Ed25519",x:Buffer.from(device,"base64").toString("base64url")},format:"jwk"});
        proved=verify(null,Buffer.from(["paseo-device-auth/1","fixture",key,nonce].join("\0")),pub,Buffer.from(j.signatureB64,"base64"));
        if(!proved)return socket.close();
        channel.send(JSON.stringify({type:"session",message:{type:"status",payload:{status:"server_info",serverId:"fixture"}}}));
      } else if(proved){
        channel.send(JSON.stringify({type:"session",message:{type:"echo.response",payload:j.message}}));
      }
    }
  }});
});
