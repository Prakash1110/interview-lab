package com.example.interview;

import jakarta.validation.Valid;
import java.security.Principal;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class MatchController {
    private final MatchAnalysis analysis;

    MatchController(MatchAnalysis analysis) {
        this.analysis = analysis;
    }

    @PostMapping("/api/match")
    MatchAnalysis.Report match(Principal user, @Valid @RequestBody MatchAnalysis.Draft draft) {
        return analysis.analyze(UUID.fromString(user.getName()), draft);
    }
}
