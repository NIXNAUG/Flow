package com.follow.clash.core.mobile;
public abstract class Mobile {
  public static native void invokeMethod(String data, ResultHandler h);
  public static native boolean startTun(int fd, TunHandler h, String stack, String address, String dns, String options);
  public static native void stopTun();
  public static native void startListener();
  public static native void stopListener();
  public static native void updateDns(String v);
  public static native void setEventListener(ResultHandler h);
  public static native void resetNetwork();
  public static native void forceGC();
  public static native String getTraffic(boolean onlyProxy);
  public static native String getTotalTraffic(boolean onlyProxy);
  public static void touch() {}
}
