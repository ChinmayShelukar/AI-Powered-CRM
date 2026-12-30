package com.cortexcrm.ai;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class ClaudeClient {

    private static final Logger log = LoggerFactory.getLogger(ClaudeClient.class);

    private final ClaudeProperties props;
    private RestClient client;

    private RestClient http() {
        if (client == null) {
            RestClient.Builder b = RestClient.builder()
                    .baseUrl(props.baseUrl() != null ? props.baseUrl() : "https://api.anthropic.com")
                    .defaultHeader("content-type", MediaType.APPLICATION_JSON_VALUE);
            if (props.openAiCompatible()) {
                b.defaultHeader("Authorization", "Bearer " + props.key());
            } else {
                b.defaultHeader("x-api-key", props.key())
                 .defaultHeader("anthropic-version", "2023-06-01");
            }
            client = b.build();
        }
        return client;
    }

    /** Throws 503 when no key is set. Call before any other AI work (e.g. Redis rate limiting). */
    public void requireConfigured() {
        if (!props.configured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "AI is not configured (set CLAUDE_API_KEY env var)");
        }
    }

    public String complete(String systemPrompt, List<Message> messages, int maxTokens) {
        requireConfigured();
        return props.openAiCompatible()
                ? completeOpenAi(systemPrompt, messages, maxTokens)
                : completeAnthropic(systemPrompt, messages, maxTokens);
    }

    private String completeOpenAi(String systemPrompt, List<Message> messages, int maxTokens) {
        List<Map<String, String>> msgs = new ArrayList<>();
        msgs.add(Map.of("role", "system", "content", systemPrompt));
        messages.forEach(m -> msgs.add(Map.of("role", m.role(), "content", m.content())));

        Map<String, Object> body = new HashMap<>();
        body.put("model", props.model());
        body.put("messages", msgs);
        body.put("temperature", 0);
        if (props.reasoningEffort() != null && !props.reasoningEffort().isBlank()) {
            // Reasoning models spend completion tokens on hidden reasoning; leave headroom.
            body.put("reasoning_effort", props.reasoningEffort());
            body.put("include_reasoning", false);
            body.put("max_completion_tokens", maxTokens + 2048);
        } else {
            body.put("max_completion_tokens", maxTokens);
        }

        long start = System.currentTimeMillis();
        try {
            OpenAiResponse response = http().post()
                    .uri("/v1/chat/completions")
                    .body(body)
                    .retrieve()
                    .body(OpenAiResponse.class);
            if (response == null || response.choices == null || response.choices.isEmpty()
                    || response.choices.get(0).message == null
                    || response.choices.get(0).message.content == null
                    || response.choices.get(0).message.content.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Empty response from AI provider");
            }
            if (response.usage != null) {
                log.info("[LLM] {}ms in={} out={}", System.currentTimeMillis() - start,
                        response.usage.prompt_tokens, response.usage.completion_tokens);
            }
            return response.choices.get(0).message.content;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (HttpClientErrorException.TooManyRequests e) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "AI provider rate limit reached — try again in a minute");
        } catch (Exception e) {
            log.error("AI provider call failed", e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "AI provider error");
        }
    }

    private String completeAnthropic(String systemPrompt, List<Message> messages, int maxTokens) {
        Map<String, Object> body = Map.of(
                "model", props.model(),
                "max_tokens", maxTokens,
                "system", systemPrompt,
                "messages", messages.stream().map(m -> Map.of("role", m.role(), "content", m.content())).toList()
        );

        long start = System.currentTimeMillis();
        try {
            ClaudeResponse response = http().post()
                    .uri("/v1/messages")
                    .body(body)
                    .retrieve()
                    .body(ClaudeResponse.class);

            long elapsed = System.currentTimeMillis() - start;
            if (response == null || response.content == null || response.content.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Empty response from Claude");
            }
            String text = response.content.get(0).text;
            if (response.usage != null) {
                log.info("[CLAUDE] {}ms in={} out={} cached={}",
                        elapsed, response.usage.input_tokens, response.usage.output_tokens,
                        response.usage.cache_read_input_tokens);
            }
            return text;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("Claude API call failed", e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "AI provider error");
        }
    }

    public record Message(String role, String content) {
        public static Message user(String text) { return new Message("user", text); }
        public static Message assistant(String text) { return new Message("assistant", text); }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class OpenAiResponse {
        public List<Choice> choices;
        public OpenAiUsage usage;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class Choice {
        public ChoiceMessage message;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class ChoiceMessage {
        public String content;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class OpenAiUsage {
        public int prompt_tokens;
        public int completion_tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class ClaudeResponse {
        public List<ContentBlock> content;
        public Usage usage;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class ContentBlock {
        public String type;
        public String text;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class Usage {
        public int input_tokens;
        public int output_tokens;
        public Integer cache_read_input_tokens;
    }
}
