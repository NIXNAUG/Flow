param([string[]]$Only = @('conf','exit_edit','none_nodes','none_home','set','set_dark','pairing'))
$root=Split-Path (Split-Path $PSScriptRoot); $w="$root\build\ui"; New-Item -ItemType Directory -Force $w | Out-Null; $edge='C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
$html=[IO.File]::ReadAllText("$root\assets\index.html",[Text.Encoding]::UTF8)
$run="phase:'running',ip:'203.0.113.42',via:'日本JP-A',phoneOn:true"
$cases=[ordered]@{
 set=@("$run","go('settings')");
 set_dark=@("$run,tun:false,phoneOn:false,theme:'dark'","go('settings')");
 pairing=@("phase:'pairing',busy:true,done:6","");
 conf=@("","go('profile')");
 exit_edit=@("","go('profile');document.getElementById('static').click()");
 none_conf=@("chained:false,server:'',exitType:''","NOEXIT=1;go('profile')");
 none_nodes=@("$run,chained:false,server:'',exitType:''","NOEXIT=1;go('nodes')");
 none_home=@("$run,chained:false,server:'',exitType:'',hotline:'通过 · 203.0.113.42',hotOn:true","NOEXIT=1");
 hand_ss=@("","go('profile');byHand()");
 hand_vless=@("","go('profile');const b=byHand();b.type.value='vless';b.sec.value='reality';b.net.value='grpc';b.fit();document.getElementById('sheet').scrollTop=400");
 exit_link=@("","go('profile');editStatic({type:'link',link:'trojan://pw@203.0.113.9:443?sni=a.com#x'})") }
$ps=@()
foreach($k in $Only){ $c=$cases[$k]; $night=if($k -in 'exit_edit','none_home','set_dark'){'true'}else{'false'}
 $pre="<script>window.EMPTY=0;window.calls=[];window.st=Object.assign({phase:'stopped',problem:'',broken:false,done:0,nodes:10,good:5,tested:true,busy:false,version:1,via:'',fixed:'',delay:168,ip:'',ipBusy:false,secs:95,up:5100,down:220000,upTotal:9e6,downTotal:8e7,chained:true,exitType:'socks5',profileId:'1',server:'203.0.113.42:443',hotline:'点开关打开',hot:'',tool:'',manual:false,phoneOn:false,tun:true,port:7890,theme:'',langSet:'',loading:-1,autoUpdate:true,ipAuto:true,ver:'26.3',geo:JSON.stringify({ip:'203.0.113.42',country_code:'US',country:'United States',region:'California',city:'Los Angeles',isp:'Example America',organization:'Example Network, Inc.',asn:64500,timezone:'America/Los_Angeles',latitude:34.03,longitude:-118.16}),wish:0,hotOn:false,profile:'示例机场',used:28.3*1073741824,total:130*1073741824},{$($c[0])});
const PA=[['日本JP-HY2','hysteria2',-2],['日本JP-A','anytls',168],['日本-优化','vmess',339],['日本-优化2','vmess',375],['日本-优化3','vmess',411],['新加坡SG-HY2','hysteria2',-2],['新加坡SG-A','ss',417],['新加坡-优化2-GPT 很长很长的名字会换行显示','vmess',834],['美国 原生住宅 03','trojan',0],['<img src=x onerror=alert(1)>','ss',612]].map(([n,t,d])=>({n,t,d}));
window.app={state:()=>JSON.stringify(st),pairs:()=>JSON.stringify(PA),profiles:()=>EMPTY?'[]':JSON.stringify([{id:'1',name:'示例机场',url:'https://example.com/sub',at:Date.now()-33e6,used:28.3*1073741824,total:130*1073741824,count:32,on:true},{id:'2',name:'本地配置',url:'',at:Date.now()-9e8,count:6}]),form:()=>JSON.stringify({style:'{}',lang:'zh',night:$night,exit:window.NOEXIT?{type:''}:{type:'socks5',tls:false,server:'203.0.113.42',port:'443',user:'user',hasPass:true}}),paste:()=>''};
for(const k of ['toggle','pick','test','testOne','style','save','fix','copy','checkIp','hotspot','hotspotSettings','addProfile','syncProfile','useProfile','editProfile','deleteProfile','copyLink','theme','lang','tun','autoUpdate','checkUpdate','buzz'])app[k]=(...a)=>{calls.push(k+'('+a.join(',')+')')};
addEventListener('error',e=>console.log('PAGEERR '+e.message+' @'+e.lineno));addEventListener('load',()=>setTimeout(()=>{try{$($c[1])}catch(e){console.log('PAGEERR step '+e.message)}setTimeout(()=>{const o=document.documentElement;console.log('CHECK overflowX='+(o.scrollWidth-o.clientWidth)+' imgs='+document.images.length+' calls='+calls.join(';'))},900)},500))</script>"
 [IO.File]::WriteAllText("$w\$k.html",$pre+$html,(New-Object Text.UTF8Encoding $false))
 $ps+=Start-Process $edge -ArgumentList '--headless=new','--no-first-run','--use-angle=swiftshader','--enable-unsafe-swiftshader','--hide-scrollbars','--enable-logging=stderr',"--user-data-dir=$w\p-$k",'--window-size=500,1080','--virtual-time-budget=3500',"--screenshot=$w\$k.png",("file:///"+"$w\$k.html".Replace('\','/')) -RedirectStandardError "$w\$k.log" -RedirectStandardOutput "$w\$k.out" -PassThru -WindowStyle Hidden }
foreach($q in $ps){ if(-not $q.WaitForExit(40000)){ & taskkill /PID $q.Id /T /F | Out-Null } }; Start-Sleep -Milliseconds 600
foreach($k in $Only){ "$k : $((Get-Content "$w\$k.log" -Encoding utf8 | Select-String 'CHECK [^"]*|PAGEERR [^"]*|Uncaught[^"]*' | ForEach-Object { $_.Matches[0].Value } | Select-Object -First 4) -join ' ; ')" }
Add-Type -AssemblyName System.Drawing; $s=New-Object Drawing.Bitmap (410*$Only.Count),885; $g=[Drawing.Graphics]::FromImage($s); $g.Clear([Drawing.Color]::Gray); $i=0
foreach($k in $Only){ if(Test-Path "$w\$k.png"){ $b=[Drawing.Bitmap]::FromFile("$w\$k.png"); $g.DrawImage($b,($i*410),0,404,885); $b.Dispose() }; $i++ }; $g.Dispose(); $s.Save("$w\sheet-$($Only[0]).png"); $s.Dispose()
