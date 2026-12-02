package com.forensics.platform.controller;

import com.forensics.platform.dto.GeoDtos.Analytics;
import com.forensics.platform.dto.GeoDtos.Clusters;
import com.forensics.platform.dto.GeoDtos.CoOccurrences;
import com.forensics.platform.dto.GeoDtos.Filters;
import com.forensics.platform.dto.GeoDtos.Movement;
import com.forensics.platform.dto.GeoDtos.PointPage;
import com.forensics.platform.service.AuditService;
import com.forensics.platform.service.GeoService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/v1/cases/{caseId}/geospatial")
@SecurityRequirement(name = "bearerAuth")
@PreAuthorize("hasAnyRole('ADMIN','INVESTIGATOR','REVIEWER')")
public class GeoController {
    private final GeoService service;
    private final AuditService auditService;

    public GeoController(GeoService service, AuditService auditService) {
        this.service = service;
        this.auditService = auditService;
    }

    @GetMapping("/points")
    public PointPage points(@PathVariable long caseId, @ModelAttribute Filters filters,
                            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "100") int size,
                            Authentication authentication) {
        return service.points(caseId, filters, page, size, authentication);
    }

    @GetMapping("/movement")
    public Movement movement(@PathVariable long caseId, @ModelAttribute Filters filters,
                             @RequestParam(defaultValue = "" + GeoService.DEFAULT_GAP_MINUTES) int gapMinutes,
                             Authentication authentication) {
        var result = service.movement(caseId, filters, gapMinutes, authentication);
        audit(authentication, caseId, "GEO_MOVEMENT_ANALYZED", "Reconstructed recorded movement");
        return result;
    }

    @GetMapping("/clusters")
    public Clusters clusters(@PathVariable long caseId, @ModelAttribute Filters filters,
                             @RequestParam(defaultValue = "" + GeoService.DEFAULT_RADIUS_METERS) double radiusMeters,
                             @RequestParam(defaultValue = "" + GeoService.DEFAULT_MIN_OBSERVATIONS) int minObservations,
                             @RequestParam(defaultValue = "" + GeoService.DEFAULT_GAP_MINUTES) int gapMinutes,
                             Authentication authentication) {
        var result = service.clusters(caseId, filters, radiusMeters, minObservations, gapMinutes, authentication);
        audit(authentication, caseId, "GEO_CLUSTERS_ANALYZED", "Analyzed recorded location clusters");
        return result;
    }

    @GetMapping("/co-occurrences")
    public CoOccurrences coOccurrences(@PathVariable long caseId, @ModelAttribute Filters filters,
                                       @RequestParam(defaultValue = "" + GeoService.DEFAULT_MATCH_DISTANCE_METERS) double distanceMeters,
                                       @RequestParam(defaultValue = "" + GeoService.DEFAULT_MATCH_TIME_MINUTES) int timeMinutes,
                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "100") int size,
                                       Authentication authentication) {
        var result = service.coOccurrences(caseId, filters, distanceMeters, timeMinutes, page, size, authentication);
        audit(authentication, caseId, "GEO_CO_OCCURRENCES_ANALYZED", "Analyzed potential cross-device location co-occurrences");
        return result;
    }

    @GetMapping("/analytics")
    public Analytics analytics(@PathVariable long caseId, @ModelAttribute Filters filters,
                               @RequestParam(defaultValue = "" + GeoService.DEFAULT_RADIUS_METERS) double radiusMeters,
                               @RequestParam(defaultValue = "" + GeoService.DEFAULT_MIN_OBSERVATIONS) int minObservations,
                               @RequestParam(defaultValue = "" + GeoService.DEFAULT_GAP_MINUTES) int gapMinutes,
                               @RequestParam(defaultValue = "" + GeoService.DEFAULT_MATCH_DISTANCE_METERS) double distanceMeters,
                               @RequestParam(defaultValue = "" + GeoService.DEFAULT_MATCH_TIME_MINUTES) int timeMinutes,
                               Authentication authentication) {
        return service.analytics(caseId, filters, radiusMeters, minObservations, gapMinutes, distanceMeters, timeMinutes, authentication);
    }

    @GetMapping("/export")
    public void export(@PathVariable long caseId, @ModelAttribute Filters filters,
                       Authentication authentication, HttpServletResponse response) throws IOException {
        service.requireReadable(caseId, filters, authentication);
        String filename = "case-" + caseId + "-geospatial-observations.csv";
        response.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8).toString());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString());
        long count = service.exportPoints(caseId, filters, authentication, response.getOutputStream());
        audit(authentication, caseId, "GEO_POINTS_EXPORTED", "Exported " + count + " recorded location observations");
    }

    private void audit(Authentication authentication, long caseId, String action, String description) {
        auditService.record(AuditService.Entry.of(authentication.getName(), action, description).forCase(caseId)
                .entity("GEOSPATIAL_INVESTIGATION", caseId));
    }
}
