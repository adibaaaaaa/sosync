import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPrivateKeySpec;
import java.util.Base64;
import sosync.service.PushService;

/**
 * Checks SOSync's Web Push encryption against the worked example in RFC 8291, Appendix A.
 * Run after building: java -cp out tools/PushVectorTest.java
 */
public class PushVectorTest {
    public static void main(String[] a) throws Exception {
        var d = Base64.getUrlDecoder();
        byte[] plain = "When I grow up, I want to be a watermelon".getBytes(StandardCharsets.UTF_8);
        byte[] auth = d.decode("BTBZMqHH6r4Tts7J_aSIgg");
        byte[] uaPublic = d.decode("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4");
        byte[] asPrivRaw = d.decode("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw");
        byte[] asPublic = d.decode("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
        byte[] salt = d.decode("DGv6ra1nlYgDCS1FRnbzlw");
        String expected = "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN";

        ECParameterSpec p = PushService.p256();
        PrivateKey asPriv = KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(new BigInteger(1, asPrivRaw), p));
        byte[] out = PushService.encryptWith(p, plain, uaPublic, auth, asPriv, asPublic, salt);
        String got = Base64.getUrlEncoder().withoutPadding().encodeToString(out);
        System.out.println(got.equals(expected) ? "PASS: matches RFC 8291 Appendix A" : "FAIL\n got " + got + "\n exp " + expected);
        if (!got.equals(expected)) System.exit(1);
    }
}
