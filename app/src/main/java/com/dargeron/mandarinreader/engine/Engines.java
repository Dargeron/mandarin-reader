package com.dargeron.mandarinreader.engine;

import com.dargeron.mandarinreader.engine.EngineSpec.Protocol;
import com.dargeron.mandarinreader.engine.EngineSpec.Reset;

import java.util.List;

/**
 * The engines on offer, in the order they are tried when one runs out. The limits come from each
 * provider's documentation as of December 2026 and are only a first guess; see README, "Engines".
 */
public final class Engines {
    public static final String DEVICE = "device";
    public static final String CUSTOM = "custom";
    private static final String GEMINI = "https://generativelanguage.googleapis.com/v1beta";

    private static final List<EngineSpec> ALL = List.of(
            new EngineSpec("gemini-lite", "Gemini 3.5 Flash-Lite", Protocol.GEMINI, "gemini", GEMINI,
                    "gemini-3.5-flash-lite", "{\"thinkingLevel\":\"MINIMAL\"}",
                    120, 6, 10, 250_000, 500, Reset.MIDNIGHT_PACIFIC, true),
            new EngineSpec("gemini", "Gemini 3.8 Flash", Protocol.GEMINI, "gemini", GEMINI,
                    "gemini-3.8-flash", "{\"thinkingLevel\":\"LOW\"}",
                    150, 3, 5, 250_000, 20, Reset.MIDNIGHT_PACIFIC, true),
            new EngineSpec("mistral", "Mistral Small", Protocol.CHAT, "mistral", "https://api.mistral.ai/v1",
                    "mistral-small-latest", "{\"temperature\":0.2}",
                    80, 3, 50, 500_000, 0, Reset.ROLLING, true),
            new EngineSpec("groq", "Qwen 3.8 27B on Groq", Protocol.CHAT, "groq", "https://api.groq.com/openai/v1",
                    "qwen/qwen3.8-27b", "{\"reasoning_effort\":\"none\",\"temperature\":0.2}",
                    60, 2, 10, 8_000, 100, Reset.ROLLING, true),
            new EngineSpec("cloudflare", "Gemma 4 26B on Cloudflare", Protocol.CHAT, "cloudflare",
                    "https://api.cloudflare.com/client/v4/accounts/{account}/ai/v1", "@cf/google/gemma-4-26b-a4b-it",
                    "{\"chat_template_kwargs\":{\"enable_thinking\":false},\"temperature\":0.2}",
                    80, 3, 0, 0, 0, Reset.MIDNIGHT_UTC, true),
            new EngineSpec("zhipu", "GLM-4.7-Flash from Zhipu", Protocol.CHAT, "zhipu",
                    "https://open.bigmodel.cn/api/paas/v4", "glm-4.7-flash",
                    "{\"thinking\":{\"type\":\"disabled\"},\"temperature\":0.2}",
                    80, 1, 0, 0, 0, Reset.ROLLING, true),
            new EngineSpec("openrouter", "GLM 5.3 on OpenRouter", Protocol.CHAT, "openrouter",
                    "https://openrouter.ai/api/v1", "z-ai/glm-5.3:free",
                    "{\"reasoning\":{\"enabled\":false},\"temperature\":0.2}",
                    120, 2, 20, 0, 50, Reset.MIDNIGHT_UTC, true),
            new EngineSpec("luna", "OpenAI GPT-6 Luna", Protocol.CHAT, "luna", "https://api.openai.com/v1",
                    "gpt-6-luna", "{\"reasoning_effort\":\"none\",\"store\":false}",
                    50, 8, 2_000, 1_000_000, 0, Reset.ROLLING, false),
            new EngineSpec(CUSTOM, "Your own endpoint", Protocol.CHAT, CUSTOM, "", "", "{}",
                    60, 2, 0, 0, 0, Reset.ROLLING, false),
            new EngineSpec(DEVICE, "On this device", Protocol.DEVICE, "", "", "", "{}",
                    24, 1, 0, 0, 0, Reset.ROLLING, true));

    private Engines() {}

    public static List<EngineSpec> all() {
        return ALL;
    }

    public static EngineSpec get(String id) {
        for (EngineSpec spec : ALL) {
            if (spec.id().equals(id)) return spec;
        }
        return null;
    }
}
