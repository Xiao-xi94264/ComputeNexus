package com.computenexus.dto;

/**
 * 账号公开信息响应体：只包含编号与用户名，供登录成功与当前身份读取复用。
 * 不包含密码、盐或哈希，也不包含任何会话凭据。
 */
public class AccountResponse {

    private final Long id;

    private final String username;

    public AccountResponse(Long id, String username) {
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
