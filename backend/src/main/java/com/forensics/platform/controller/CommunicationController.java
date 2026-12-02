package com.forensics.platform.controller;

import com.forensics.platform.dto.CommunicationDtos.*;
import com.forensics.platform.service.AuditService;
import com.forensics.platform.service.CaseAccessService;
import com.forensics.platform.service.CommunicationService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/cases/{caseId}/communications")
@SecurityRequirement(name = "bearerAuth")
@PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
public class CommunicationController {
    private final CaseAccessService access;
    private final CommunicationService communications;
    private final AuditService audit;

    public CommunicationController(CaseAccessService access, CommunicationService communications, AuditService audit) {
        this.access = access;
        this.communications = communications;
        this.audit = audit;
    }

    @GetMapping("/records")
    public ResultPage<CommunicationRecord> records(@PathVariable long caseId, @ModelAttribute Filter filter,
                                                   @RequestParam(required = false) Integer dayOfWeek,
                                                   @RequestParam(required = false) Integer hour,
                                                   @RequestParam(defaultValue = "0") int page,
                                                   @RequestParam(defaultValue = "25") int size, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.records(caseId, filter, dayOfWeek, hour, page, size);
    }

    @GetMapping({"/stats", "/timeline"})
    public Stats stats(@PathVariable long caseId, @ModelAttribute Filter filter, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.stats(caseId, filter);
    }

    @GetMapping("/contacts")
    public List<ContactCount> contacts(@PathVariable long caseId, @ModelAttribute Filter filter,
                                       @RequestParam(defaultValue = "100") int limit, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.contacts(caseId, filter, limit);
    }

    @GetMapping("/heatmap")
    public List<HeatCell> heatmap(@PathVariable long caseId, @ModelAttribute Filter filter, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.heatmap(caseId, filter);
    }

    @GetMapping("/graph")
    public Graph graph(@PathVariable long caseId, @ModelAttribute Filter filter,
                       @RequestParam(defaultValue = "160") int maxNodes, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.graph(caseId, filter, maxNodes);
    }

    @GetMapping("/behavior")
    public Behavior behavior(@PathVariable long caseId, @ModelAttribute Filter filter,
                             @RequestParam(defaultValue = "30") int baselineDays,
                             @RequestParam(defaultValue = "7") int recentDays, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.behavior(caseId, filter, baselineDays, recentDays);
    }

    @GetMapping("/incident")
    public Incident incident(@PathVariable long caseId, @ModelAttribute Filter filter, @RequestParam Instant incident,
                             @RequestParam(defaultValue = "24") int beforeHours,
                             @RequestParam(defaultValue = "24") int afterHours, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.incident(caseId, filter, incident, beforeHours, afterHours);
    }

    @GetMapping("/anomalies")
    public ResultPage<Anomaly> anomalies(@PathVariable long caseId, @ModelAttribute Filter filter,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "25") int size,
                                         @RequestParam(defaultValue = "false") boolean reviewedOnly, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.anomalies(caseId, filter, page, size, reviewedOnly);
    }

    @PostMapping("/anomalies/detect")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR')")
    public Detection detect(@PathVariable long caseId, @ModelAttribute Filter filter,
                            @RequestParam(defaultValue = "0.1") double sensitivity,
                            @RequestParam(defaultValue = "30") int baselineDays, Authentication actor) {
        access.requireEditable(caseId, actor);
        Detection result = communications.detect(caseId, filter, sensitivity, baselineDays);
        record(actor, caseId, "COMMUNICATION_ANALYSIS_RUN",
                "Communication analysis returned " + result.anomalies().size() + " findings", "case", caseId);
        return result;
    }

    @PatchMapping("/anomalies/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR')")
    public Anomaly review(@PathVariable long caseId, @PathVariable long id, @RequestBody ReviewRequest request,
                          Authentication actor) {
        access.requireEditable(caseId, actor);
        Anomaly updated = communications.review(caseId, id, request, actor.getName());
        record(actor, caseId, "COMMUNICATION_ANOMALY_REVIEWED", "Communication anomaly marked " + updated.status(),
                "communication_anomaly", id);
        return updated;
    }

    @GetMapping("/anomalies/{id}/reviews")
    public List<Review> reviews(@PathVariable long caseId, @PathVariable long id, Authentication actor) {
        access.requireViewable(caseId, actor);
        return communications.reviews(caseId, id);
    }

    @GetMapping(value = "/export", produces = "text/csv")
    public void export(@PathVariable long caseId, @ModelAttribute Filter filter,
                       @RequestParam(required = false) Integer dayOfWeek,
                       @RequestParam(required = false) Integer hour,
                       Authentication actor, HttpServletResponse response) throws IOException {
        access.requireViewable(caseId, actor);
        Filter validated = communications.validateExport(filter, dayOfWeek, hour);
        response.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8).toString());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename("communication-case-" + caseId + ".csv").build().toString());
        communications.export(caseId, validated, dayOfWeek, hour, response.getOutputStream());
        record(actor, caseId, "COMMUNICATION_EXPORTED", "Exported filtered communication records", "case", caseId);
    }

    private void record(Authentication actor, long caseId, String action, String message, String entity, long id) {
        audit.record(AuditService.Entry.of(actor.getName(), action, message).forCase(caseId).entity(entity, id));
    }
}

