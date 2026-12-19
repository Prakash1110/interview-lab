package com.example.interview;

import com.example.interview.InterviewData.Mode;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
final class ProviderRegistry {
    private static final List<Mode> PRIORITY = List.of(Mode.GEMINI, Mode.OPENAI, Mode.DEMO);

    private final Map<Mode, InterviewProvider> providers = new EnumMap<>(Mode.class);
    private final InterviewProvider preferred;

    ProviderRegistry(List<InterviewProvider> strategies) {
        for (var provider : strategies) {
            if (providers.putIfAbsent(provider.mode(), provider) != null) {
                throw new IllegalStateException("Duplicate interview provider for " + provider.mode());
            }
        }
        for (Mode mode : Mode.values()) {
            if (!providers.containsKey(mode)) throw new IllegalStateException("Missing interview provider for " + mode);
        }
        preferred = PRIORITY.stream().map(providers::get).filter(InterviewProvider::configured)
                .findFirst().orElseThrow(() -> new IllegalStateException("No interview provider configured"));
    }

    InterviewProvider preferred() {
        return preferred;
    }

    // Always route saved work by mode. The original provider reports any missing credentials.
    InterviewProvider forMode(Mode mode) {
        return providers.get(mode);
    }
}
