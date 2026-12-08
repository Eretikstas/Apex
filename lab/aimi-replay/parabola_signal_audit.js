#!/usr/bin/env node
"use strict";
// Lab-only synthetic signal diagnostics. No pump, patient data or dosing integration.
// Usage: node parabola_signal_audit.js --self-test
//        node parabola_signal_audit.js synthetic_fixture.json
// Fixture: {"provenance":"instrumented-synthetic-ukf","samples":[{"minute":0,"raw":7,"smoothed":7},...]}
// Both glucose channels are in mmol/L, one minute apart, chronological.
// The supplied smoothed history must be causal at each analysis time; no future leakage.
// The independent fit uses the strict min-span and 47-minute upper window of the existing replay.
// A single finalized smoothed series is appropriate only for signal screening, not live RTS equivalence.
function fit(rows,field,minSpan){
  let best=null;
  const last=rows.at(-1);
  if(!last)return null;
  const pts=[];
  for(let i=rows.length-1;i>=0;i--){
    const r=rows[i], age=last.minute-r.minute;
    if(age>47 || (pts.length && rows[i+1].minute-r.minute>11))break;
    if(!Number.isFinite(r[field]))return null;
    pts.push([ -age/5, r[field] ]);
    if(pts.length<4||age<=minSpan)continue;
    const m=Array.from({length:3},()=>[0,0,0,0]);
    for(const [x,y] of pts){const v=[1,x,x*x];for(let j=0;j<3;j++){for(let k=0;k<3;k++)m[j][k]+=v[j]*v[k];m[j][3]+=v[j]*y;}}
    let ok=true;
    for(let j=0;j<3;j++){let p=j;for(let k=j+1;k<3;k++)if(Math.abs(m[k][j])>Math.abs(m[p][j]))p=k;[m[j],m[p]]=[m[p],m[j]];if(Math.abs(m[j][j])<1e-12){ok=false;break;}const d=m[j][j];for(let k=j;k<4;k++)m[j][k]/=d;for(let z=0;z<3;z++)if(z!==j){const f=m[z][j];for(let k=j;k<4;k++)m[z][k]-=f*m[j][k];}}
    if(!ok)continue;
    const [c,b,a]=m.map(x=>x[3]),mean=pts.reduce((s,p)=>s+p[1],0)/pts.length,ss=pts.reduce((s,p)=>s+(p[1]-mean)**2,0),err=pts.reduce((s,[x,y])=>s+(y-c-b*x-a*x*x)**2,0);
    const r2=ss>1e-12?1-err/ss:0;
    if(!best||r2>=best.r2)best={span:age,r2,acceleration:2*a,deltaNext:a+b};
  }
  return best;
}
function audit(input){
  if(!["synthetic-proxy","instrumented-synthetic-ukf"].includes(input.provenance))throw Error("Only synthetic fixtures with explicit provenance are supported");
  const rows=input.samples;
  if(!Array.isArray(rows)||rows.length<60)throw Error("Need at least 60 synthetic samples");
  for(let i=0;i<rows.length;i++){const r=rows[i];if(!Number.isFinite(r.minute)||!Number.isFinite(r.raw)||!Number.isFinite(r.smoothed)|| (i&&r.minute-rows[i-1].minute!==1))throw Error("Need finite, continuous one-minute paired samples");}
  const changed=rows.filter(r=>Math.abs(r.raw-r.smoothed)>1e-8).length;
  const fallback=changed===0;
  const variants=[];
  for(const [field,min] of [["raw",7],["smoothed",7],["smoothed",5]]){
    let fits=0,usable=0,sum=0,acc=0,flips=0,prev=0;
    for(let i=47;i<rows.length;i++){const f=fit(rows.slice(Math.max(0,i-47),i+1),field,min);if(!f)continue;fits++;sum+=f.span;if(f.r2>=0.9){usable++;acc+=Math.abs(f.acceleration);const sign=Math.sign(f.acceleration);if(prev&&sign&&sign!==prev)flips++;if(sign)prev=sign;}}
    variants.push({variant:(field==="raw"?"OFF":"ON")+"+"+min,status:field==="smoothed"?(fallback?"FALLBACK_NOT_TESTED":input.provenance==="synthetic-proxy"?"PROXY_ONLY":"INSTRUMENTED_INPUT_ONLY"):"RAW_REFERENCE",fits,qualifiedR2:usable,meanSpanMin:fits?+(sum/fits).toFixed(2):null,meanAbsAcceleration:usable?+(acc/usable).toFixed(5):null,accelerationSignChanges:flips});
  }
  return {provenance:input.provenance,minutes:rows.length,changedPoints:changed,fallback,variants,limitations:"Signal-only audit. No insulin, ISF, TIR/TBR or clinical predictions. UKF provenance is supplied by fixture producer, not authenticated here. Fits are an independent approximation, not APK equivalence."};
}
function fixture(kind,seed=1,identity=false){
  let state=seed>>>0;
  const random=()=>{state=(1664525*state+1013904223)>>>0;return state/4294967296;};
  const samples=[];
  for(let t=0;t<240;t++){
    const truth=kind==="flat"?7:kind==="rise"?6+Math.max(0,t-60)*0.025:7+1.5*Math.sin(t/35);
    const raw=truth+(random()-.5)*.8;
    const previous=samples.slice(-4).map(x=>x.raw);
    const smoothed=identity?raw:([raw,...previous].reduce((a,b)=>a+b,0)/(previous.length+1));
    samples.push({minute:t,raw,smoothed});
  }
  return {provenance:"synthetic-proxy",samples};
}
function selfTest(){
  const assert=(cond,message)=>{if(!cond)throw Error(message);};
  const a=audit(fixture("flat",1,true));assert(a.fallback&&a.variants.slice(1).every(v=>v.status==="FALLBACK_NOT_TESTED"),"identity fallback must not be accepted");
  const b=audit(fixture("turn",2));assert(!b.fallback&&b.variants.slice(1).every(v=>v.status==="PROXY_ONLY"),"proxy classification");
  const p=Array.from({length:48},(_,i)=>({minute:i,raw:6+0.01*((i-47)/5)**2+0.2*((i-47)/5)}));
  const f=fit(p,"raw",7);assert(f&&Math.abs(f.acceleration-.02)<1e-8&&Math.abs(f.deltaNext-.21)<1e-8,"known quadratic");
  assert(fit(p.slice(-6),"raw",7)===null,"minimum span");
  const gap=fixture("flat");gap.samples[20].minute+=.5;let rejected=false;try{audit(gap);}catch(e){rejected=true;}assert(rejected,"bad timestamps rejected");
  return {tests:"5/5 PASS",identity:a,examples:["flat","rise","turn"].map(k=>({scenario:k,...audit(fixture(k,42))}))};
}
if(require.main===module){
 const arg=process.argv[2];
 if(!arg||arg==="--self-test")console.log(JSON.stringify(selfTest(),null,2));
 else console.log(JSON.stringify(audit(JSON.parse(require("fs").readFileSync(arg,"utf8"))),null,2));
}
module.exports={fit,audit,fixture,selfTest};
