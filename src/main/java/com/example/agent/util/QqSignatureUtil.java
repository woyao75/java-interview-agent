package com.example.agent.util;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.SecureRandomSpi;
import java.security.Signature;
import java.security.spec.NamedParameterSpec;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;

@Component
public class QqSignatureUtil {
    private final ConcurrentMap<String, KeyPair> keyPairs = new ConcurrentHashMap<>();

    public String sign(String botSecret, byte[] message) {
        validateSecret(botSecret);
        Objects.requireNonNull(message, "签名消息不能为空");
        try {
            Signature signature = Signature.getInstance("Ed25519", "SunEC");
            signature.initSign(keys(botSecret).getPrivate());
            signature.update(message);
            return HexFormat.of().formatHex(signature.sign());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Java 17 SunEC Ed25519 签名失败", ex);
        }
    }

    public boolean verify(String botSecret, byte[] message, String signatureHex) {
        if (botSecret == null || botSecret.isBlank() || message == null || signatureHex == null
                || signatureHex.length() != 128 || !signatureHex.matches("[0-9a-fA-F]{128}")) {
            return false;
        }
        try {
            byte[] bytes = HexFormat.of().parseHex(signatureHex);
            Signature signature = Signature.getInstance("Ed25519", "SunEC");
            signature.initVerify(keys(botSecret).getPublic());
            signature.update(message);
            return signature.verify(bytes);
        } catch (GeneralSecurityException | RuntimeException ex) {
            // 非法签名、非规范编码和参数错误均不能变成 Webhook 500。
            return false;
        }
    }

    private KeyPair keys(String secret) {
        return keyPairs.computeIfAbsent(secret, this::createKeys);
    }

    private KeyPair createKeys(String secret) {
        byte[] utf8 = secret.getBytes(StandardCharsets.UTF_8);
        byte[] seed = new byte[32];
        for (int index = 0; index < seed.length; index++) {
            seed[index] = utf8[index % utf8.length];
        }
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519", "SunEC");
            SeedRandom source = new SeedRandom(seed);
            generator.initialize(NamedParameterSpec.ED25519, source);
            KeyPair pair = generator.generateKeyPair();
            source.assertConsumed();
            return pair;
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("无法按 QQ 协议构造 SunEC Ed25519 密钥", ex);
        } finally {
            Arrays.fill(seed, (byte) 0);
            Arrays.fill(utf8, (byte) 0);
        }
    }

    private void validateSecret(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("BotSecret 不能为空");
        }
    }

    // 固定源仅供协议规定的密钥构造，不能用于其他随机数用途。
    private static final class SeedRandom extends SecureRandom {
        private final SeedSource source;

        private SeedRandom(byte[] seed) {
            this(new SeedSource(seed));
        }

        private SeedRandom(SeedSource source) {
            super(source, null);
            this.source = source;
        }

        private void assertConsumed() {
            if (!source.consumed) {
                throw new IllegalStateException("SunEC 未消费预期的 32 字节 seed");
            }
        }
    }

    private static final class SeedSource extends SecureRandomSpi {
        private final byte[] seed;
        private boolean consumed;

        private SeedSource(byte[] seed) {
            this.seed = seed.clone();
        }

        @Override
        protected void engineSetSeed(byte[] ignored) {
            throw new IllegalStateException("协议固定字节源不允许重新播种");
        }

        @Override
        protected void engineNextBytes(byte[] bytes) {
            if (consumed || bytes.length != 32) {
                throw new IllegalStateException("SunEC 的随机读取行为与预期不符");
            }
            System.arraycopy(seed, 0, bytes, 0, seed.length);
            consumed = true;
            Arrays.fill(seed, (byte) 0);
        }

        @Override
        protected byte[] engineGenerateSeed(int numBytes) {
            throw new IllegalStateException("协议固定字节源不能用于生成其他随机种子");
        }
    }
}
