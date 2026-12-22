package com.goodybox.sync.relay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.goodybox.sync.auth.AuthService;
import com.goodybox.sync.auth.dto.AuthResponse;
import com.goodybox.sync.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RelayAndCipherApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private AuthService authService;
    @Autowired private AppProperties appProperties;

    private final ObjectMapper om = new ObjectMapper();
    private String mobileToken;
    private String desktopToken;

    @BeforeEach
    void setUp() {
        appProperties.setInvites("relay-inv");
        try {
            AuthResponse m = authService.register("relay_user", "Pass123456!", "relay-inv", "android-phone");
            mobileToken = m.token();
        } catch (Exception ignored) {
            mobileToken = authService.login("relay_user", "Pass123456!", "android-phone").token();
        }
        desktopToken = authService.login("relay_user", "Pass123456!", "win-desktop").token();
        appProperties.setInvites("");
    }

    @Test
    void syncItemCipherRoundTrip() throws Exception {
        String pushBody = """
                {"items":[{
                  "uuid":"e2ee-item-1",
                  "type":"todo",
                  "date":"2026-12-21",
                  "title":"",
                  "desc":"",
                  "text":"",
                  "done":false,
                  "time":"",
                  "remindMinutes":-1,
                  "cipher":"gb1:QUFBQUFBQUFBQUFBQ0lQSEVS",
                  "deleted":false,
                  "updated_at":1797864000000
                }]}
                """;
        mockMvc.perform(post("/api/v1/sync/push")
                        .header("Authorization", "Bearer " + mobileToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pushBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied[0]", is(true)));

        mockMvc.perform(get("/api/v1/sync/pull?cursor=0")
                        .header("Authorization", "Bearer " + desktopToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changes[0].uuid", is("e2ee-item-1")))
                .andExpect(jsonPath("$.changes[0].title", is("")))
                .andExpect(jsonPath("$.changes[0].cipher", is("gb1:QUFBQUFBQUFBQUFBQ0lQSEVS")));
    }

    @Test
    void mobileToDesktopRelayLifecycle() throws Exception {
        // 1. 手机提交加密远程指令
        MvcResult created = mockMvc.perform(post("/api/v1/relay/jobs")
                        .header("Authorization", "Bearer " + mobileToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"id":"job-test-001","payload":"gb1:ZW5jcnlwdGVkLWNtZA==","encrypted":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("pending")))
                .andExpect(jsonPath("$.encrypted", is(true)))
                .andReturn();
        JsonNode node = om.readTree(created.getResponse().getContentAsString());
        String jobId = node.get("id").asText();

        // 2. 桌面拉取待执行任务
        mockMvc.perform(get("/api/v1/relay/pending")
                        .header("Authorization", "Bearer " + desktopToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].id", is(jobId)));

        // 3. 桌面原子认领（二次认领返回 409 防重复执行；POST 需带 {} 体以通过 BodyLimitFilter）
        mockMvc.perform(post("/api/v1/relay/jobs/" + jobId + "/claim")
                        .header("Authorization", "Bearer " + desktopToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("running")));
        mockMvc.perform(post("/api/v1/relay/jobs/" + jobId + "/claim")
                        .header("Authorization", "Bearer " + desktopToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict());

        // 4. 桌面回传加密结果
        mockMvc.perform(post("/api/v1/relay/jobs/" + jobId + "/result")
                        .header("Authorization", "Bearer " + desktopToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status":"done","payload":"gb1:ZW5jcnlwdGVkLXJlcGx5","encrypted":true,"error":""}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("done")))
                .andExpect(jsonPath("$.resultPayload", is("gb1:ZW5jcnlwdGVkLXJlcGx5")));

        // 5. 手机拉取历史见到已完成结果
        mockMvc.perform(get("/api/v1/relay/jobs")
                        .header("Authorization", "Bearer " + mobileToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].status", is("done")));
    }

    @Test
    void desktopNoticePushesDoneEncryptedItemToMobileWithoutPending() throws Exception {
        mockMvc.perform(post("/api/v1/relay/notice")
                        .header("Authorization", "Bearer " + desktopToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"id":"desk-notice-01","titlePayload":"gb1:VElUTEU=","bodyPayload":"gb1:Qk9EWQ==","encrypted":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is("desk-notice-01")))
                .andExpect(jsonPath("$.status", is("done")))
                .andExpect(jsonPath("$.encrypted", is(true)));

        // 不进入桌面 pending 队列，但手机拉取可见
        mockMvc.perform(get("/api/v1/relay/pending")
                        .header("Authorization", "Bearer " + desktopToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs.length()", is(0)));

        mockMvc.perform(get("/api/v1/relay/jobs")
                        .header("Authorization", "Bearer " + mobileToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[0].id", is("desk-notice-01")))
                .andExpect(jsonPath("$.jobs[0].resultPayload", is("gb1:Qk9EWQ==")));
    }
}
