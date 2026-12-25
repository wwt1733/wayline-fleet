const $=id=>document.getElementById(id);
const esc=x=>String(x??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const tm=ms=>ms>0?new Date(ms).toLocaleTimeString("zh-CN",{hour12:false}):'—';
const clock=ms=>ms>0?new Date(ms).toLocaleString("zh-CN",{hour12:false}):'—';
const warn=msg=>{$("error").textContent=msg||"";$("error").hidden=!msg};
let apiKey="";
async function api(path,data,method,allowed=[]) {
    const headers={"X-API-Key":apiKey||"local"};
    const opts={headers,method:method||(data!==undefined?"POST":"GET"),cache:"no-store",signal:AbortSignal.timeout(15000)};
    if(data instanceof FormData)opts.body=data;
    else if(data!==undefined){headers["Content-Type"]="application/json";opts.body=JSON.stringify(data)}
    const r=await fetch("/api/"+path,opts);
    if(r.status===401 || r.status===403){if(!$("auth").open)$("auth").showModal();throw Error("请使用有权限的访问密钥");}
    if(allowed.includes(r.status))return null;
    const text=await r.text();
    let body=null;try{body=JSON.parse(text)}catch{body=text}
    if(!r.ok)throw Error((body?.error|| (typeof body?.detail==="string"?body.detail:'请求失败'))+" ("+r.status+")");
    return body;
}
function action(fn){return async ev=>{
  const button=ev?.currentTarget;
  if(button?.tagName==="BUTTON")button.disabled=true;
  warn("");
  try{await fn(ev)}catch(e){warn(e.message)}finally{if(button?.tagName==="BUTTON")button.disabled=false}
}}
function authentication(fn){
  $("login").onclick=()=>{$("secret").value=apiKey;$("auth").showModal()};
  $("access").onsubmit=action(async e=>{e.preventDefault();apiKey=$("secret").value.trim();$("secret").value="";$("auth").close();await fn()});
  $("cancel").onclick=()=>$("auth").close()
}
const types={ARRIVAL:"到站",DEPARTURE:"离站",OVERSTAY:"停留超时",OFF_ROUTE:"偏离路线",BACK_ON_ROUTE:"回到路线"};
const alerts=["OFF_ROUTE","OVERSTAY"];
let cars=[],sites=[],events=[],visits=[],track=[],route,selected,ws,reconnect,timer,revision=0;
function badge(v){
    const visit=visits.find(x=>x.vehicle===v.id && x.inside);
    const ev=events.find(x=>x.vehicle===v.id&&["OFF_ROUTE","BACK_ON_ROUTE"].includes(x.kind));
    if(ev?.kind==="OFF_ROUTE")return '<span class="pill warn">偏航</span>';
    if(visit)return '<span class="pill">在站</span>';
    return '<span class="pill idle">'+(v.fixMs>0?'途中':'未定位')+'</span>'
}
function summary(){
    const count=new Set(visits.filter(s=>s.inside).map(s=>s.vehicle)).size;
    const pairs=[["当前车辆",cars.length],["监测站点",sites.length],["在站车辆",count],["近期异常",events.filter(e=>alerts.includes(e.kind)).length]];
    $("stats").innerHTML=pairs.map(([k,v])=>'<div class="stat"><span>'+k+'</span><b class="num">'+v+'</b></div>').join("");
    $("stamp").textContent="更新于 "+tm(Date.now())+"　·　按最新定位与已确认事件统计";
    list();drawEvents()
}
function list(){
    const term=$("search").value.toLowerCase();
    const shown=cars.filter(v=>(v.id+v.label).toLowerCase().includes(term));
    $("scope").textContent=shown.length+" 辆";
    $("cars").innerHTML=shown.map(v=>'<button class="car '+(v.id===selected?'active':'')+'" data-car="'+esc(v.id)+'"><span><strong>'+esc(v.label)+'</strong><small class="mono">'+esc(v.id)+'　'+tm(v.fixMs)+'</small></span>'+badge(v)+'</button>').join("")||'<p class="empty">暂无匹配车辆</p>'
}
function drawEvents(){
    const mode=$("eventFilter").value;
    const subset=events.filter(e=>mode==="all"||(mode==="selected"?e.vehicle===selected:alerts.includes(e.kind)));
    $("events").innerHTML=subset.map(e=>'<tr><td class="mono">'+tm(e.confirmedMs)+'</td><td><button data-car="'+esc(e.vehicle)+'">'+esc(e.vehicle)+'</button></td><td><span class="pill '+(alerts.includes(e.kind)?"warn":"")+'">'+esc(types[e.kind]||e.kind)+'</span></td><td>'+esc(sites.find(s=>s.id===e.site)?.label||e.site.replace("route:","路线 v"))+'</td><td class="mono">'+(e.confirmedMs-e.evidenceMs)/1000+' s</td><td class="mono muted">#'+e.id+'</td></tr>').join("")||'<tr><td class="empty" colspan="6">暂无已确认事件</td></tr>'
}
function stop(){clearInterval(timer);timer=null;$("play").textContent="回放"}
async function choose(id){
    const token=++revision;stop();selected=id;list();drawEvents();
    if(!id){$("plot").innerHTML='<p class="empty">登记车辆或写入示例车队后即可回放</p>';return}
    let [points,plan]=await Promise.all([api('vehicles/'+id+'/track'),api('vehicles/'+id+'/route')]);
    if(token!==revision)return;
    route=plan.route;
    track=points.reverse().filter(x=>x.disposition==="ACCEPTED").map(x=>x.fix);
    $("carTitle").textContent=id+"　轨迹回放";
    $("slider").max=Math.max(0,track.length-1);
    $("slider").value=$("slider").max;
    $("status").textContent=route?(route.state.inside?"路线内":"偏离路线"):"未分配路线";
    $("status").className="pill "+(route&&!route.state.inside?"warn":"");
    draw()
}
function draw(){
    const index=Number($("slider").value),curr=track[index],path=route?.path||[];
    $("play").disabled=track.length<2;
    if(!curr){$("plot").innerHTML='<p class="empty">此车尚未上报有效位置</p>';$("at").textContent='—';$("coords").textContent='';return}
    const origin=track[0],sx=111195*Math.cos(origin.lat*Math.PI/180);
    function xy(p){return [((p.lon-origin.lon+540)%360-180)*sx,(origin.lat-p.lat)*111195]}
    const vertices=[...track,...path].map(xy);
    let xmin=Math.min(...vertices.map(p=>p[0])),xmax=Math.max(...vertices.map(p=>p[0]));
    let ymin=Math.min(...vertices.map(p=>p[1])),ymax=Math.max(...vertices.map(p=>p[1]));
    const ratio=Math.min(726/Math.max(100,xmax-xmin),225/Math.max(100,ymax-ymin));
    function screen(p){const [x,y]=xy(p);return [425+(x-(xmin+xmax)/2)*ratio,160+(y-(ymin+ymax)/2)*ratio]}
    const pts=points=>points.map(p=>screen(p).map(x=>x.toFixed(2)).join(',')).join(' ');
    const [x,y]=screen(curr);
    let graph='<svg viewBox="0 0 850 320" role="img" aria-label="轨迹图"><g stroke-linejoin="round" fill="none">';
    graph+='<polyline points="'+pts(path)+'" stroke="#bbd6e1" stroke-opacity=".42" stroke-width="'+Math.max(16,(route?.widthM||0)*ratio*2)+'" stroke-linecap="round"/>';
    graph+='<polyline points="'+pts(path)+'" stroke="#708899" stroke-width="2.5" stroke-dasharray="7 6"/>';
    for(const site of sites){
        const [a,b]=screen(site);
        if(a<0||b<0||a>850||b>320)continue;
        graph+='<circle cx="'+a+'" cy="'+b+'" r="'+Math.max(10,site.radiusM*ratio)+'" stroke="#13998e" stroke-dasharray="4 3" fill="#51c9ad" fill-opacity=".21"/><text x="'+a+'" y="'+Math.max(20,b-30)+'" text-anchor="middle">'+esc(site.label.slice(0,14))+'</text>'
    }
    graph+='<polyline points="'+pts(track)+'" stroke="#9dbeb9" stroke-width="2.5"/><polyline points="'+pts(track.slice(0,index+1))+'" stroke="#087e73" stroke-width="4" stroke-linecap="round"/>';
    const start=screen(track[0]);
    graph+='<circle cx="'+start[0]+'" cy="'+start[1]+'" r="5" fill="white" stroke-width="3" stroke="#087e73"/>';
    graph+='<circle cx="'+x+'" cy="'+y+'" r="14" fill="#008972" fill-opacity=".2"/><circle cx="'+x+'" cy="'+y+'" r="8" fill="#087e73" stroke="white" stroke-width="3"/>';
    graph+='<text x="23" y="295">起点 '+tm(track[0].timeMs)+'</text><text x="824" y="295" text-anchor="end">'+(index+1)+' / '+track.length+' 点</text></g></svg>';
    $("plot").innerHTML=graph;$("at").textContent=tm(curr.timeMs);
    $("coords").textContent=curr.lat.toFixed(5)+"° N  "+curr.lon.toFixed(5)+"° E　±"+curr.accuracyM+" m";
}
async function refresh(){
    [cars,sites,visits,events]=await Promise.all(["vehicles","sites","visits","events"].map(s=>api(s)));
    summary();await choose(cars.some(c=>c.id===selected)?selected:cars[0]?.id)
}
function listen(){
    clearTimeout(reconnect);
    if(ws){ws.onclose=null;ws.close()}
    const socket=new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/stream');ws=socket;
    socket.onopen=()=>{socket.send(JSON.stringify({key:apiKey,after:events[0]?.id||0}));$("live").textContent="● 事件流已连接"};
    socket.onmessage=action(async e=>{
        const stream=JSON.parse(e.data);
        const batch=stream.filter(r=>r.id>(events[0]?.id||0));
        if(batch.length)await refresh()
    });
    socket.onclose=()=>{$("live").textContent="重连中";reconnect=setTimeout(listen,4500)}
}
async function connect(){await refresh();listen()}
function pathPoint(x,y){return {lat:22.57+y/111195,lon:113.88+x/102680}}
async function seed(){
    const line=[[0,0],[630,180],[1130,180],[1680,530],[2620,530],[3030,225],[3600,225]];
    const depots=[[630,180,"西区集货站"],[1680,530,"北仓中转站"],[3030,225,"东区配送站"]];
    for(let j=0;j<depots.length;j++){
        const [x,y,label]=depots[j];
        await api("sites",{id:"DEMO-"+j,label,...pathPoint(x,y),radiusM:105,marginM:20,dwellSec:20,exitSec:10,minFixes:3,maxGapSec:30,maxAccuracyM:30,overstaySec:60},"POST",[409]);
    }
    const now=Date.now()-5000;
    const names=["深湾干线 01","西区接驳 02","冷链专线 03","东区配送 04","城际快运 05","夜班转运 06"];
    for(let j=0;j<names.length;j++){
        const id="WL-10"+(j+1);
        const made=await api("vehicles",{id,label:names[j]},"POST",[409]);
        if(!made)continue;
        const path=line.map(([x,y])=>pathPoint(x,y));
        await api("vehicles/"+id+"/route",{expectedRevision:0,widthM:95,path},"PUT");
        const route=[];
        const stopAt=[6,3,5,4,1,2][j];
        for(let i=1;i<=stopAt;i++){
            const [xa,ya]=line[i-1],[xb,yb]=line[i];
            for(let n=0;n<12;n++){
                const t=n/12;
                const detour=(i===4&&(j===0||j===3))?Math.sin(Math.PI*t)*(-450):0;
                route.push(pathPoint(xa+(xb-xa)*t,ya+(yb-ya)*t+detour+Math.sin(n+j)*7));
            }
            if([1,3,5].includes(i) && j!==5)for(let k=0;k<(j===1?10:5);k++)route.push(pathPoint(xb+Math.sin(k)*6,yb));
        }
        if(j!==3)route.push(path[stopAt]);else route.splice(-6);
        const fixes=route.map((p,n)=>({...p,messageId:"p"+n,timeMs:now-(route.length-1-n)*10000-j*3000,accuracyM:5+(n%5)}));
        await api("fixes",{vehicle:id,fixes})
    }
    selected="WL-101";await refresh()
}
$("cars").onclick=$("events").onclick=action(async e=>{const b=e.target.closest("button[data-car]");if(b)await choose(b.dataset.car)});
$("search").oninput=list;$("eventFilter").onchange=drawEvents;$("refresh").onclick=action(refresh);
$("demo").onclick=action(seed);$("slider").oninput=()=>{stop();draw()};
$("play").onclick=()=>{if(timer){stop();return}if(+$("slider").value>=track.length-1)$("slider").value=0;
    $("play").textContent="暂停";draw();timer=setInterval(()=>{$("slider").stepUp();draw();if(+$("slider").value>=track.length-1)stop()},130)};
authentication(connect);action(connect)();
