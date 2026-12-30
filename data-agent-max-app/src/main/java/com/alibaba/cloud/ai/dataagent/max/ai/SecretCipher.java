/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

/** Replaceable secret-at-rest boundary. */
public interface SecretCipher {

    String encrypt(String plainText);

    String decrypt(String cipherText);

}
