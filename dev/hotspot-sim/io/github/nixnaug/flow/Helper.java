package io.github.nixnaug.flow; import android.content.Context;
/** 假的热点助手：paired 是设置过，wifi 是启动得了；启动要花一点时间。 */
public class Helper { interface Listener { void helperChanged(); }
 static volatile IHotspotShell shell; static volatile boolean starting; static volatile String problem=""; static volatile Listener listener; static boolean paired,wifi=true; static int starts;
 static boolean supported(){return true;} static boolean paired(Context c){return paired;} static void wake(Context c){} static String launch(int u){return "";}
 static void start(Context c){ if(starting||shell!=null) return; starting=true; problem=""; starts++; new Thread(()->{ try{ Thread.sleep(150); if(wifi) shell=new HotspotShell(new Context()); else problem="要先连上一次 Wi-Fi"; }catch(Exception e){problem=""+e;} starting=false; tell(); }).start(); }
 static void die(){ shell=null; tell(); } static void tell(){ Listener l=listener; if(l!=null) l.helperChanged(); } }