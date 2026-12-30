package android.os; import java.util.*; 
public class ServiceManager { static IBinder b=new Binder(); public static IBinder getService(String n){return b;} }