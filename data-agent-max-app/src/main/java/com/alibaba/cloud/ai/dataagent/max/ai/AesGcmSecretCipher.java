/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** AES-256-GCM with a fresh 96-bit IV for every value. */
@Component
public class AesGcmSecretCipher implements SecretCipher {

    public static final String MASTER_KEY_ENV = "MAX_SECRET_KEY";
    static final String DEVELOPMENT_KEY = "data-agent-max-development-only-not-for-production";

    private static final Logger LOGGER = LoggerFactory.getLogger(AesGcmSecretCipher.class);
    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public AesGcmSecretCipher() {
        this(System.getenv(MASTER_KEY_ENV));
    }

    AesGcmSecretCipher(String masterKey) {
        String effectiveKey = masterKey;
        if (effectiveKey == null || effectiveKey.isBlank()) {
            effectiveKey = DEVELOPMENT_KEY;
            LOGGER.warn("MAX_SECRET_KEY 未设置：正在使用仅限本地开发的固定 AES-GCM 主密钥，生产环境必须配置独立主密钥！");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(effectiveKey.getBytes(StandardCharsets.UTF_8));
            this.key = new SecretKeySpec(digest, "AES");
        }
        catch (GeneralSecurityException exception) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", exception);
        }
    }

    @Override
    public String encrypt(String plainText) {
        if (plainText == null || plainText.isBlank()) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + encrypted.length)
                    .put(iv).put(encrypted).array());
        }
        catch (GeneralSecurityException exception) {
            throw new IllegalStateException("无法加密模型密钥", exception);
        }
    }

    @Override
    public String decrypt(String cipherText) {
        if (cipherText == null || cipherText.isBlank()) {
            return null;
        }
        try {
            if (!cipherText.startsWith(PREFIX)) {
                throw new IllegalStateException("模型密钥格式无效，请由管理员重新保存密钥");
            }
            byte[] payload = Base64.getDecoder().decode(cipherText.substring(PREFIX.length()));
            if (payload.length <= IV_BYTES) {
                throw new IllegalStateException("模型密钥格式无效，请由管理员重新保存密钥");
            }
            byte[] iv = new byte[IV_BYTES];
            byte[] encrypted = new byte[payload.length - IV_BYTES];
            System.arraycopy(payload, 0, iv, 0, iv.length);
            System.arraycopy(payload, iv.length, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        }
        catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("模型密钥无法解密，请检查 MAX_SECRET_KEY 或重新保存密钥", exception);
        }
    }

}
