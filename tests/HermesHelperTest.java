import com.tsproxy.app.HermesHelper;
import java.util.concurrent.*;
// Desktop simulation test: local sshd + SOCKS5 + fake ~/.hermes/.env token.
// Usage: HermesHelperTest <sshPort> <proxyPort> <user> <password> <expectTokenOrERROR>
public class HermesHelperTest {
    public static void main(String[] a) throws Exception {
        final CountDownLatch done = new CountDownLatch(1);
        final String[] result = {""};
        HermesHelper.fetch("127.0.0.1", Integer.parseInt(a[0]), Integer.parseInt(a[1]),
            a[2], a[3].toCharArray(), 9120, false, "",
            new HermesHelper.HostKeyConfirm() {
                public boolean confirm(String fp, String prompt) {
                    System.out.println("HOSTKEY-CONFIRM " + fp); return true;
                }},
            new HermesHelper.Callback() {
                public void onStatus(String s) { System.out.println("STATUS " + s); }
                public void onResult(String token, boolean serve, String fp) {
                    result[0] = "TOKEN=" + token + " serve=" + serve; done.countDown();
                }
                public void onError(String m) { result[0] = "ERROR=" + m; done.countDown(); }
            });
        if (!done.await(40, TimeUnit.SECONDS)) { System.out.println("FAIL timeout"); System.exit(2); }
        System.out.println(result[0]);
        boolean ok = a[4].equals("ERROR") ? result[0].startsWith("ERROR=")
                                           : result[0].equals("TOKEN=" + a[4] + " serve=true");
        System.out.println(ok ? "PASS" : "FAIL expected " + a[4]);
        System.exit(ok ? 0 : 1);
    }
}
