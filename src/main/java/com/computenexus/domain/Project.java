package com.computenexus.domain;

import org.springframework.data.annotation.Id;

/**
 * 项目（Spring Data JDBC 实体）。
 * 项目是所属团队内归集算力申请和算力费用的管理范围，团队归属落在 {@code teamId}。
 * V5 迁移才引入团队归属，因此该字段允许为空，以兼容 V1 只写项目名称的历史数据。
 */
public class Project {

    @Id
    private Long id;

    private String name;

    private Long teamId;

    public Project() {
    }

    public Project(String name, Long teamId) {
        this.name = name;
        this.teamId = teamId;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Long getTeamId() {
        return teamId;
    }

    public void setTeamId(Long teamId) {
        this.teamId = teamId;
    }
}
