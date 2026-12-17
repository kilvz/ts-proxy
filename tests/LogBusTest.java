import com.tsproxy.app.LogBus;
import java.io.File;
import java.nio.file.Files;
public class LogBusTest {
    public static void main(String[] a) throws Exception {
        File f = File.createTempFile("tsproxy-log", ".txt"); f.delete();
        LogBus.init(f);
        for (int i = 0; i < 500; i++) LogBus.log("[fwd] 20000 connection from /127.0.0.1:" + (40000+i) + " test line padding padding padding");
        String tail = LogBus.snapshotTail(150);
        int lines = tail.split("\n").length;
        System.out.println("tail lines=" + lines + " chars=" + tail.length());
        if (lines > 152) throw new AssertionError("tail too long");
        if (!tail.contains("40499")) throw new AssertionError("last line missing");
        if (tail.contains("40000 ")) throw new AssertionError("old line not trimmed from tail");
        String disk = new String(Files.readAllBytes(f.toPath()), "UTF-8");
        System.out.println("disk chars=" + disk.length());
        if (!disk.contains("40499")) throw new AssertionError("not persisted");
        LogBus.clear();
        if (!LogBus.snapshot().contains("log cleared")) throw new AssertionError("clear");
        System.out.println("LOGBUS_TEST_OK");
    }
}
