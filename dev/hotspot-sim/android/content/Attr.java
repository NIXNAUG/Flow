package android.content; import java.util.*; 
public class Attr { public String p; public Attr(String p){this.p=p;} public Attr withPackageName(String s){return new Attr(s);} }