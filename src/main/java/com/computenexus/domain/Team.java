package com.computenexus.domain;

import org.springframework.data.annotation.Id;

/**
 * 团队聚合根（Spring Data JDBC 实体）。
 * 团队编号即持久化生成的主键 id，是该记录唯一的业务标识。
 * 团队负责人身份属于具体团队，落在 {@code ownerAccountId}；账号实体不持有全局负责人标记。
 */
public class Team {

    @Id
    private Long id;

    private String name;

    private Long ownerAccountId;

    private boolean simulatedBusinessData;

    public Team() {
    }

    public Team(String name, Long ownerAccountId) {
        this.name = name;
        this.ownerAccountId = ownerAccountId;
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

    public Long getOwnerAccountId() {
        return ownerAccountId;
    }

    public void setOwnerAccountId(Long ownerAccountId) {
        this.ownerAccountId = ownerAccountId;
    }

    public boolean isSimulatedBusinessData() {
        return simulatedBusinessData;
    }

    public void setSimulatedBusinessData(boolean simulatedBusinessData) {
        this.simulatedBusinessData = simulatedBusinessData;
    }
}
