import java.util.*;
import java.util.jar.*;
import java.lang.management.*;

// Loads every class of the jars named in -Dpreload (path-separated) without initialising them, prints the JVM's
// loaded-class count, then runs EngineLincheck3R's main, so Lincheck's per-run install and uninstall meet as many
// loaded classes as a Gradle test JVM holds.
public class Preload {
    public static void main(String[] a) throws Exception {
        String pre = System.getProperty("preload", "");
        int ok = 0;
        ClassLoader cl = Preload.class.getClassLoader();
        for (String p : pre.split(java.io.File.pathSeparator)) {
            if (p.isEmpty()) continue;
            try (JarFile jf = new JarFile(p)) {
                for (Enumeration<JarEntry> e = jf.entries(); e.hasMoreElements();) {
                    String n = e.nextElement().getName();
                    if (!n.endsWith(".class") || n.contains("module-info") || n.startsWith("META-INF")) continue;
                    try { Class.forName(n.substring(0, n.length() - 6).replace('/', '.'), false, cl); ok++; } catch (Throwable t) { }
                }
            }
        }
        System.out.println("preloaded " + ok + ", loaded classes now " + ManagementFactory.getClassLoadingMXBean().getLoadedClassCount());
        EngineLincheck3R.main(a);
    }
}
