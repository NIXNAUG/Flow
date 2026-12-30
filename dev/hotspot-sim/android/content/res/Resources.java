package android.content.res;
import java.util.*;
public class Resources { public static Resources getSystem(){return new Resources();} public Resources getConfiguration(){return this;} public List<Locale> getLocales(){return List.of(Locale.CHINA);} }
