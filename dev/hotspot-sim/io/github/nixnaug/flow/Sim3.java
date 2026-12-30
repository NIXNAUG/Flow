package io.github.nixnaug.flow; import java.util.*; import android.net.*; import android.os.*; import rikka.shizuku.Shizuku;
/** 自带的热点助手，手机上没有 Shizuku。每一项直接判断对错。 */
public class Sim3 { static int bad; static void ok(String what,boolean good){ System.out.println((good?"  ok   ":"  FAIL ")+what+(good?"":"   开关="+Share.wish+" 走代理="+Share.routed+" 系统热点="+Sys.hotspot+" 出口="+Sys.upstream+" 连着="+Share.linked+" 提示="+Share.problem)); if(!good) bad++; }
 static void fresh(){ Sim2.fresh(); Helper.shell=null; Helper.starting=false; Helper.problem=""; Helper.paired=true; Helper.wifi=true; Helper.starts=0; }
 static boolean on(){ return Sys.hotspot&&Share.routed&&Share.wish==0&&Sys.upstream.startsWith("testtun"); }
 public static void main(String[] a) throws Exception { Handler.SPEED=.2; Shizuku.up=false; var c=new android.content.Context();
  fresh(); Helper.paired=false; ok("没设置过",Share.state(c)==Share.SETUP); Helper.paired=true; ok("设置过、没运行",Share.state(c)==Share.STOPPED);
  Sim.on(Sim2.h,Sim2.s::start); Sim.z(.8); ok("连上代理后助手自己启动",Share.linked&&Share.prepared&&Helper.starts==1&&Share.state(c)==Share.READY);
  Sim.on(Sim2.h,Sim2.s::turnOn); Sim.z(2.5); ok("点开热点，走代理",on());
  Sim.on(Sim2.h,Sim2.s::turnOff); Sim.z(1.8); ok("点关热点",!Sys.hotspot&&Share.wish==0);
  Sim.on(Sim2.h,Sim2.s::turnOn); Sim.z(2.5); ok("再开",on());
  Sim.on(Sim2.h,Sim2.s::stop); Sim.z(.5); ok("断开代理，热点一起关，助手留着",!Sys.hotspot&&Helper.shell!=null&&!Share.prepared&&Sys.nets.size()==1&&!Sys.prefer);
  Sim.z(.8); Sim.on(Sim2.h,()->{ Share.wish=Share.OPENING; Sim2.s.start(); Sim2.s.turnOn(); }); Sim.z(3); ok("没连接时直接点开，沿用原来的助手",on()&&Helper.starts==1);
  Helper.die(); Sim.z(.4); ok("开着热点时助手停了：仍走代理",Sys.hotspot&&Share.routed&&!Share.linked);
  Sim.on(Sim2.h,Sim2.s::stop); Sim.z(.4); ok("此时断开：占住出口不漏，并提示去系统里关",Sys.hotspot&&Sys.upstream.startsWith("testtun")&&(Share.problem.contains("系统设置")||Share.problem.toLowerCase().contains("system settings")));
  fresh(); Helper.wifi=false; Sim.on(Sim2.h,()->{ Share.wish=Share.OPENING; Sim2.s.start(); Sim2.s.turnOn(); }); Sim.z(1.5); ok("启动不了：说明原因，不开热点",!Sys.hotspot&&Share.wish==0&&Share.problem.contains("Wi-Fi"));
  Helper.wifi=true; Sim.on(Sim2.h,Sim2.s::turnOn); Sim.z(3.5); ok("连上 Wi-Fi 后再点",on()); Sim.on(Sim2.h,Sim2.s::stop); Sim.z(1);
  fresh(); Sim.on(Sim2.h,Sim2.s::start); Sim.z(.8); Helper.die(); Sim.z(.4); Sim.on(Sim2.h,Sim2.s::turnOn); Sim.z(3.5); ok("热点没开时助手停了，点开会重新启动它",on()&&Helper.starts>=2); Sim.on(Sim2.h,Sim2.s::stop); Sim.z(1);
  fresh(); Helper.wifi=false; Sim.on(Sim2.h,Sim2.s::start); Sim.z(1); ok("没点热点时启动不了：不打扰",Share.problem.isEmpty()); Helper.wifi=true; Sim.on(Sim2.h,Sim2.s::retry); Sim.z(1); ok("换到 Wi-Fi 后自己接上",Share.linked&&Share.prepared); Sim.on(Sim2.h,Sim2.s::stop); Sim.z(.5);
  fresh(); Helper.paired=false; Shizuku.start(); Sim.on(Sim2.h,Sim2.s::start); Sim.z(.8); Sim.on(Sim2.h,Sim2.s::turnOn); Sim.z(2.5); ok("没设置过但有 Shizuku：照旧能用",on()&&Helper.starts==0); Sim.on(Sim2.h,Sim2.s::stop); Sim.z(.5); ok("断开后热点关掉",!Sys.hotspot); Shizuku.granted=false; ok("Shizuku 在运行但没授权：走自带的设置，不提示授权",Share.state(c)==Share.SETUP);
  System.out.println(bad==0?"全部通过":bad+" 项不对"); System.exit(bad==0?0:1); } }