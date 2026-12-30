/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AesGcmSecretCipherTest {

    @Test
    void roundTripsWithRandomIvAndDetectsTampering() {
        AesGcmSecretCipher cipher = new AesGcmSecretCipher("unit-test-master-key");
        String first = cipher.encrypt("secret-value");
        String second = cipher.encrypt("secret-value");
        assertNotEquals(first, second);
        assertEquals("secret-value", cipher.decrypt(first));
        assertEquals("secret-value", cipher.decrypt(second));

        String tampered = first.substring(0, first.length() - 2) + "xx";
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(tampered));
        assertThrows(IllegalStateException.class,
                () -> new AesGcmSecretCipher("another-key").decrypt(first));
    }

}
