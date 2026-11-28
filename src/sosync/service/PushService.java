package sosync.service;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import sosync.util.Json;

/**
 * Web Push (RFC 8030 / 8291 / 8292) with no libraries: responders get an alert on their
 * phone even when the dashboard is closed, and citizens are told when help is on the way.
 * Works on Android/desktop browsers and on iPhone once the app is added to the home screen.
 */
public class PushService {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder D64 = Base64.getUrlDecoder();

    private final Store store;
    private final String subject;
    private final SecureRandom rng = new SecureRandom();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    private final ECParameterSpec p256;
    private final PrivateKey vapidPrivate;
    private final byte[] vapidPublicRaw;

    public PushService(Store store, Config cfg) {
        this.store = store;
        this.subject = cfg.get("PUSH_CONTACT", "mailto:admin@sosync.local");
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            this.p256 = ((ECPublicKey) g.generateKeyPair().getPublic()).getParams();
            // VAPID keys identify this server to push services. Generated once, kept in the database.
            String priv = store.meta("vapidPrivate"), pub = store.meta("vapidPublic");
            if (priv == null || pub == null) {
                KeyPair kp = g.generateKeyPair();
                priv = B64.encodeToString(kp.getPrivate().getEncoded());
                pub = B64.encodeToString(raw((ECPublicKey) kp.getPublic()));
                store.setMeta("vapidPrivate", priv);
                store.setMeta("vapidPublic", pub);
            }
            this.vapidPrivate = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(D64.decode(priv)));
            this.vapidPublicRaw = D64.decode(pub);
        } catch (Exception e) {
            throw new IllegalStateException("Push setup failed", e);
        }
    }

    public String publicKey() { return B64.encodeToString(vapidPublicRaw); }

    /** Fire-and-forget: notify every device subscribed to a channel ("user:4", "authority:2", "admin"). */
    public void send(String channel, String title, String body, String url, boolean urgent) {
        String payload = Json.stringify(Json.map("title", title, "body", body, "url", url, "urgent", urgent,
                "tag", url));
        for (Store.PushSub sub : store.push(channel)) {
            pool.submit(() -> deliver(sub, payload, urgent));
        }
    }

    private void deliver(Store.PushSub sub, String payload, boolean urgent) {
        try {
            byte[] body = encrypt(payload.getBytes(StandardCharsets.UTF_8), D64.decode(sub.p256dh), D64.decode(sub.auth));
            URI ep = URI.create(sub.endpoint);
            String aud = ep.getScheme() + "://" + ep.getHost() + (ep.getPort() > 0 ? ":" + ep.getPort() : "");
            HttpRequest req = HttpRequest.newBuilder(ep)
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .header("TTL", urgent ? "300" : "3600")
                    .header("Urgency", urgent ? "high" : "normal")
                    .header("Authorization", "vapid t=" + jwt(aud) + ", k=" + publicKey())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 404 || res.statusCode() == 410) store.removePush(sub.endpoint); // unsubscribed
            else if (res.statusCode() >= 300) System.err.println("[push] " + res.statusCode() + " " + res.body());
        } catch (Exception e) {
            System.err.println("[push] failed: " + e.getMessage());
        }
    }

    // --------------------------------------------------------------- RFC 8291

    private byte[] encrypt(byte[] plain, byte[] uaPublic, byte[] authSecret) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair as = g.generateKeyPair();
        byte[] salt = new byte[16];
        rng.nextBytes(salt);
        return encryptWith(p256, plain, uaPublic, authSecret, as.getPrivate(), raw((ECPublicKey) as.getPublic()), salt);
    }

    /** Deterministic core of RFC 8291 — public so it can be checked against the RFC's test vector. */
    public static byte[] encryptWith(ECParameterSpec params, byte[] plain, byte[] uaPublic, byte[] authSecret,
                                     PrivateKey asPrivate, byte[] asPublic, byte[] salt) throws Exception {
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(asPrivate);
        ka.doPhase(toPublicKey(params, uaPublic), true);
        byte[] ecdh = ka.generateSecret();

        byte[] prkKey = hmac(authSecret, ecdh);
        byte[] keyInfo = concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPublic, asPublic, new byte[]{1});
        byte[] ikm = hmac(prkKey, keyInfo);

        byte[] prk = hmac(salt, ikm);
        byte[] cek = Arrays.copyOf(hmac(prk, concat("Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), new byte[]{1})), 16);
        byte[] nonce = Arrays.copyOf(hmac(prk, concat("Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), new byte[]{1})), 12);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] cipher = c.doFinal(concat(plain, new byte[]{2})); // 0x02 = last record

        ByteBuffer out = ByteBuffer.allocate(16 + 4 + 1 + asPublic.length + cipher.length);
        out.put(salt).putInt(4096).put((byte) asPublic.length).put(asPublic).put(cipher);
        return out.array();
    }

    // --------------------------------------------------------------- RFC 8292

    private String jwt(String aud) throws Exception {
        String header = B64.encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
        long exp = System.currentTimeMillis() / 1000 + 12 * 3600;
        String claims = B64.encodeToString(Json.stringify(Json.map("aud", aud, "exp", exp, "sub", subject)).getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("SHA256withECDSAinP1363Format"); // raw r||s, as JWT needs
        s.initSign(vapidPrivate);
        s.update((header + "." + claims).getBytes(StandardCharsets.US_ASCII));
        return header + "." + claims + "." + B64.encodeToString(s.sign());
    }

    // ---------------------------------------------------------------- helpers

    private static PublicKey toPublicKey(ECParameterSpec params, byte[] raw65) throws Exception {
        if (raw65.length != 65 || raw65[0] != 4) throw new IllegalArgumentException("Bad subscription key");
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(raw65, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(raw65, 33, 65));
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), params));
    }

    public static ECParameterSpec p256() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return ((ECPublicKey) g.generateKeyPair().getPublic()).getParams();
    }

    private static byte[] raw(ECPublicKey k) {
        byte[] out = new byte[65];
        out[0] = 4;
        copy32(k.getW().getAffineX(), out, 1);
        copy32(k.getW().getAffineY(), out, 33);
        return out;
    }

    private static void copy32(BigInteger v, byte[] dst, int off) {
        byte[] b = v.toByteArray();
        int len = Math.min(b.length, 32);
        System.arraycopy(b, b.length - len, dst, off + 32 - len, len);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data);
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        return out;
    }

    /** Validate a subscription coming from the browser before storing it. */
    public static void validate(Map<String, Object> sub) {
        String ep = Json.str(sub, "endpoint");
        Map<String, Object> keys = Json.obj(sub.get("keys"));
        if (ep == null || !ep.startsWith("https://")) throw new IllegalArgumentException("Bad push endpoint");
        byte[] p = D64.decode(Json.str(keys, "p256dh"));
        byte[] a = D64.decode(Json.str(keys, "auth"));
        if (p.length != 65 || a.length != 16) throw new IllegalArgumentException("Bad push keys");
    }
}
