package com.cortexcrm.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * LLM settings. provider = "anthropic" (Messages API, default) or "openai"
 * (any OpenAI-compatible chat-completions API, e.g. Groq free tier).
 * reasoningEffort is only sent for openai provider when set (Groq gpt-oss models).
 */
@ConfigurationProperties(prefix = "claude.api")
public record ClaudeProperties(
        String key,
        String model,
        String baseUrl,
        String provider,
        String reasoningEffort
) {
    public boolean openAiCompatible() {
        return "openai".equalsIgnoreCase(provider);
    }

    public boolean configured() {
        return key != null && !key.isBlank();
    }
}
