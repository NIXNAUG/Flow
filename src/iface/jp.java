/** 原版混淆后的字符串拼接工具；go.Seq 的字节码按这个名字调用它。 */
public final class jp {
    public static String h(int n, String s) { return s + n; }
    public static String i(int n, String a, String b) { return a + n + b; }
    public static String n(StringBuilder sb, int n, String s) { return sb.append(n).append(s).toString(); }
}
