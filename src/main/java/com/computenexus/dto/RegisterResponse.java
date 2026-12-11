package com.computenexus.dto;

/**
 * 注册成功响应体：仅包含账号公开字段（编号、用户名）。
 * 不包含密码、盐或哈希。
 */
public class RegisterResponse {

    private final Long id;

    private final String username;

    public RegisterResponse(Long id, String username) {
        this.id = id;
        this.username = username;
    }

    public Long getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }
}
