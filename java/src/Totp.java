import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Local, interoperable TOTP. Parameters match the original calculator. */
final class Totp {
    static final long PERIOD = 30_000L;
    static final String DEMO = "JBSWY3DPEHPK3PXP";
    private final Mac mac;
    final boolean mismatch;

    Totp(String text) {
        String value = text.strip();
        boolean warn = false;
        if (value.regionMatches(true, 0, "otpauth://", 0, 10)) {
            String secret = null;
            try {
                URI u = URI.create(value.replace(" ", "%20"));
                warn = !"totp".equalsIgnoreCase(u.getHost());
                String query = u.getRawQuery();
                if (query != null) for (String part : query.split("&")) {
                    int i = part.indexOf('=');
                    if (i < 0) continue;
                    String k = URLDecoder.decode(part.substring(0,i), StandardCharsets.UTF_8);
                    String v = URLDecoder.decode(part.substring(i+1), StandardCharsets.UTF_8);
                    switch (k) {
                        case "secret" -> { if (secret == null) secret = v; }
                        case "digits" -> warn |= !v.isEmpty() && !v.equals("6");
                        case "period" -> warn |= !v.isEmpty() && !v.equals("30");
                        case "algorithm" -> warn |= !v.isEmpty() && !"SHA1".equalsIgnoreCase(v.replace("-",""));
                    }
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("无法解析 otpauth:// 链接，请检查格式。");
            }
            if (secret == null || secret.isBlank())
                throw new IllegalArgumentException("链接中缺少 secret 密钥。");
            value = secret;
        }
        mismatch = warn;
        String norm = value.toUpperCase(Locale.ROOT).replaceAll("(?U)[\\s=\\-\\uFEFF]", "");
        if (norm.length() > 65536) throw new IllegalArgumentException("密钥过长，请检查内容。");
        byte[] bytes = new byte[norm.length()*5/8];
        int pos=0, bits=0, acc=0;
        try {
            for (int i=0; i<norm.length(); i++) {
                int digit = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(norm.charAt(i));
                if (digit < 0) throw new IllegalArgumentException("密钥只能包含字母 A–Z 和数字 2–7，可用空格或连字符分隔。");
                acc = (acc<<5) | digit;
                bits += 5;
                if (bits>=8) {
                    bits -= 8;
                    bytes[pos++] = (byte)(acc>>>bits);
                    acc &= (1<<bits)-1;
                }
            }
            if (bytes.length == 0) throw new IllegalArgumentException("请填写完整的 Base32 密钥。");
            mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(bytes, "HmacSHA1"));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("无法调用系统加密组件。", e);
        } finally { Arrays.fill(bytes, (byte)0); }
    }

    // RFC 6238 / RFC 4226, big-endian 64-bit time step and dynamic truncation.
    String code(long millis) {
        byte[] digest = mac.doFinal(ByteBuffer.allocate(8).putLong(millis / PERIOD).array());
        int off = digest[digest.length-1] & 15;
        int number = ByteBuffer.wrap(digest).getInt(off) & 0x7fffffff;
        Arrays.fill(digest, (byte)0);
        return Integer.toString(1_000_000 + number % 1_000_000).substring(1);
    }
}
