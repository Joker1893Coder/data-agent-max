package com.alibaba.cloud.ai.dataagent.max.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "max.security")
public class AuthProperties {

    private int sessionHours = 12;
    private boolean cookieSecure;
    private int loginMaxAttempts = 5;
    private int loginWindowMinutes = 15;

    public int sessionHours() {
        return sessionHours;
    }

    public boolean cookieSecure() {
        return cookieSecure;
    }

    public int loginMaxAttempts() {
        return loginMaxAttempts;
    }

    public int loginWindowMinutes() {
        return loginWindowMinutes;
    }

    public void setSessionHours(int sessionHours) {
        this.sessionHours = sessionHours;
    }

    public void setCookieSecure(boolean cookieSecure) {
        this.cookieSecure = cookieSecure;
    }

    public void setLoginMaxAttempts(int loginMaxAttempts) {
        this.loginMaxAttempts = loginMaxAttempts;
    }

    public void setLoginWindowMinutes(int loginWindowMinutes) {
        this.loginWindowMinutes = loginWindowMinutes;
    }

}
