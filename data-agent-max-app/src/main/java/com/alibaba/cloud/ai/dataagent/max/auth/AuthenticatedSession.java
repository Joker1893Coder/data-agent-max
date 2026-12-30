package com.alibaba.cloud.ai.dataagent.max.auth;

import java.time.Instant;

/**
 * A validated session. The raw session token is deliberately not part of this type.
 */
public record AuthenticatedSession(CurrentUser user, String csrfToken, Instant expiresAt) {
}
