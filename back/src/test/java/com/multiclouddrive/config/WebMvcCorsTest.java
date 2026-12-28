package com.multiclouddrive.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link WebMvcConfig} 动态 CORS 白名单 Web MVC 切片测试
 */
@WebMvcTest(controllers = WebMvcCorsTest.TestCorsController.class)
@Import({WebMvcConfig.class, WebMvcCorsTest.TestCorsController.class})
@TestPropertySource(properties = {
        "mcd.cors.front-port=15173",
        "mcd.cors.allowed-origins=http://demo.local:3000"
})
class WebMvcCorsTest {

    /**
     * 测试接口路径
     */
    private static final String TEST_CORS_PATH = "/api/v1/test-cors";

    /**
     * 模拟 MVC 请求执行器
     */
    @Autowired
    private MockMvc mockMvc;

    /**
     * 验证动态前端端口 15173 发起 POST 跨域请求时正常放行并返回允许来源头
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldAllowPostFromConfiguredFrontPort() throws Exception {
        mockMvc.perform(post(TEST_CORS_PATH)
                        .header(HttpHeaders.ORIGIN, "http://127.0.0.1:15173"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://127.0.0.1:15173"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
    }

    /**
     * 验证附加显式来源发起 OPTIONS 预检请求时正常放行
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldAllowPreflightFromExtraAllowedOrigin() throws Exception {
        mockMvc.perform(options(TEST_CORS_PATH)
                        .header(HttpHeaders.ORIGIN, "http://demo.local:3000")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://demo.local:3000"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
    }

    /**
     * 验证未在白名单中的来源仍被 CORS 拦截并返回 403
     *
     * @throws Exception MockMvc 执行异常
     */
    @Test
    void shouldRejectPostFromUnlistedOriginWith403() throws Exception {
        mockMvc.perform(post(TEST_CORS_PATH)
                        .header(HttpHeaders.ORIGIN, "http://evil.example:9999"))
                .andExpect(status().isForbidden());
    }

    /**
     * 仅用于验证跨域过滤规则的测试控制器
     */
    @RestController
    static class TestCorsController {

        /**
         * 返回空成功响应以验证 CORS 放行
         *
         * @return 固定成功文本
         */
        @PostMapping(TEST_CORS_PATH)
        public String echo() {
            return "ok";
        }
    }
}
