package com.computenexus.domain;

import org.springframework.data.annotation.Id;

/**
 * 账号聚合根（Spring Data JDBC 实体）。
 * 仅暴露公开字段：编号与用户名；密码哈希仅落库，不进入任何响应或日志。
 */
public class Account {

    @Id
    private Long id;

    private String username;

    private String passwordHash;

    /**
     * 管理员标记，默认 false。只表示数据维护权限，不授予任何团队的负责人权限。
     * 列名由字段名派生为 is_admin。
     */
    private boolean isAdmin;

    public Account() {
    }

    public Account(String username, String passwordHash) {
        this.username = username;
        this.passwordHash = passwordHash;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public boolean isAdmin() {
        return isAdmin;
    }

    public void setAdmin(boolean admin) {
        this.isAdmin = admin;
    }
}
