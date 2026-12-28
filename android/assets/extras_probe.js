/*
 * Epic 喜加一 — 隐藏 WebView 同源抓取脚本
 * 逻辑与 EpicAutoClaim 的 Js.bridgeFetch 完全一致，由 ExtrasProbe 注入到
 * store.epicgames.com/en-US/free-games（同源环境）里执行：
 *   1) 0 元促销 GraphQL searchStore(onSale + priceRange [0,0])：CN / US / HK 三口径合并
 *   2) 手游限免 discover/home：US / CN 两口径合并（platform=android）
 *   3) Epic 加码好礼 epic-extras 活动页 HTML 内嵌的 React Query 数据
 * 三路数据并行请求，任一路失败只记录该路错误，其余结果照常合并回传。
 * 结果压短写入 window.__eac_result，由原生每 800ms 轮询读取。
 * 说明：__SALES_BODY__ 会在 Java 端替换成 EpicApi.salesBodyLiteral()。
 */
(function(){try{
window.__eac_result='';window.__eac_dbg='start';
(async function(){
var out={sales:null,salesErr:'',mobile:null,mobileErr:'',extras:null,extrasErr:'',extrasEnd:''};

var pSales=(async function(){
try{
var sb=JSON.parse(__SALES_BODY__);
var cmpEl=function(e){
var tp=(e.price&&e.price.totalPrice)||{};
var fmt=(tp.fmtPrice&&tp.fmtPrice.originalPrice)||'';
var lo=(e.price&&e.price.lineOffers&&e.price.lineOffers[0])||{};
var rules=lo.appliedRules||[];
var po=[];
var pg=(e.promotions&&e.promotions.promotionalOffers)||[];
for(var i1=0;i1<pg.length;i1++){
var ofs=(pg[i1]&&pg[i1].promotionalOffers)||[];
for(var i2=0;i2<ofs.length;i2++){
var x=ofs[i2]||{};var ds=x.discountSetting||{};
var pct=(typeof ds.discountPercentage==='number')?ds.discountPercentage:-1;
po.push([x.startDate||'',x.endDate||'',pct]);
}
}
var om=[];var oms=e.offerMappings||[];
for(var i3=0;i3<oms.length;i3++){var m1=oms[i3]||{};om.push({pageSlug:m1.pageSlug||'',pageType:m1.pageType||''});}
var cm=[];var cms=((e.catalogNs||{}).mappings)||[];
for(var i4=0;i4<cms.length;i4++){var m2=cms[i4]||{};cm.push({pageSlug:m2.pageSlug||'',pageType:m2.pageType||''});}
var ki=[];var kis=e.keyImages||[];
for(var i5=0;i5<kis.length;i5++){var k1=kis[i5]||{};ki.push({type:k1.type||'',url:k1.url||''});}
return {t:e.title||'',d:e.description||'',o:e.offerType||'',ps:e.productSlug||'',om:om,cm:cm,ki:ki,dp:(tp.discountPrice===undefined||tp.discountPrice===null)?null:tp.discountPrice,op:tp.originalPrice||0,cur:tp.currencyCode||'',fmt:fmt,re:(rules[0]&&rules[0].endDate)||'',po:po};
};
var ckOf=function(e){var om=e.offerMappings||[];for(var a=0;a<om.length;a++){if(om[a]&&om[a].pageSlug)return 'm:'+om[a].pageSlug;}var cm=((e.catalogNs||{}).mappings)||[];for(var b=0;b<cm.length;b++){if(cm[b]&&cm[b].pageSlug)return 'c:'+cm[b].pageSlug;}if(e.productSlug)return 'p:'+e.productSlug;return 'u:'+(e.urlSlug||e.title||'');};
var gq=async function(country){
try{
var bb=JSON.parse(JSON.stringify(sb));bb.variables.country=country;
var rr=await fetch('https://store.epicgames.com/graphql',{method:'POST',credentials:'include',headers:{'Content-Type':'application/json'},body:JSON.stringify(bb)});
if(rr.status!==200)return {err:'HTTP '+rr.status};
var j=await rr.json();
var ss=j&&j.data&&j.data.Catalog&&j.data.Catalog.searchStore;
if(!ss||!ss.elements)return {err:'返回格式异常'};
return {els:ss.elements};
}catch(e){return {err:String(e)};}
};
var gr=await Promise.all([gq(sb.variables.country||'CN'),gq('US'),gq('HK')]);
if(gr[0].els||gr[1].els||gr[2].els){
var cnOk=!!gr[0].els;var seenS={};var merged=[];
var addR=function(arr,isCN){if(!arr)return;for(var z=0;z<arr.length;z++){var e=arr[z];var k=ckOf(e);if(seenS[k])continue;seenS[k]=1;var it=cmpEl(e);it.cn=(isCN||!cnOk)?1:0;merged.push(it);}};
addR(gr[0].els,true);addR(gr[1].els,false);addR(gr[2].els,false);
out.sales=merged;
}else{out.salesErr=gr[0].err||'获取失败';}
}catch(e){out.salesErr=String(e);}
})();

var pMobile=(async function(){
try{
var mget=async function(country){
try{
var r2=await fetch('https://egs-platform-service.store.epicgames.com/api/v2/public/discover/home?count=10&country='+country+'&locale=en&platform=android&start=0&store=EGS',{credentials:'omit'});
if(r2.status!==200)return {err:'HTTP '+r2.status};
var j2=await r2.json();
var arr=[];
var mods=(j2&&j2.data)||[];
for(var a=0;a<mods.length;a++){
var md0=mods[a]||{};
if(md0.type!=='freeGame'||!md0.offers){continue;}
for(var b=0;b<md0.offers.length;b++){
var o=md0.offers[b]||{};
if(!o.content){continue;}
var c=o.content;
var mapping=c.mapping||{};
var media=c.media||{};
var wide=media.card16x9||{};
var icon=media.appIcon||{};
var ps=[];var cp=c.purchase||[];
for(var d=0;d<cp.length;d++){
var p=cp[d]||{};var disc=p.discount||{};
ps.push({purchaseType:p.purchaseType||'',purchaseStateEffectiveDate:p.purchaseStateEffectiveDate||'',discount:{discountEndDate:disc.discountEndDate||''}});
}
arr.push({content:{title:c.title||'',mapping:{slug:mapping.slug||''},media:{card16x9:{imageSrc:wide.imageSrc||''},appIcon:{imageSrc:icon.imageSrc||''}},purchase:ps}});
}
}
return {list:arr};
}catch(e){return {err:String(e)};}
};
var mr=await Promise.all([mget('US'),mget('CN')]);
if(mr[0].list||mr[1].list){
var cl=mr[1].list||[];var cset={};
for(var q1=0;q1<cl.length;q1++){var sl1=((cl[q1].content||{}).mapping||{}).slug||'';if(sl1)cset[sl1]=1;}
var cnOkM=!!mr[1].list;var seenM={};var mout=[];
var addM=function(arr){if(!arr)return;for(var z=0;z<arr.length;z++){var it=arr[z];var sl=((it.content||{}).mapping||{}).slug||('t:'+((it.content||{}).title||''));if(seenM[sl])continue;seenM[sl]=1;it.cn=(!cnOkM||cset[sl])?1:0;mout.push(it);}};
addM(mr[0].list);addM(cl);
out.mobile=mout;
}else{out.mobileErr=mr[0].err||'获取失败';}
}catch(e){out.mobileErr=String(e);}
})();

var pExtras=(async function(){
try{
var r3=await fetch('/zh-CN/sales-and-specials/epic-extras?lang=zh-CN',{credentials:'include'});
if(r3.status===200){
var ht=await r3.text();
var exk='window.__REACT_QUERY_INITIAL_QUERIES__ = ';
var exi=ht.indexOf(exk);
if(exi<0){out.extrasErr='页面数据缺失';}else{
var exs=exi+exk.length;var exd=0;var exin=false;var exesc=false;var exe=-1;
for(var ep=exs;ep<ht.length;ep++){var ech=ht.charAt(ep);
if(exin){if(exesc){exesc=false;}else if(ech==='\\'){exesc=true;}else if(ech==='"'){exin=false;}continue;}
if(ech==='"'){exin=true;continue;}
if(ech==='{'||ech==='['){exd++;}else if(ech==='}'||ech===']'){exd--;if(exd===0){exe=ep+1;break;}}
}
if(exe<0){out.extrasErr='数据截断';}else{
var exj=JSON.parse(ht.slice(exs,exe));
var exl=[];var exend='';var exqs=exj.queries||[];
for(var qi=0;qi<exqs.length;qi++){
var qd=exqs[qi]&&exqs[qi].state&&exqs[qi].state.data;
if(!qd||!qd.Storefront)continue;
var qdl=qd.Storefront.discoverLayout;if(!qdl)continue;
var qms=qdl.modules||[];
for(var mi=0;mi<qms.length;mi++){
var qm=qms[mi]||{};
if(qm.type==='PageHeader'&&!exend&&qm.description){exend=String(qm.description);}
var qos=qm.offers||[];
for(var oi=0;oi<qos.length;oi++){
var eo=(qos[oi]&&qos[oi].offer)||qos[oi];if(!eo||!eo.title)continue;
var eom=eo.offerMappings||[];var eos='';
for(var ea=0;ea<eom.length;ea++){if(eom[ea]&&eom[ea].pageSlug){eos=eom[ea].pageSlug;break;}}
var ecm=((eo.catalogNs||{}).mappings)||[];var ecs='';
for(var eb=0;eb<ecm.length;eb++){if(ecm[eb]&&ecm[eb].pageSlug){ecs=ecm[eb].pageSlug;break;}}
var eki=[];var ekis=eo.keyImages||[];
for(var ec=0;ec<ekis.length;ec++){var ek=ekis[ec]||{};eki.push({type:ek.type||'',url:ek.url||''});}
var ecb=[];var ecbs=eo.countriesBlacklist||[];
for(var ed=0;ed<ecbs.length;ed++){ecb.push(String(ecbs[ed]));}
exl.push({t:eo.title||'',d:eo.description||'',slug:eos||eo.urlSlug||'',cm:ecs,ki:eki,cb:ecb});
}
}
}
out.extras=exl;out.extrasEnd=exend;
}
}
}else{out.extrasErr='HTTP '+r3.status;}
}catch(e){out.extrasErr=String(e);}
})();

try{await Promise.all([pSales,pMobile,pExtras]);}catch(e){}
window.__eac_dbg='done';
window.__eac_result=JSON.stringify(out);
})().catch(function(err){window.__eac_dbg='async:'+err;window.__eac_result=JSON.stringify({sales:null,salesErr:'脚本异常 '+err,mobile:null,mobileErr:'脚本异常 '+err,extras:null,extrasErr:'脚本异常 '+err});});
return 'started';
}catch(e){window.__eac_dbg='outer:'+e;return 'err:'+e;}})()