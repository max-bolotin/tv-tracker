package com.tvtracker.match;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class MatchProviderChainTemperatureTest {
    @Test
    void defaultConfigurationSendsPointThreeExceptForOpenAi() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Map<String, String> requestBodies = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            String model = mapper.readTree(requestBody).path("model").asText();
            requestBodies.put(model, requestBody);
            byte[] response = """
                    {"choices":[{"finish_reason":"stop","message":{"content":"OK"}}]}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try (AnnotationConfigApplicationContext context = configuredContext(server, mapper)) {
            MatchProviderChain chain = context.getBean(MatchProviderChain.class);
            for (DossierTextProvider provider : chain.dossierProviders()) {
                assertThat(provider.generateText("system", "user", 128)).isPresent();
            }
        } finally {
            server.stop(0);
        }

        for (String model : List.of("groq-model", "gemini-model", "openrouter-model")) {
            assertThat(mapper.readTree(requestBodies.get(model)).path("temperature").asDouble())
                    .isEqualTo(0.3);
        }
        assertThat(mapper.readTree(requestBodies.get("openai-model")).has("temperature")).isFalse();
    }

    private AnnotationConfigApplicationContext configuredContext(HttpServer server, ObjectMapper mapper)
            throws Exception {
        Properties applicationProperties = new Properties();
        try (var input = getClass().getClassLoader().getResourceAsStream("application.properties")) {
            applicationProperties.load(input);
        }

        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        Map<String, Object> overrides = new ConcurrentHashMap<>();
        overrides.put("features.ai-match.providers", "groq,gemini,openrouter,openai");
        for (String provider : List.of("groq", "gemini", "openrouter", "openai")) {
            overrides.put("features.ai-match." + provider + ".base-url", baseUrl);
            overrides.put("features.ai-match." + provider + ".api-key", "test-key");
            overrides.put("features.ai-match." + provider + ".model", provider + "-model");
        }

        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("test-overrides", overrides));
        environment.getPropertySources().addLast(
                new PropertiesPropertySource("application", applicationProperties));

        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.setEnvironment(environment);
        context.getBeanFactory().registerSingleton("objectMapper", mapper);
        context.getBeanFactory().registerSingleton(
                "conversionService", ApplicationConversionService.getSharedInstance());
        context.register(MatchProviderChain.class);
        context.refresh();
        return context;
    }
}
