package com.computenexus.dto;

/**
 * 登录请求体：用户名 + 密码。
 */
public class LoginRequest {

    private String username;

    private String password;

    public LoginRequest() {
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }
}
