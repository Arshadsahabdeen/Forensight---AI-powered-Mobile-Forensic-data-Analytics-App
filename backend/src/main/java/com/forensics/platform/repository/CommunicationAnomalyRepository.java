package com.forensics.platform.repository;

import com.forensics.platform.dto.CommunicationDtos.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Repository
public class CommunicationAnomalyRepository {
    private static final String SELECT = """
            SELECT a.*, ARRAY(
                SELECT ae.evidence_id FROM communication_anomaly_evidence ae
                WHERE ae.anomaly_id = a.id ORDER BY ae.evidence_id
            ) AS evidence_ids
            FROM communication_anomaly a
            """;
    private static final RowMapper<Anomaly> MAPPER = (rs, row) -> new Anomaly(
            rs.getLong("id"), rs.getLong("device_id"), rs.getString("type"),
            CommunicationRepository.instant(rs, "window_start"), CommunicationRepository.instant(rs, "window_end"),
            rs.getDouble("score"), rs.getDouble("observed_value"), rs.getDouble("expected_baseline"),
            rs.getString("explanation"), Arrays.asList((Long[]) rs.getArray("evidence_ids").getArray()),
            ReviewStatus.valueOf(rs.getString("status")), rs.getString("notes"),
            CommunicationRepository.instant(rs, "detected_at"), CommunicationRepository.instant(rs, "reviewed_at"),
            rs.getString("reviewed_by"), rs.getString("method"));

    private final NamedParameterJdbcTemplate jdbc;
    private final CommunicationRepository records;

    public CommunicationAnomalyRepository(NamedParameterJdbcTemplate jdbc, CommunicationRepository records) {
        this.jdbc = jdbc;
        this.records = records;
    }

    public ResultPage<Anomaly> page(long caseId, Filter filter, int page, int size, boolean reviewedOnly) {
        var params = new MapSqlParameterSource("caseId", caseId);
        var where = new StringBuilder(" WHERE a.case_id = :caseId");
        if (filter.deviceId() != null) {
            where.append(" AND a.device_id = :device");
            params.addValue("device", filter.deviceId());
        }
        if (filter.from() != null) {
            where.append(" AND a.window_end > :start");
            params.addValue("start", utc(filter.from()));
        }
        if (filter.to() != null) {
            where.append(" AND a.window_start < :end");
            params.addValue("end", utc(filter.to()));
        }
        if (filter.contact() != null || filter.direction() != null || filter.application() != null
                || filter.type() != null || filter.search() != null) {
            where.append(records.anomalyEvidencePredicate(caseId, filter, params));
        }
        if (reviewedOnly) {
            where.append(" AND a.status <> 'NEW'");
        }
        long total = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT count(*) FROM communication_anomaly a" + where, params, Long.class));
        params.addValue("rows", size).addValue("offset", (long) page * size);
        List<Anomaly> content = jdbc.query(SELECT + where + " ORDER BY a.window_start DESC, a.id DESC LIMIT :rows OFFSET :offset",
                params, MAPPER);
        return ResultPage.of(content, total, page, size);
    }

    public Anomaly persist(long caseId, AnalysisAnomaly finding, String method, String fingerprint, List<Long> evidenceIds) {
        var params = new MapSqlParameterSource("caseId", caseId).addValue("device", finding.deviceId())
                .addValue("fingerprint", fingerprint).addValue("type", finding.type())
                .addValue("start", utc(finding.windowStart())).addValue("end", utc(finding.windowEnd()))
                .addValue("score", finding.score()).addValue("observed", finding.observedValue())
                .addValue("baseline", finding.expectedBaseline()).addValue("explanation", finding.explanation())
                .addValue("method", method);
        List<Long> result = jdbc.queryForList("""
                INSERT INTO communication_anomaly (case_id, device_id, fingerprint, type, window_start, window_end,
                  score, observed_value, expected_baseline, explanation, method)
                SELECT :caseId, d.id, :fingerprint, :type, :start, :end, :score, :observed, :baseline, :explanation, :method
                FROM device d WHERE d.id = :device AND d.investigation_case_id = :caseId
                ON CONFLICT (case_id, fingerprint) DO NOTHING RETURNING id
                """, params, Long.class);
        if (result.isEmpty()) {
            List<Anomaly> existing = jdbc.query(SELECT + " WHERE a.case_id = :caseId AND a.fingerprint = :fingerprint",
                    params, MAPPER);
            if (existing.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A device moved or was removed during anomaly detection");
            }
            return existing.getFirst();
        }
        long id = result.getFirst();
        if (!evidenceIds.isEmpty()) {
            var links = evidenceIds.stream()
                    .map(evidenceId -> new MapSqlParameterSource("anomaly", id).addValue("evidence", evidenceId)
                            .addValue("caseId", caseId).addValue("device", finding.deviceId()))
                    .toArray(MapSqlParameterSource[]::new);
            jdbc.batchUpdate("""
                    INSERT INTO communication_anomaly_evidence (anomaly_id, evidence_id)
                    SELECT :anomaly, r.id FROM evidence r JOIN device d ON d.id = r.device_id
                    WHERE r.id = :evidence AND d.investigation_case_id = :caseId AND r.device_id = :device
                    ON CONFLICT DO NOTHING
                    """, links);
        }
        return get(caseId, id, false);
    }

    public Anomaly review(long caseId, long id, ReviewRequest request, String username, Instant now) {
        Anomaly existing = get(caseId, id, true);
        var params = new MapSqlParameterSource("caseId", caseId).addValue("id", id)
                .addValue("previous", existing.status().name()).addValue("status", request.status().name())
                .addValue("notes", request.notes()).addValue("reviewer", username).addValue("now", utc(now));
        jdbc.update("""
                UPDATE communication_anomaly SET status = :status, notes = :notes, reviewed_at = :now, reviewed_by = :reviewer
                WHERE case_id = :caseId AND id = :id
                """, params);
        jdbc.update("""
                INSERT INTO communication_anomaly_review (anomaly_id, previous_status, status, notes, reviewed_by, reviewed_at)
                VALUES (:id, :previous, :status, :notes, :reviewer, :now)
                """, params);
        return get(caseId, id, false);
    }

    public List<Review> reviews(long caseId, long id) {
        get(caseId, id, false);
        return jdbc.query("""
                SELECT r.* FROM communication_anomaly_review r JOIN communication_anomaly a ON a.id = r.anomaly_id
                WHERE r.anomaly_id = :id AND a.case_id = :caseId ORDER BY r.id DESC
                """, Map.of("id", id, "caseId", caseId), (rs, row) -> new Review(rs.getString("previous_status"),
                rs.getString("status"), rs.getString("notes"), rs.getString("reviewed_by"),
                CommunicationRepository.instant(rs, "reviewed_at")));
    }

    private Anomaly get(long caseId, long id, boolean lock) {
        var rows = jdbc.query(SELECT + " WHERE a.case_id = :caseId AND a.id = :id" + (lock ? " FOR UPDATE" : ""),
                Map.of("caseId", caseId, "id", id), MAPPER);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Communication anomaly not found");
        }
        return rows.getFirst();
    }

    private static OffsetDateTime utc(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }
}

