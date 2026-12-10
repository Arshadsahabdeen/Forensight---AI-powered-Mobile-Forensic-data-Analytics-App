package com.forensics.platform.controller;

import com.forensics.platform.dto.ContradictionDtos.Review;
import com.forensics.platform.dto.ContradictionDtos.ReviewRequest;
import com.forensics.platform.dto.ContradictionDtos.Scan;
import com.forensics.platform.service.ContradictionService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/cases/{caseId}/contradictions")
@SecurityRequirement(name = "bearerAuth")
@PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
public class ContradictionController {
    private final ContradictionService service;

    public ContradictionController(ContradictionService service) {
        this.service = service;
    }

    @GetMapping
    public Scan scan(@PathVariable long caseId, Authentication authentication) {
        return service.scan(caseId, authentication);
    }

    public record History(List<Review> items, boolean hasNext) {}

    @GetMapping("/{key}/reviews")
    public History history(@PathVariable long caseId, @PathVariable String key,
                           @RequestParam(defaultValue = "0") int page, Authentication authentication) {
        var result = service.history(caseId, key, page, authentication);
        return new History(result.getContent(), result.hasNext());
    }

    @PostMapping("/{key}/reviews")
    @ResponseStatus(HttpStatus.CREATED)
    public Review review(@PathVariable long caseId, @PathVariable String key,
                         @Valid @RequestBody ReviewRequest request, Authentication authentication) {
        return service.review(caseId, key, request, authentication);
    }
}
