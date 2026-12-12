package com.computenexus.dto;

/**
 * 直接添加团队成员请求体：只按唯一用户名定位已注册账号，不接受账号编号。
 */
public class AddMemberRequest {

    private String username;

    public AddMemberRequest() {
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }
}
