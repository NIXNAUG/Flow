// 安卓版的网页直接调用 App 里的方法；这里把同样的调用转成对本机服务的请求。
'use strict';
const app=(()=>{
  const base=location.pathname.replace(/[^/]*$/,'')+'api/',dark=matchMedia('(prefers-color-scheme:dark)');
  // 网页要的是当场返回，所以用同步请求。对方就在本机，不到 1 毫秒。
  const call=(name,...args)=>{const x=new XMLHttpRequest();x.open('POST',base+name,false);x.setRequestHeader('X-Flow','1');x.send(JSON.stringify(args));if(x.status!==200)throw new Error(name+' '+x.status);return x.responseText};
  let theme='';const night=()=>theme?theme==='dark':dark.matches,paint=()=>{look(night());call('night',night())};
  dark.addEventListener('change',()=>{if(!theme)paint()});
  const own={
    state(){const raw=call('state');const s=JSON.parse(raw);for(const text of s.say||[])setTimeout(()=>toast(text));return raw},
    form(){const f=JSON.parse(call('form'));theme=f.theme;f.night=night();return JSON.stringify(f)},
    theme(value){theme=value;call('theme',value);paint()},
    lang(value){call('lang',value);location.replace('index.html?settings')},
    buzz(){}};
  // 右键菜单只在输入框里留着，用来粘贴。
  addEventListener('contextmenu',e=>{if(!/^(INPUT|TEXTAREA)$/.test(e.target.tagName))e.preventDefault()});
  addEventListener('load',()=>call('night',night()));
  return new Proxy(own,{get:(o,name)=>o[name]||((...args)=>call(name,...args))})})();
