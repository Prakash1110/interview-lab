package com.example.interview;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class MatchAnalysis {
    record Draft(@NotBlank @Size(max = 100) String role,
            @NotBlank @Size(min = 30, max = 16_000) String resume,
            @NotBlank @Size(min = 30, max = 16_000) String jobDescription) {
        Draft {
            if (role != null) role = role.strip();
            if (resume != null) resume = resume.strip();
            if (jobDescription != null) jobDescription = jobDescription.strip();
        }
    }

    record Report(int score, String summary, List<String> strengths, List<String> gaps,
            List<String> suggestions, boolean demo) {}

    private final ProviderRegistry providers;
    private final AiAccess access;

    MatchAnalysis(ProviderRegistry providers, AiAccess access) {
        this.providers = providers;
        this.access = access;
    }

    Report analyze(UUID owner, Draft draft) {
        var provider = providers.preferred();
        return access.cachedMatch(owner, provider.cacheScope(), draft, () -> provider.match(draft));
    }
}
