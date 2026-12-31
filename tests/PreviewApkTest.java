import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Packaging regression test. Run on the signed preview APK with JDK 17. */
public final class PreviewApkTest {
    private static String read(ZipFile apk, String name) throws Exception {
        ZipEntry entry = apk.getEntry(name);
        if (entry == null) throw new AssertionError("Missing " + name);
        try (InputStream in = apk.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    public static void main(String[] args) throws Exception {
        try (ZipFile apk = new ZipFile(args[0])) {
            String hook = read(apk, "assets/xposed_init").trim();
            if (!hook.equals("com.operit.mhconnector.PreviewHook")) {
                throw new AssertionError("Unexpected module entry: " + hook);
            }
            if (apk.stream().filter(e -> e.getName().endsWith(".dex")).count() != 1) {
                throw new AssertionError("Expected a single preview DEX");
            }
            // Plain D8 keeps the module class descriptors and Android method names in the DEX.
            String dex = read(apk, "classes.dex");
            for (String name : new String[]{"PreviewHook", "PreviewActivity", "HistorySource", "HistoryDialog"}) {
                if (!dex.contains("Lcom/operit/mhconnector/" + name + ";")) {
                    throw new AssertionError("Missing preview class: " + name);
                }
            }
            for (String name : new String[]{"HistoryWriter", "HealthConnectManager", "insertRecords",
                    "MainHook", "syncDailyRecords", "ConfigProvider"}) {
                if (dex.contains(name)) throw new AssertionError("Unexpected preview dependency: " + name);
            }
        }
        System.out.println("PASS preview APK entry, classes and exclusions");
    }
}
