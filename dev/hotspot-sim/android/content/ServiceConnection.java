package android.content; import java.util.*; 
public interface ServiceConnection { void onServiceConnected(ComponentName n, android.os.IBinder b); void onServiceDisconnected(ComponentName n); }