import {useEffect,useRef,useState} from 'react';
import {Capacitor} from '@capacitor/core';
import {App} from '@capacitor/app';
import {Browser} from '@capacitor/browser';
const API='https://neo-api.artionchain.com/api/popports/link';
const WEB='https://veripoca.com';
const RETURN=WEB+'/legit/connect/return';
const HEX=/^[a-f0-9]{64}$/;
const random=()=>Array.from(crypto.getRandomValues(new Uint8Array(32)),x=>x.toString(16).padStart(2,'0')).join('');
const digest=async(v:string)=>Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(v))),x=>x.toString(16).padStart(2,'0')).join('');
type Pending={intent:string;nonce:string;token:string;expires:number;authorizing:boolean};
export function usePopportsLink(authToken:string|null){
 const pending=useRef<Pending|null>(null),epoch=useRef(0),ready=useRef<Promise<unknown>|null>(null);
 const [busy,setBusy]=useState(false),[error,setError]=useState<string|null>(null);
 const inFlight=useRef(false),attempt=useRef(0);
 async function api(action:string,body:unknown,token:string){
  const controller=new AbortController(),timer=window.setTimeout(()=>controller.abort(),12000);
  try{
   const response=await fetch(API+'/'+action,{method:'POST',headers:{'Content-Type':'application/json',Authorization:`Bearer ${token}`},body:JSON.stringify(body),signal:controller.signal,redirect:'error'});
   const result=await response.json().catch(()=>null);
   if(!response.ok||!result?.success)throw new Error(response.status===401?'다시 로그인한 뒤 판매하기를 눌러 주세요.':response.status===404?'베리포카 연결 서버를 준비하고 있습니다. 잠시 후 다시 시도해 주세요.':'베리포카 연결에 실패했습니다. 판매하기를 다시 눌러 주세요.');
   return result.data;
  }finally{window.clearTimeout(timer);}
 }
 function cancel(){attempt.current++;pending.current=null;inFlight.current=false;setBusy(false);}
 useEffect(()=>{
  const generation=++epoch.current;pending.current=null;inFlight.current=false;setBusy(false);
  const listener=App.addListener('appUrlOpen',async({url})=>{
   let u:URL;try{u=new URL(url);}catch{return;}
   if(u.protocol!=='com.arteon.geocam:'||u.hostname!=='popports-link'||u.pathname!=='/authorize'||u.username||u.password||u.port||u.hash)return;
   if([...u.searchParams.keys()].length!==3)return;
   const intent=u.searchParams.get('intent_id'),request=u.searchParams.get('request_id'),state=u.searchParams.get('state');
   const current=pending.current;
   if(!current||current.authorizing||current.intent!==intent||current.token!==authToken||current.expires<=Date.now()/1000||!HEX.test(request||'')||!HEX.test(state||''))return;
   current.authorizing=true;
   try{
    const result=await api('authorize',{intent_id:intent,request_id:request,state,app_nonce:current.nonce,client_id:'popports-web',redirect_uri:RETURN},current.token);
    if(pending.current!==current||epoch.current!==generation)return;
    if(!HEX.test(result?.code))throw new Error('연결 응답을 확인하지 못했습니다. 다시 시도해 주세요.');
    pending.current=null;inFlight.current=false;
    const target=RETURN+'#'+new URLSearchParams({intent_id:intent!,request_id:request!,state:state!,code:result.code});
    await Browser.open({url:target});setBusy(false);
   }catch(e){if(epoch.current===generation&&pending.current===current){pending.current=null;inFlight.current=false;setBusy(false);setError(e instanceof Error?e.message:'연결을 다시 시작해 주세요.');}}
  });
  const closeListener=Browser.addListener('browserFinished',()=>{
   if(pending.current && !pending.current.authorizing)cancel();
  });
  ready.current=listener;
  const timer=window.setInterval(()=>{if(pending.current&&pending.current.expires<=Date.now()/1000){pending.current=null;inFlight.current=false;setBusy(false);setError('연결 시간이 지났습니다. 판매하기를 다시 눌러 주세요.');}},1000);
  return()=>{epoch.current++;pending.current=null;inFlight.current=false;window.clearInterval(timer);void listener.then(h=>h.remove()).catch(()=>{});void closeListener.then(h=>h.remove()).catch(()=>{});};
 },[authToken]);
 async function start(assetId:string){
  if(inFlight.current)return;
  if(!authToken){setError('로그인 후 이용해 주세요.');return;}
  if(!Capacitor.isNativePlatform()||Capacitor.getPlatform()!=='android'){setError('현재 자동 연결은 안드로이드 베리캠에서 이용할 수 있습니다.');return;}
  if(!assetId){setError('카드 등록 정보를 다시 불러와 주세요.');return;}
  inFlight.current=true;setBusy(true);setError(null);const generation=epoch.current,operation=++attempt.current;
  try{
   await ready.current;
   const nonce=random();
   const result=await api('intents',{app_nonce_hash:await digest(nonce),asset_id:assetId,redirect_uri:RETURN,preauthorize:true},authToken);
   if(epoch.current!==generation||operation!==attempt.current)return;
   if(!HEX.test(result?.intent_id)||!Number.isSafeInteger(result?.expires_at)||result.expires_at<=Date.now()/1000)throw new Error('연결 응답을 확인하지 못했습니다.');
   pending.current={intent:result.intent_id,nonce,token:authToken,expires:result.expires_at,authorizing:false};
   await Browser.open({url:WEB+'/legit/connect#'+new URLSearchParams({intent_id:result.intent_id,app_nonce:nonce})});
  }catch(e){if(epoch.current===generation&&operation===attempt.current){pending.current=null;inFlight.current=false;setBusy(false);setError(e instanceof Error?e.message:'베리포카 연결을 다시 시도해 주세요.');}}
 }
 return {start,busy,error,cancel};
}
