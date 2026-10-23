package com.example.agent.util;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class QqSignatureUtilTest {
    private static final String SECRET = "naOC0ocQE3shWLAfffVLB1rhYPG7";
    private static final String BODY = "{ \"op\": 0,\"d\": {}, \"t\": \"GATEWAY_EVENT_NAME\"}";
    private static final String EVENT_SIGNATURE =
            "2eb9983ebb8bb209e78fd095942f58e442656656e7975d01e64f9023a84b7c9642"
                    + "90fdd40e5500c33867ccfe9563b7e0b6bac0e1d42c13e787b304fd51f71102";
    private static final String HANDSHAKE_SIGNATURE =
            "87befc99c42c651b3aac0278e71ada338433ae26fcb24307bdc5ad38c1adc2d01b"
                    + "cfcadc0842edac85e85205028a1132afe09280305f13aa6909ffc2d652c706";
    private final QqSignatureUtil signatures = new QqSignatureUtil();

    // 来源：官方签名页的 secret、timestamp 与精确 body；预期值由提示词提供，
    // 经 Python cryptography 与 Java 25 独立核验。本测试必须另在 Java 17 SunEC 运行。
    // https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/interface-framework/sign.html
    @Test
    void exactOrdinaryEventMatchesIndependentVector() {
        byte[] message = bytes("1725442341" + BODY);
        assertEquals(EVENT_SIGNATURE, signatures.sign(SECRET, message));
        assertTrue(signatures.verify(SECRET, message, EVENT_SIGNATURE));
    }

    // 来源：官方 Webhook 地址验证示例；其输出与提示词的独立复核值一致。
    // https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/webhook.html
    @Test
    void handshakeMatchesOfficialVector() {
        byte[] message = bytes("1725442341Arq0D5A61EgUu4OxUvOp");
        assertEquals(HANDSHAKE_SIGNATURE, signatures.sign("DG5g3B4j9X2KOErG", message));
        assertTrue(signatures.verify("DG5g3B4j9X2KOErG", message, HANDSHAKE_SIGNATURE));
    }

    @Test
    void bodySpaceAndSingleByteChangesBreakSignature() {
        byte[] message = bytes("1725442341" + BODY);
        message[message.length - 2] ^= 1;
        assertFalse(signatures.verify(SECRET, message, EVENT_SIGNATURE));
        assertFalse(signatures.verify(SECRET, bytes("1725442341" + BODY.replace("{ ", "{")), EVENT_SIGNATURE));
    }

    @Test
    void rejectsInvalidHexLengthAndNullInputsWithoutThrowing() {
        byte[] message = bytes("test");
        for (String hex : List.of("", " ", "ab", "a".repeat(127), "a".repeat(130),
                "g".repeat(128), "f".repeat(128))) {
            assertFalse(signatures.verify(SECRET, message, hex));
        }
        assertFalse(signatures.verify(SECRET, message, null));
        assertFalse(signatures.verify(null, message, EVENT_SIGNATURE));
        assertFalse(signatures.verify("", message, EVENT_SIGNATURE));
        assertFalse(signatures.verify(" ", message, EVENT_SIGNATURE));
        assertFalse(signatures.verify(SECRET, null, EVENT_SIGNATURE));
        assertThrows(IllegalArgumentException.class, () -> signatures.sign(null, message));
        assertThrows(IllegalArgumentException.class, () -> signatures.sign("", message));
        assertThrows(IllegalArgumentException.class, () -> signatures.sign(" ", message));
    }

    @Test
    void repeatsUtf8BytesRatherThanCharacters() {
        // “中”的 UTF-8 为 e4 b8 ad；32 字节截断位置落在字符内部，不能按字符截断。
        byte[] seed = new byte[32];
        byte[] pattern = bytes("中");
        for (int index = 0; index < seed.length; index++) {
            seed[index] = pattern[index % pattern.length];
        }
        try {
            java.security.KeyFactory factory = java.security.KeyFactory.getInstance("Ed25519", "SunEC");
            java.security.PrivateKey key = factory.generatePrivate(
                    new java.security.spec.EdECPrivateKeySpec(java.security.spec.NamedParameterSpec.ED25519, seed));
            java.security.Signature signer = java.security.Signature.getInstance("Ed25519", "SunEC");
            signer.initSign(key);
            signer.update(bytes("unicode"));
            assertEquals(java.util.HexFormat.of().formatHex(signer.sign()),
                    signatures.sign("中", bytes("unicode")));
        } catch (java.security.GeneralSecurityException ex) {
            fail(ex);
        }
    }

    @Test
    void cachedKeysAreSafeWithSeparateSignersPerCall() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            List<Callable<String>> calls = new ArrayList<>();
            for (int index = 0; index < 12; index++) {
                calls.add(() -> signatures.sign(SECRET, bytes("1725442341" + BODY)));
            }
            for (Future<String> result : executor.invokeAll(calls)) {
                assertEquals(EVENT_SIGNATURE, result.get());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
