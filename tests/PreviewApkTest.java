import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Check the independent preview or manual backfill APK with JDK 17. */
public final class PreviewApkTest {
    private static String read(ZipFile apk, String name) throws Exception {
        ZipEntry entry = apk.getEntry(name);
        if (entry == null) throw new AssertionError("Missing " + name);
        try (InputStream in = apk.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    public static void main(String[] args) throws Exception {
        boolean backfill = args.length == 2 && args[1].equals("--history-only");
        if (args.length != 1 && !backfill) throw new IllegalArgumentException("APK [--history-only]");
        String entry = backfill ? "Backfill" : "Preview";
        try (ZipFile apk = new ZipFile(args[0])) {
            String hook = read(apk, "assets/xposed_init").trim();
            if (!hook.equals("com.operit.mhconnector." + entry + "Hook")) {
                throw new AssertionError("Unexpected module entry: " + hook);
            }
            if (apk.stream().filter(e -> e.getName().endsWith(".dex")).count() != 1) {
                throw new AssertionError("Expected a single DEX");
            }
            // Plain D8 keeps the module class descriptors and Android method names in the DEX.
            String dex = read(apk, "classes.dex");
            for (String name : new String[]{entry + "Hook", entry + "Activity", "HistorySource", "HistoryDialog"}) {
                if (!dex.contains("Lcom/operit/mhconnector/" + name + ";")) {
                    throw new AssertionError("Missing class: " + name);
                }
            }
            for (String name : new String[]{"HistoryWriter", "HealthConnectManager", "insertRecords", ".extra.SHOW_BACKFILL"}) {
                if (dex.contains(name) != backfill) throw new AssertionError("Wrong writing capability: " + name);
            }
            for (String name : new String[]{"MainHook", "syncDailyRecords", "ConfigProvider", "deleteRecords",
                    backfill ? "PreviewHook" : "BackfillHook"}) {
                if (dex.contains(name)) throw new AssertionError("Unexpected dependency: " + name);
            }
        }
        System.out.println("PASS " + entry + " APK entry, classes and exclusions");
    }
}
