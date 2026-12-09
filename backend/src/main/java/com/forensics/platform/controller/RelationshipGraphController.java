package com.forensics.platform.controller;

import com.forensics.platform.dto.RelationshipGraphDto;
import com.forensics.platform.service.RelationshipGraphService;
import com.forensics.platform.service.InvestigationNarrativeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/cases/{caseId}/correlations")
@SecurityRequirement(name = "bearerAuth")
public class RelationshipGraphController {

    private final RelationshipGraphService graphService;
    private final InvestigationNarrativeService narratives;

    public RelationshipGraphController(RelationshipGraphService graphService, InvestigationNarrativeService narratives) {
        this.graphService = graphService;
        this.narratives = narratives;
    }

    @Operation(summary = "Explainable relationships between identifiers, people, locations and devices in a case")
    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public RelationshipGraphDto correlations(@PathVariable Long caseId,
                                             @RequestParam(required = false) Long deviceId,
                                             @RequestParam(name = "compareCaseIds", required = false) List<Long> compareCaseIds,
                                             @RequestParam(defaultValue = "false") boolean includeEvents,
                                             @RequestParam(defaultValue = "15") int windowMinutes,
                                             @RequestParam(defaultValue = "400") int maxEntities,
                                             Authentication authentication) {
        return graphService.buildCaseGraph(caseId, compareCaseIds, deviceId, includeEvents, windowMinutes, maxEntities, authentication);
    }

    @GetMapping("/related-cases")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public RelationshipGraphDto.Discovery relatedCases(@PathVariable Long caseId, Authentication authentication) {
        return graphService.discover(caseId, authentication);
    }

    @GetMapping("/narrative")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
    public InvestigationNarrativeService.Narrative summarize(@PathVariable Long caseId, @RequestParam Long compareCaseId,
                                                             Authentication authentication) {
        return narratives.comparison(caseId, compareCaseId, authentication);
    }
}
