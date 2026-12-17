// Noad — web app (PWA) served at /gps. Shows tags, recorded trips and phones recording right now.
import { GPS_ICON_192, GPS_ICON_512 } from "./gps_icons.js";

const b64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
const CSP = "default-src 'none'; script-src 'self' 'unsafe-inline' https://cdnjs.cloudflare.com; style-src 'self' 'unsafe-inline' https://cdnjs.cloudflare.com; img-src 'self' data: blob: https://*.tile.openstreetmap.org https://cdnjs.cloudflare.com; connect-src 'self'; manifest-src 'self'; worker-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

const MANIFEST = JSON.stringify({
  name: "Noad", short_name: "Noad", start_url: "/gps", scope: "/gps", display: "standalone",
  background_color: "#08120f", theme_color: "#08120f", lang: "th",
  icons: [{ src: "/gps/icon-192.png", sizes: "192x192", type: "image/png" }, { src: "/gps/icon-512.png", sizes: "512x512", type: "image/png", purpose: "any maskable" }],
});
const SW = `self.addEventListener("install",e=>self.skipWaiting());
self.addEventListener("activate",e=>e.waitUntil(clients.claim()));
self.addEventListener("fetch",e=>{const u=new URL(e.request.url);if(e.request.method!=="GET"||u.origin!==location.origin||u.pathname.startsWith("/api/"))return;
e.respondWith(fetch(e.request).then(r=>{if(r.ok&&u.pathname.startsWith("/gps")){const c=r.clone();caches.open("gps1").then(k=>k.put(e.request,c))}return r}).catch(()=>caches.match(e.request)))});`;

export function gpsAsset(path) {
  const h = { "x-content-type-options": "nosniff", "referrer-policy": "no-referrer" };
  if (path === "/gps" || path === "/gps/") return new Response(PAGE, { headers: { ...h, "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "content-security-policy": CSP } });
  if (path === "/gps/manifest.webmanifest") return new Response(MANIFEST, { headers: { ...h, "content-type": "application/manifest+json", "cache-control": "public, max-age=3600" } });
  if (path === "/gps/sw.js") return new Response(SW, { headers: { ...h, "content-type": "text/javascript", "cache-control": "no-cache" } });
  if (path === "/gps/icon-192.png") return new Response(b64(GPS_ICON_192), { headers: { ...h, "content-type": "image/png", "cache-control": "public, max-age=86400" } });
  if (path === "/gps/icon-512.png") return new Response(b64(GPS_ICON_512), { headers: { ...h, "content-type": "image/png", "cache-control": "public, max-age=86400" } });
  return null;
}

const PAGE = `<!doctype html>
<html lang="th"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#08120f"><meta name="robots" content="noindex,nofollow">
<title>Noad</title>
<link rel="manifest" href="/gps/manifest.webmanifest"><link rel="icon" href="/gps/icon-192.png"><link rel="apple-touch-icon" href="/gps/icon-192.png">
<link rel="stylesheet" href="https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.css">
<style>
:root{--bg:#08120f;--panel:#10201b;--line:#1f3a31;--fg:#e8f5ef;--mut:#8fb0a2;--ac:#10b981;--bad:#f87171}
*{box-sizing:border-box}html,body{height:100%;margin:0;background:var(--bg);color:var(--fg);font:15px/1.4 system-ui,"Noto Sans Thai",sans-serif}
#app{display:flex;flex-direction:column;height:100%}
header{display:flex;align-items:center;gap:8px;padding:8px 12px;padding-top:max(8px,env(safe-area-inset-top));background:var(--panel);border-bottom:1px solid var(--line)}
header h1{font-size:17px;margin:0;flex:1}
button{font:inherit;color:var(--fg);background:#17302a;border:1px solid var(--line);border-radius:10px;padding:7px 12px;cursor:pointer}
button.p{background:var(--ac);color:#04130d;border-color:var(--ac);font-weight:600}button.d{color:var(--bad)}
button:disabled{opacity:.5}
main{flex:1;display:flex;min-height:0}
#side{width:340px;max-width:42vw;display:flex;flex-direction:column;border-right:1px solid var(--line);background:var(--panel)}
#tabs{display:flex}#tabs button{flex:1;border-radius:0;border:0;border-bottom:2px solid transparent;background:none;padding:10px 4px}
#tabs button.on{border-bottom-color:var(--ac);color:var(--ac);font-weight:600}
#list{flex:1;overflow:auto}
.it{padding:10px 12px;border-bottom:1px solid var(--line);cursor:pointer}.it:hover,.it.on{background:#17302a}
.it b{display:block;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.it small{color:var(--mut)}
.live{display:inline-block;width:8px;height:8px;border-radius:50%;background:#ef4444;margin-right:6px;animation:p 1.2s infinite}@keyframes p{50%{opacity:.25}}
#map{flex:1;min-width:0}
#info{padding:10px 12px;border-top:1px solid var(--line);font-size:13px;color:var(--mut);display:none}
#info .row{display:flex;gap:6px;flex-wrap:wrap;margin-top:8px}
.empty{padding:24px 16px;color:var(--mut);text-align:center}
#login{margin:auto;padding:24px;max-width:420px;text-align:center}
@media(max-width:700px){main{flex-direction:column-reverse}#side{width:100%;max-width:none;height:42%;border-right:0;border-top:1px solid var(--line)}}
</style></head><body><div id="app">
<header><h1>📍 Noad</h1><button id="rf">รีเฟรช</button><button id="out">ออกจากระบบ</button></header>
<div id="login" hidden><h2>ต้องเข้าสู่ระบบจากแอปในโทรศัพท์</h2><p style="color:var(--mut)">เปิดแอป “Noad” แล้วกดปุ่ม <b>เปิดเว็บ</b> เพื่อรับลิงก์เข้าสู่ระบบ (ลิงก์ใช้ได้ 90 วัน และเพิกถอนได้จากแอป)</p></div>
<main id="mn"><div id="side"><div id="tabs"><button data-t="live" class="on">สด</button><button data-t="trips">เส้นทาง</button><button data-t="tags">ปักหมุด</button><button data-t="fences">พื้นที่</button><button data-t="devices">เครื่อง</button></div>
<div id="list"></div><div id="info"></div></div><div id="map"></div></main></div>
<script src="https://cdnjs.cloudflare.com/ajax/libs/leaflet/1.9.4/leaflet.min.js"></script>
<script>
"use strict";
const $=s=>document.querySelector(s);
let TOKEN=null;try{const m=/[#&]t=([A-Za-z0-9]+)/.exec(location.hash);if(m){localStorage.setItem("gpsw",m[1]);history.replaceState(null,"","/gps")}TOKEN=localStorage.getItem("gpsw")}catch(e){}
if("serviceWorker"in navigator)navigator.serviceWorker.register("/gps/sw.js").catch(()=>{});
const COL={red:"#ef4444",orange:"#f97316",yellow:"#eab308",green:"#10b981",teal:"#14b8a6",blue:"#3b82f6",purple:"#a855f7",pink:"#ec4899",gray:"#9ca3af"};
let tab="live",data={live:[],trips:[],tags:[],fences:[],events:[],devices:[]},sel=null,map,layer,timer;
async function api(p,b){const r=await fetch("/api/gps/"+p,{method:"POST",headers:{"content-type":"application/json",authorization:"Bearer "+TOKEN},body:JSON.stringify(b||{})});
 if(r.status===401){try{localStorage.removeItem("gpsw")}catch(e){}TOKEN=null;gate();throw new Error("401")}return r.json()}
function gate(){const ok=!!TOKEN;$("#login").hidden=ok;$("#mn").hidden=!ok;$("#rf").hidden=!ok;$("#out").hidden=!ok}
function el(t,c,x){const e=document.createElement(t);if(c)e.className=c;if(x!=null)e.textContent=x;return e}
const fmtT=t=>new Date(t).toLocaleString("th-TH",{dateStyle:"medium",timeStyle:"short"});
const fmtD=m=>m>=1000?(m/1000).toFixed(2)+" กม.":Math.round(m)+" ม.";
function ago(t,now){const s=Math.max(0,Math.round((now-t)/1000));return s<60?s+" วิ ที่แล้ว":s<3600?Math.round(s/60)+" นาทีที่แล้ว":Math.round(s/3600)+" ชม. ที่แล้ว"}
function initMap(){map=L.map("map").setView([13.75,100.5],6);L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png",{maxZoom:19,attribution:"© OpenStreetMap"}).addTo(map);layer=L.layerGroup().addTo(map)}
function pin(c){return L.divIcon({className:"",html:'<div style="width:18px;height:18px;border-radius:50% 50% 50% 0;transform:rotate(-45deg);background:'+c+';border:2px solid #fff;box-shadow:0 1px 4px #0008"></div>',iconSize:[18,18],iconAnchor:[9,18]})}
function tagMarker(t){const m=L.marker([t.lat,t.lng],{icon:pin(COL[t.color]||COL.green)});const d=el("div");d.append(el("b",null,t.name||"หมุด"),el("br"),el("span",null,fmtT(t.t)));if(t.note){d.append(el("br"),el("span",null,t.note))}d.append(el("br"),el("span",null,t.lat.toFixed(6)+", "+t.lng.toFixed(6)));m.bindPopup(d);return m}
let firstLoad=true;
async function load(){
 const extra=firstLoad||tab==="fences"||tab==="devices";
 try{const [l,tr,tg,ex]=await Promise.all([api("live"),api("trips",{limit:200}),api("tags",{limit:1000}),extra?Promise.all([api("fences"),api("fence/events",{limit:60}),api("devices")]):null]);if(ex){data.fences=ex[0].fences||[];data.events=ex[1].events||[];data.devices=ex[2].devices||[]}firstLoad=false;data.now=l.now;data.live=l.trips||[];data.trips=tr.trips||[];data.tags=tg.tags||[]}catch(e){return}
 render();if(sel&&sel.k==="live")drawLive()}
function render(){
 document.querySelectorAll("#tabs button").forEach(b=>b.classList.toggle("on",b.dataset.t===tab));
 const L_=$("#list");L_.textContent="";
 const rows=tab==="live"?data.live:tab==="trips"?data.trips:tab==="fences"?data.fences:tab==="devices"?data.devices:data.tags;
 if(!rows.length)L_.append(el("div","empty",tab==="live"?"ตอนนี้ไม่มีเครื่องที่กำลังบันทึกเส้นทาง":tab==="trips"?"ยังไม่มีเส้นทาง":tab==="fences"?"ยังไม่มีพื้นที่ — สร้างจากแอปในโทรศัพท์":tab==="devices"?"ยังไม่มีเครื่อง — เปิด “ระบบตามหาเครื่อง” ในแอป Noad":"ยังไม่มีหมุด"));
 for(const r of rows){const d=el("div","it"+(sel&&sel.id===r.id?" on":""));const b=el("b");
  if(tab==="devices"){b.textContent=r.name||"เครื่อง";d.append(b,el("small",null,"เห็นล่าสุด "+ago(r.seen,data.now)+(r.batt!=null?" · 🔋"+r.batt+"%":"")+(r.lat==null?" · ยังไม่มีตำแหน่ง":"")))}
  else if(tab==="fences"){b.textContent=(r.active?"":"⏸ ")+(r.name||"พื้นที่");d.append(b,el("small",null,"รัศมี "+fmtD(r.radius)))}
  else if(tab!=="tags"){if(r.live&&!r.ended)b.append(el("span","live"));b.append(document.createTextNode(r.name||"เส้นทาง"));d.append(b,el("small",null,fmtT(r.started)+" · "+fmtD(r.distance||0)+" · "+(r.points||0)+" จุด"+(tab==="live"&&r.last_t?" · "+ago(r.last_t,data.now)+(r.last_batt!=null?" · 🔋"+r.last_batt+"%":""):"")))}
  else{b.textContent=r.name||"หมุด";d.append(b,el("small",null,fmtT(r.t)))}
  d.onclick=()=>choose(tab==="tags"?"tag":tab==="live"?"live":tab==="fences"?"fence":tab==="devices"?"device":"trip",r);L_.append(d)}
 if(tab==="fences"&&data.events.length){L_.append(el("div","empty","เหตุการณ์ล่าสุด"));for(const e of data.events){const d=el("div","it"),b=el("b",null,(e.kind==="enter"?"➡ เข้า ":"⬅ ออก ")+(e.name||"พื้นที่"));d.append(b,el("small",null,fmtT(e.t)+(e.device?" · "+e.device:"")));if(e.lat!=null)d.onclick=()=>map.setView([e.lat,e.lng],17);L_.append(d)}}}
function info(html,btns){const i=$("#info");i.textContent="";i.style.display="block";i.append(...html);const row=el("div","row");for(const [t,f,c] of btns){const b=el("button",c,t);b.onclick=f;row.append(b)}i.append(row)}
async function choose(k,r){sel={k,id:r.id,r};render();layer.clearLayers();
 if(k==="tag"){tagMarker(r).addTo(layer).openPopup();map.setView([r.lat,r.lng],Math.max(map.getZoom(),16));
  info([el("div",null,(r.name||"หมุด")+" — "+r.lat.toFixed(6)+", "+r.lng.toFixed(6))],[["เปิดแผนที่อื่น",()=>window.open("https://www.openstreetmap.org/?mlat="+r.lat+"&mlon="+r.lng+"#map=17/"+r.lat+"/"+r.lng,"_blank","noopener")],["ลบหมุด",async()=>{if(confirm("ลบหมุดนี้?")){await api("tag/delete",{id:r.id});sel=null;$("#info").style.display="none";load()}},"d"]]);return}
 if(k==="device"){if(r.lat!=null){L.circleMarker([r.lat,r.lng],{radius:9,color:"#fff",fillColor:"#3b82f6",fillOpacity:1}).addTo(layer).bindTooltip(r.name||"เครื่อง");if(r.acc)L.circle([r.lat,r.lng],{radius:r.acc,color:"#3b82f6",weight:1,fillOpacity:.1}).addTo(layer);map.setView([r.lat,r.lng],Math.max(map.getZoom(),16))}
  info([el("div",null,(r.name||"เครื่อง")+" — ตำแหน่ง "+(r.last_t?ago(r.last_t,data.now):"ยังไม่มี")+(r.ring_req?" · รอส่งเสียงเรียก":""))],[["🔔 ส่งเสียงเรียก",async()=>{await api("device/ring",{id:r.id});alert("ส่งคำสั่งแล้ว เครื่องจะดังภายในประมาณ 2 นาที (ต้องเปิดระบบตามหาเครื่องไว้และมีเน็ต)");load()}],...(r.lat!=null?[["เปิดแผนที่อื่น",()=>window.open("https://www.openstreetmap.org/?mlat="+r.lat+"&mlon="+r.lng+"#map=17/"+r.lat+"/"+r.lng,"_blank","noopener")]]:[]),["ลบเครื่อง",async()=>{if(confirm("ลบเครื่องนี้ออกจากรายการ?")){await api("device/delete",{id:r.id});sel=null;layer.clearLayers();$("#info").style.display="none";load()}},"d"]]);return}
 if(k==="fence"){const c=L.circle([r.lat,r.lng],{radius:r.radius,color:COL[r.color]||COL.blue,weight:3,fillOpacity:.15}).addTo(layer);map.fitBounds(c.getBounds(),{padding:[30,30],maxZoom:17});
  info([el("div",null,(r.name||"พื้นที่")+" — รัศมี "+fmtD(r.radius))],[["ลบพื้นที่",async()=>{if(confirm("ลบพื้นที่นี้และประวัติเข้า-ออก?")){await api("fence/delete",{id:r.id});sel=null;layer.clearLayers();$("#info").style.display="none";load()}},"d"]]);return}
 await drawTrip(r.id);
 const btns=[["เปลี่ยนชื่อ",async()=>{const n=prompt("ชื่อเส้นทาง",r.name||"");if(n){await api("trip/rename",{id:r.id,name:n});load()}}],["ดาวน์โหลด GPX",()=>gpx(r)],["ลบ",async()=>{if(confirm("ลบเส้นทางนี้?")){await api("trip/delete",{id:r.id});sel=null;layer.clearLayers();$("#info").style.display="none";load()}},"d"]];
 info([el("div",null,(r.name||"เส้นทาง")+" — "+fmtD(r.distance||0)+" · "+(r.points||0)+" จุด")],btns)}
let pts=[];
async function drawTrip(id){const d=await api("trip",{id});pts=d.points||[];layer.clearLayers();if(!pts.length)return;
 const ll=pts.map(p=>[p.lat,p.lng]);const line=L.polyline(ll,{color:"#10b981",weight:5,opacity:.9}).addTo(layer);
 L.circleMarker(ll[0],{radius:7,color:"#fff",fillColor:"#3b82f6",fillOpacity:1}).addTo(layer).bindTooltip("เริ่ม");
 const e=ll[ll.length-1];L.circleMarker(e,{radius:8,color:"#fff",fillColor:d.trip.ended?"#ef4444":"#10b981",fillOpacity:1}).addTo(layer).bindTooltip(d.trip.ended?"สิ้นสุด":"ล่าสุด");
 for(const t of data.tags)tagMarker(t).addTo(layer);
 map.fitBounds(line.getBounds(),{padding:[30,30],maxZoom:17})}
async function drawLive(){if(sel&&sel.k==="live"){const cur=data.live.find(t=>t.id===sel.id);if(cur){const keep=map.getBounds();await drawTrip(cur.id);map.fitBounds(keep)}}}
function gpx(r){const esc=s=>String(s).replace(/[<>&"]/g,c=>({"<":"&lt;",">":"&gt;","&":"&amp;",'"':"&quot;"}[c]));
 let x='<?xml version="1.0" encoding="UTF-8"?>\\n<gpx version="1.1" creator="Noad" xmlns="http://www.topografix.com/GPX/1/1"><trk><name>'+esc(r.name||"trip")+'</name><trkseg>\\n';
 for(const p of pts)x+='<trkpt lat="'+p.lat+'" lon="'+p.lng+'">'+(p.alt!=null?'<ele>'+p.alt+'</ele>':'')+'<time>'+new Date(p.t).toISOString()+'</time></trkpt>\\n';
 x+='</trkseg></trk></gpx>';const a=document.createElement("a");a.href=URL.createObjectURL(new Blob([x],{type:"application/gpx+xml"}));a.download=(r.name||"trip").replace(/[^\\wก-๙-]+/g,"_")+".gpx";a.click();setTimeout(()=>URL.revokeObjectURL(a.href),5000)}
document.querySelectorAll("#tabs button").forEach(b=>b.onclick=()=>{tab=b.dataset.t;render();if(tab==="fences"||tab==="devices")load()});
$("#rf").onclick=load;$("#out").onclick=()=>{try{localStorage.removeItem("gpsw")}catch(e){}TOKEN=null;clearInterval(timer);gate()};
gate();if(TOKEN){initMap();load();timer=setInterval(()=>{if(!document.hidden)load()},30000)}
</script></body></html>`;
