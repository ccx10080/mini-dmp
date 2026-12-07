package com.minidmp.datasource.model;

import jakarta.validation.constraints.NotBlank;

public class DatasourceRequest {

    @NotBlank(message = "code 不能为空")
    private String code;

    @NotBlank(message = "name 不能为空")
    private String name;

    @NotBlank(message = "engineType 不能为空（duckdb / postgres / mysql / h2）")
    private String engineType;

    @NotBlank(message = "jdbcUrl 不能为空")
    private String jdbcUrl;

    private String username;
    private String password;
    private String driverClassName;
    private String env = "prod";
    private String owner = "admin";
    private String accessMode = "READ_WRITE";

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getEngineType() { return engineType; }
    public void setEngineType(String engineType) { this.engineType = engineType; }

    public String getJdbcUrl() { return jdbcUrl; }
    public void setJdbcUrl(String jdbcUrl) { this.jdbcUrl = jdbcUrl; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    public String getDriverClassName() { return driverClassName; }
    public void setDriverClassName(String driverClassName) { this.driverClassName = driverClassName; }

    public String getEnv() { return env; }
    public void setEnv(String env) { this.env = env; }

    public String getOwner() { return owner; }
    public void setOwner(String owner) { this.owner = owner; }

    public String getAccessMode() { return accessMode; }
    public void setAccessMode(String accessMode) { this.accessMode = accessMode; }
}
