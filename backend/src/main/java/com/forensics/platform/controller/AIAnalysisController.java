package com.forensics.platform.controller;

import com.forensics.platform.dto.AIAnalysisResponse;
import com.forensics.platform.dto.CaseAnalysisResponse;
import com.forensics.platform.service.AIAnalysisService;
import com.forensics.platform.service.CaseAnalysisService;
import com.forensics.platform.service.InvestigationNarrativeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
public class AIAnalysisController {

    private final AIAnalysisService aiAnalysisService;

    private final CaseAnalysisService caseAnalysis;
    private final InvestigationNarrativeService narratives;
    private final Map<String, ArrayDeque<Long>> copilotRequests = new HashMap<>();
    private static final long COPILOT_WINDOW = Duration.ofMinutes(1).toNanos();
    private static final int COPILOT_REQUESTS_PER_MINUTE = 6;

    public AIAnalysisController(AIAnalysisService aiAnalysisService, CaseAnalysisService caseAnalysis, InvestigationNarrativeService narratives) {
        this.aiAnalysisService = aiAnalysisService;
        this.caseAnalysis = caseAnalysis;
        this.narratives = narratives;
    }

    @Operation(summary = "Build a local investigation briefing using the selected case and authorized comparison cases")
    @GetMapping("/cases/{caseId}/assistant/analysis")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public CaseAnalysisResponse analyze(@PathVariable Long caseId, Authentication authentication) {
        return caseAnalysis.analyze(caseId, authentication);
    }

    @GetMapping("/cases/{caseId}/assistant/narrative")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public InvestigationNarrativeService.Narrative summarize(@PathVariable Long caseId, Authentication authentication) {
        return narratives.caseSummary(caseId, authentication);
    }

    @Operation(summary = "Evidence-grounded search, summary, entity extraction or question answering for a case")
    @PostMapping("/cases/{caseId}/assistant")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public AIAnalysisResponse assist(@PathVariable Long caseId, @Valid @RequestBody AIAnalysisResponse.Request request,
                                     Authentication authentication) {
        return aiAnalysisService.assist(caseId, request, authentication);
    }

    public record CopilotQuestion(@NotBlank @Size(max = 1000) String question,
                                  @Size(max = 2) List<@NotBlank @Size(max = 1000) String> previousQuestions) {}

    @PostMapping("/cases/{caseId}/copilot")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public ResponseEntity<?> copilot(@PathVariable Long caseId, @Valid @RequestBody CopilotQuestion request,
                                     Authentication authentication) {
        long retryAfter = copilotRetryAfter(authentication.getName());
        if (retryAfter > 0) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", Long.toString(retryAfter))
                    .body(Map.of("message", "Copilot limit reached. Try again in " + retryAfter + " seconds."));
        }
        return ResponseEntity.ok(aiAnalysisService.askCopilot(caseId, request.question(), request.previousQuestions(), authentication));
    }

    private synchronized long copilotRetryAfter(String username) {
        long now = System.nanoTime();
        copilotRequests.values().removeIf(requests -> {
            while (!requests.isEmpty() && now - requests.getFirst() >= COPILOT_WINDOW) {
                requests.removeFirst();
            }
            return requests.isEmpty();
        });
        var requests = copilotRequests.computeIfAbsent(username, ignored -> new ArrayDeque<>());
        if (requests.size() >= COPILOT_REQUESTS_PER_MINUTE) {
            return (COPILOT_WINDOW - (now - requests.getFirst()) + 999_999_999) / 1_000_000_000;
        }
        requests.addLast(now);
        return 0;
    }

    @Operation(summary = "AI service availability and configuration (no secrets are returned)")
    @GetMapping("/assistant/status")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public AIAnalysisResponse.Status status() {
        return aiAnalysisService.status();
    }
}
