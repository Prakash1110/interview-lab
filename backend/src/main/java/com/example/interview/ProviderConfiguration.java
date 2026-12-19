package com.example.interview;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ProviderLimits.class)
class ProviderConfiguration {
    @Bean
    ModelClient modelClient(AiProviderGuard guard, ObjectMapper json) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        return new ModelClient(http, guard, json);
    }

    @Bean
    InterviewProvider geminiProvider(GeminiAdapter adapter, ModelClient client) {
        return new AiInterviewProvider(adapter, client);
    }

    @Bean
    InterviewProvider openAiProvider(OpenAiAdapter adapter, ModelClient client) {
        return new AiInterviewProvider(adapter, client);
    }
}
