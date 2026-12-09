package com.forensics.platform.controller;

import com.forensics.platform.dto.AIAnalysisResponse;
import com.forensics.platform.dto.CaseAnalysisResponse;
import com.forensics.platform.service.AIAnalysisService;
import com.forensics.platform.service.CaseAnalysisService;
import com.forensics.platform.service.InvestigationNarrativeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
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

    @Operation(summary = "AI service availability and configuration (no secrets are returned)")
    @GetMapping("/assistant/status")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public AIAnalysisResponse.Status status() {
        return aiAnalysisService.status();
    }
}
