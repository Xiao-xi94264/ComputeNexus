package com.computenexus.support;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 测试共用的账号与会话夹具：通过真实 HTTP 注册与登录，返回容器签发的会话编号。
 *
 * <p>身份一律来自真实登录，测试中不伪造会话。口令只存在于测试进程内，不写入配置文件或仓库。
 */
public final class AccountSessionFixture {

    /** 测试账号口令。只用于测试进程内的注册与登录。 */
    private static final String PASSWORD = "S3cret!Pass";

    private final int port;

    private final ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    public AccountSessionFixture(int port, ObjectMapper objectMapper) {
        this.port = port;
        this.objectMapper = objectMapper;
    }

    /**
     * 注册账号并返回账号编号。
     */
    public Long register(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/register")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(201);
        return objectMapper.readTree(response.body()).path("data").path("id").asLong();
    }

    /**
     * 用真实账号登录，返回容器签发的会话编号。
     */
    public String login(String username) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/api/v1/auth/login")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        String sessionId = sessionIdOf(response);
        assertThat(sessionId).isNotBlank();
        return sessionId;
    }

    /**
     * 从响应头中取出容器签发的会话编号。
     */
    public static String sessionIdOf(HttpResponse<String> response) {
        List<String> setCookies = response.headers().allValues("set-cookie");
        for (String cookie : setCookies) {
            if (cookie.startsWith("JSESSIONID=")) {
                String value = cookie.substring("JSESSIONID=".length());
                int separator = value.indexOf(';');
                return separator < 0 ? value : value.substring(0, separator);
            }
        }
        return null;
    }

    /**
     * 拼接本次测试所用端口的请求地址。
     */
    public String url(String path) {
        return "http://localhost:" + port + path;
    }
}
