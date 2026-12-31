package android.os; import java.util.*; import java.util.concurrent.*;
public class Handler { final ScheduledThreadPoolExecutor x=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"worker");t.setDaemon(true);return t;}); final Map<Runnable,List<Future<?>>> m=new HashMap<>(); public Handler(Looper l){}
 public boolean post(Runnable r){ return postDelayed(r,0); } public synchronized boolean postDelayed(Runnable r,long ms){ m.computeIfAbsent(r,k->new ArrayList<>()).add(x.schedule(()->{ try{ r.run(); }catch(Throwable e){ System.out.println("  FAIL worker 上抛出异常"); e.printStackTrace(System.out); } },ms,TimeUnit.MILLISECONDS)); return true; }
 public synchronized void removeCallbacks(Runnable r){ List<Future<?>> l=m.remove(r); if(l!=null) for(Future<?> f:l) f.cancel(false); } }
