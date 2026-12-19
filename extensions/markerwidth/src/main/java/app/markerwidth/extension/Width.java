package app.markerwidth.extension;
import android.content.Context;
import android.content.SharedPreferences;

/** The only changed draw input is the integer width originally returned by Resources. */
public final class Width {
    private Width() {}
    private static final String FILE = "markerwidth.marker-width", KEY = "factor";
    private static volatile int appFactor;
    private static volatile int buildFactor = 3;
    public static void theme(Context c) {
        try { appFactor = get(c).getInt(KEY, 0); }
        catch (RuntimeException malformedOrUnavailable) { appFactor = 0; }
    }
    private static SharedPreferences get(Context c) { return c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }
    static void save(Context c, int n) { if (n == 0) get(c).edit().remove(KEY).apply(); else if (valid(n)) get(c).edit().putInt(KEY, n).apply(); }
    static int selected(Context c) { try { int n = get(c).getInt(KEY, 0); return valid(n) ? n : 0; } catch (RuntimeException e) { return 0; } }
    static int buildFactor() { return buildFactor; }
    private static boolean valid(int n) { return n >= 2 && n <= 4; }
    static int calculate(int original, int selected, int fallback) {
        int n = valid(selected) ? selected : valid(fallback) ? fallback : 3;
        return original <= 0 || original > Integer.MAX_VALUE / n ? original : original * n;
    }
    private static int scale(int px, int n) { buildFactor = n; return calculate(px, appFactor, n); }
    public static int scale2(int px) { return scale(px, 2); }
    public static int scale3(int px) { return scale(px, 3); }
    public static int scale4(int px) { return scale(px, 4); }
}
