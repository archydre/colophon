import io.github.archydre.colophon.core.*;
import io.github.archydre.colophon.core.image.*;
import io.github.archydre.colophon.core.model.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Runs the conversion engine on ART (via app_process) to catch Android-only failures. */
public class OnDevice {
    public static void main(String[] a) throws Exception {
        int bad = 0;
        for (String name : Files.readAllLines(Paths.get(a[0]))) {
            try { Class.forName(name, true, OnDevice.class.getClassLoader()); }
            catch (Throwable t) { bad++; Throwable r = t; while (r.getCause() != null) r = r.getCause(); System.out.println("INIT FAIL " + name + ": " + r); }
        }
        System.out.println("class init failures: " + bad);
        ImageCodec codec = ImageCodec.PngOnly.INSTANCE;
        Set<String> formats = new HashSet<>(Arrays.asList("epub", "advanced", "kepub", "azw3", "pdf"));
        for (int i = 1; i < a.length; i++) {
            File f = new File(a[i]);
            long t0 = System.currentTimeMillis();
            try {
                Book b = Pipeline.INSTANCE.fromEbook(Files.readAllBytes(f.toPath()), f.getName(), new ConvertOptions(), Log.Companion.getNONE());
                int paras = 0; for (Section s : b.getSections()) paras += s.getBlocks().size();
                List<kotlin.Pair<String, byte[]>> out = Colophon.INSTANCE.build(b, formats, codec, Log.Companion.getNONE());
                StringBuilder sizes = new StringBuilder();
                for (kotlin.Pair<String, byte[]> p : out) sizes.append(" ").append(p.getFirst().substring(Colophon.INSTANCE.slug(b).length())).append("=").append(p.getSecond().length / 1024).append("K");
                System.out.println("OK " + f.getName() + ": " + b.getSections().size() + " sections, " + paras + " blocks;" + sizes + " (" + (System.currentTimeMillis() - t0) + " ms)");
            } catch (Throwable t) {
                System.out.println("FAIL " + f.getName() + ": " + t);
                for (Throwable c = t; c != null; c = c.getCause()) for (StackTraceElement e : c.getStackTrace()) if (e.getClassName().contains("recto")) { System.out.println("   at " + e); break; }
            }
        }
    }
}
