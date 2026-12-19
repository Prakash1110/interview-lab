package com.example.interview;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@ConfigurationProperties("interview.ai")
@Validated
record ProviderLimits(@NotNull @Valid Budget gemini, @NotNull @Valid Budget openai) {
    record Budget(@Min(1) int requestsPerMinute, @Min(1) int interactiveConcurrency,
                  @Min(1) int feedbackConcurrency) {}
}
