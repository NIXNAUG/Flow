package android.content; import java.util.*; 
public class ContextWrapper extends Context { Context b; public ContextWrapper(Context b){this.b=b;} public Context getBaseContext(){return b;} }