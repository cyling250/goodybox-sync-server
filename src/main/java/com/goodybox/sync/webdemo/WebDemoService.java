package com.goodybox.sync.webdemo;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.goodybox.sync.auth.Credentials;
import com.goodybox.sync.auth.LoginLogResult;
import com.goodybox.sync.auth.LoginLogService;
import com.goodybox.sync.config.AppProperties;
import com.goodybox.sync.dal.dataobject.UserDO;
import com.goodybox.sync.dal.mapper.UserMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

/**
 * 复用同步 HTTPS 端口的预埋网页展示守卫：
 * 1. 默认彻底关闭（开关文件缺失或过期 → 静默 404，不暴露任何网页或鉴权提示）；
 * 2. 开启时须通过服务器既有 SCrypt 强密码用户库（users 表）Basic Auth 校验，
 *    失败写登录审计日志并触发限速与 fail2ban 封禁；
 * 3. 返回只读演示垫片包装后的单文件控制台，零真实数据泄露、零外部网络请求。
 */
@Service
public class WebDemoService {

    /** 单次展示窗口硬上限：24 小时，防止误写永久时间戳 */
    private static final long MAX_WINDOW_MS = 24L * 60 * 60 * 1000;

    private static final String DEMO_SHIM_SCRIPT = """
            <script>
            /* GoodyBox 临时只读展示垫片：隔离本地真实接口，零敏感数据、零外部请求 */
            (() => {
              const now = Date.now();
              const DEMO_DATA = {
                "/ui/theme": {
                  mode: "dark", accent: "#c8714a", accentHover: "#d8855f",
                  accentSoft: "rgba(200,113,74,.18)", accentStrong: "#b86440",
                  accentStrongHover: "#c8714a", onAccent: "#1c1a17",
                  bg: "#1e1c19", panel: "#26231f", panelHover: "#2f2b26",
                  subtle: "#181613", line: "#36312b", divider: "#2f2a24",
                  fg: "#f0eae0", dim: "#9b9286", dim2: "#cbc3b7",
                  ctrl: "#2b2722", ctrlBorder: "#443d35", err: "#e06c64", ok: "#6bbf8a"
                },
                "/provider": {
                  id: "deepseek", baseURL: "https://api.deepseek.com/v1",
                  model: "deepseek-chat", apiKey: "", apiKeyEnv: "DEEPSEEK_API_KEY",
                  thinking: "off", contextTokens: 131072, presets: []
                },
                "/questions": { questions: [] },
                "/tasks": { tasks: [] },
                "/inbox": {
                  page: 1, pageSize: 50, total: 2,
                  items: [
                    { id: "demo-1", source: "schedule", status: "done", createdAtMs: now - 3600000,
                      text: "【展示样例】定时记录归纳：已汇总今日 4 项关键进展并归档至工作日志。" },
                    { id: "demo-2", source: "manual", status: "done", createdAtMs: now - 7200000,
                      text: "【展示样例】整理本周高优待办与日程冲突提醒。" }
                  ]
                },
                "/schedule": {
                  builtin: { digestCron: "0 */2 * * *", monthlyCron: "0 21 * * *", paused: [] },
                  custom: [
                    { id: "c1", name: "工作日早报", cron: "0 9 * * 1-5", enabled: true,
                      prompt: "汇总昨日遗留待办与今日日历安排，输出 3 条优先行动建议。" }
                  ]
                },
                "/context": {
                  stats: { windowTokens: 131072, sessionMessages: 6, compactions: 1,
                    last: { promptTokens: 4280, completionTokens: 612, tsMs: now - 180000 } },
                  messages: [
                    { index: 1, role: "user", content: "帮我整理今天的待办清单与即将到期的提醒" },
                    { index: 2, role: "assistant", content: "已为你梳理今日 3 项高优待办，并按截止时间排序。" }
                  ],
                  memoryFiles: [{ name: "MEMORY.md", bytes: 1840 }],
                  spillFiles: []
                },
                "/dream/status": {
                  enabled: false, cron: "0 3 * * *", lastRunAtMs: now - 86400000,
                  backlogChars: 4200, busy: false, latestReportBody: null
                },
                "/skills": {
                  skillsRoot: "~/.goodybox/gah/skills (演示模式只读)",
                  skills: [
                    { name: "goodybox-cli", enabled: true, description: "调用本地日历、待办、截图 OCR 与全盘搜索域工具" },
                    { name: "daily-digest", enabled: true, description: "自动提炼当日工作记录与明日行动清单" }
                  ]
                },
                "/mcp": { servers: [] },
                "/cli/tools": [
                  { name: "goodybox_calendar_list", module: "calendar", description: "查看近期日程", enabled: true },
                  { name: "goodybox_todo_list", module: "todo", description: "列出待办清单", enabled: true },
                  { name: "goodybox_todo_add", module: "todo", description: "新增待办事项", enabled: true },
                  { name: "goodybox_translate", module: "translate", description: "调用大模型划词翻译", enabled: true },
                  { name: "goodybox_search_files", module: "search", description: "全盘秒搜本地文件", enabled: true },
                  { name: "goodybox_digest_today", module: "digest", description: "生成今日工作摘要", enabled: true }
                ],
                "/usage/daily": {
                  budget: { dailyCny: 2.0 },
                  today: { usedCny: 0.18, requests: 14 },
                  days: [
                    { day: "2026-12-15", estCny: 0.12, promptTokens: 12000, cacheHitTokens: 7800 },
                    { day: "2026-12-16", estCny: 0.24, promptTokens: 21000, cacheHitTokens: 14200 },
                    { day: "2026-12-17", estCny: 0.09, promptTokens: 9000, cacheHitTokens: 6100 },
                    { day: "2026-12-18", estCny: 0.31, promptTokens: 28000, cacheHitTokens: 19600 },
                    { day: "2026-12-19", estCny: 0.15, promptTokens: 14000, cacheHitTokens: 9800 },
                    { day: "2026-12-20", estCny: 0.22, promptTokens: 19500, cacheHitTokens: 13500 },
                    { day: "2026-12-21", estCny: 0.18, promptTokens: 16200, cacheHitTokens: 11800,
                      byKind: { chat: { estCny: 0.11, requests: 9 }, "run-auto": { estCny: 0.07, requests: 5 } } }
                  ]
                },
                "/prompt": {
                  persona: "GoodyBox 管家（演示模式只读视图）——克制、清晰、隐私优先的桌面智能助手。",
                  content: "# 个性化工作习惯（演示样例）\\n- 回复简洁直接，优先给可执行结论。\\n- 每日 21:00 汇总当日进展与次日待办。"
                }
              };
              const origFetch = window.fetch.bind(window);
              window.fetch = async (input, init = {}) => {
                const url = typeof input === "string" ? input : input.url;
                const path = url.split("?")[0];
                if (path === "/chat") {
                  const enc = new TextEncoder();
                  const reply = "当前为 **HTTPS 加密临时展示模式**（只读样例环境，不暴露真实隐私数据也不消耗模型额度）。\\n\\n你可以自由切换左侧各视图、体验 `Ctrl+K` 命令面板与 CRON 实时中文翻译。";
                  const stream = new ReadableStream({
                    start(ctrl) {
                      ctrl.enqueue(enc.encode("data:" + JSON.stringify({ type: "delta", text: reply }) + "\\n\\n"));
                      ctrl.enqueue(enc.encode("data:" + JSON.stringify({ type: "done" }) + "\\n\\n"));
                      ctrl.close();
                    }
                  });
                  return new Response(stream, { status: 200, headers: { "content-type": "text/event-stream" } });
                }
                if (path === "/skill-content") {
                  return new Response(JSON.stringify({ content: "# SKILL.md（演示样例）\\n只读预览模式不暴露宿主文件系统。" }),
                    { status: 200, headers: { "content-type": "application/json" } });
                }
                if (path === "/run-events") {
                  return new Response(JSON.stringify({ events: [
                    { tsMs: now - 3600000, type: "run-started", data: { mode: "demo" } },
                    { tsMs: now - 3598000, type: "run-finished", data: { ok: true } }
                  ] }), { status: 200, headers: { "content-type": "application/json" } });
                }
                if (init.method && init.method.toUpperCase() !== "GET") {
                  return new Response(JSON.stringify({ ok: false, error: "当前为只读展示模式，已拦截写操作" }),
                    { status: 200, headers: { "content-type": "application/json" } });
                }
                if (Object.prototype.hasOwnProperty.call(DEMO_DATA, path)) {
                  return new Response(JSON.stringify(DEMO_DATA[path]),
                    { status: 200, headers: { "content-type": "application/json" } });
                }
                return origFetch(input, init);
              };
              window.EventSource = class DemoEventSource {
                constructor() {
                  setTimeout(() => { if (typeof this.onopen === "function") this.onopen(); }, 60);
                }
                close() {}
              };
            })();
            </script>
            """;

    private final AppProperties properties;
    private final UserMapper userMapper;
    private final LoginLogService loginLogService;

    public WebDemoService(AppProperties properties, UserMapper userMapper, LoginLogService loginLogService) {
        this.properties = properties;
        this.userMapper = userMapper;
        this.loginLogService = loginLogService;
    }

    /** 检查限时展示窗口当前是否开启（默认关闭；超时自动失效） */
    public boolean isDemoOpen() {
        Path html = resolveIndexHtml();
        if (html == null || !Files.isRegularFile(html)) {
            return false;
        }
        String statePathStr = properties.getWebDemoStateFile();
        if (statePathStr == null || statePathStr.isBlank()) {
            return false;
        }
        Path statePath = Path.of(statePathStr.trim());
        if (!Files.isRegularFile(statePath)) {
            return false;
        }
        try {
            String raw = Files.readString(statePath, StandardCharsets.UTF_8).trim();
            if (raw.isEmpty()) {
                return false;
            }
            long untilMs = Long.parseLong(raw);
            long now = System.currentTimeMillis();
            return untilMs > now && (untilMs - now) <= MAX_WINDOW_MS;
        } catch (IOException | NumberFormatException e) {
            return false;
        }
    }

    /** 校验 HTTP Basic 凭据（复用服务器既有 SCrypt 强密码用户库并记录审计日志） */
    public boolean verifyBasicAuth(String authHeader, String remoteIp) {
        if (authHeader == null || !authHeader.startsWith("Basic ")) {
            return false;
        }
        String decoded;
        try {
            byte[] raw = Base64.getDecoder().decode(authHeader.substring(6).trim());
            decoded = new String(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            loginLogService.record("", remoteIp, LoginLogResult.WRONG_PASSWORD);
            return false;
        }
        int colon = decoded.indexOf(':');
        if (colon <= 0) {
            loginLogService.record("", remoteIp, LoginLogResult.WRONG_PASSWORD);
            return false;
        }
        String username = decoded.substring(0, colon).trim();
        String password = decoded.substring(colon + 1);
        UserDO user = userMapper.selectOne(Wrappers.<UserDO>lambdaQuery()
                .eq(UserDO::getUsername, username));
        if (user == null || !Credentials.verifyPassword(password, user.getPassHash())) {
            loginLogService.record(username, remoteIp, LoginLogResult.WRONG_PASSWORD);
            return false;
        }
        return true;
    }

    /** 读取预埋静态页面并注入只读展示垫片（磁盘原文件保持不变） */
    public String renderDemoHtml() throws IOException {
        Path html = resolveIndexHtml();
        if (html == null || !Files.isRegularFile(html)) {
            throw new IOException("demo index.html missing");
        }
        String content = Files.readString(html, StandardCharsets.UTF_8);
        int scriptIdx = content.indexOf("<script>");
        if (scriptIdx >= 0) {
            return content.substring(0, scriptIdx) + DEMO_SHIM_SCRIPT + content.substring(scriptIdx);
        }
        return content + DEMO_SHIM_SCRIPT;
    }

    private Path resolveIndexHtml() {
        String dir = properties.getWebDemoDir();
        if (dir == null || dir.isBlank()) {
            return null;
        }
        Path root = Path.of(dir.trim()).toAbsolutePath().normalize();
        Path target = root.resolve("index.html").normalize();
        if (!target.startsWith(root)) {
            return null;
        }
        return target;
    }
}
