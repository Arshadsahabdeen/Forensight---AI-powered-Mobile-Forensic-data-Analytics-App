package com.forensics.platform.repository;

import com.forensics.platform.dto.CommunicationDtos.*;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Repository
public class CommunicationRepository {
    private static final Set<String> ARTIFACT_TYPES = Set.of(
            "CALL", "CALLS", "CALL_LOG", "SMS", "MMS", "EMAIL", "E_MAIL", "CHAT", "MESSAGE", "MESSAGES",
            "MESSAGING_APP", "WHATSAPP", "TELEGRAM");

    private static final String ARTIFACT_TYPE_FILTER =
            "upper(replace(replace(e.artifact_type, ' ', '_'), '-', '_')) IN ("
                    + ARTIFACT_TYPES.stream().sorted().map(type -> "'" + type + "'").collect(Collectors.joining(",")) + ")";

    /** An inline projection keeps Hibernate free to upgrade the existing evidence schema. */
    private static final String COMMUNICATION_SOURCE = """
            WITH artifacts AS (
              SELECT e.id, e.device_id, e.source, e.target, e.content, e.title, e.artifact_type, e.event_time, e.source_record_ref,
                e.source_file_id, e.original_timestamp, e.original_timezone, e.timestamp_status, e.phone_number, e.contact_name,
                e.communication_direction, e.application_source, e.call_duration_seconds, e.communication_group,
                d.investigation_case_id AS case_id, coalesce(nullif(btrim(d.device_name), ''), 'Device #' || d.id) AS device_name,
                upper(replace(replace(e.artifact_type, ' ', '_'), '-', '_')) AS raw_type
              FROM evidence e
              JOIN device d ON d.id = e.device_id
              WHERE %s
            ),
            classified AS (
              SELECT a.*,
                CASE
                  WHEN raw_type IN ('CALL','CALLS','CALL_LOG') THEN 'CALL'
                  WHEN raw_type IN ('SMS','MMS') THEN 'SMS'
                  WHEN raw_type IN ('EMAIL','E_MAIL') THEN 'EMAIL'
                  WHEN raw_type = 'WHATSAPP' OR lower(btrim(application_source)) IN ('whatsapp','com.whatsapp','com.whatsapp.w4b')
                    OR (raw_type = 'CHAT' AND lower(title) = 'whatsapp message') THEN 'WHATSAPP'
                  WHEN raw_type = 'TELEGRAM' OR lower(btrim(application_source)) IN ('telegram','org.telegram.messenger','org.telegram.messenger.web')
                    OR (raw_type = 'CHAT' AND lower(title) = 'telegram message') THEN 'TELEGRAM'
                  ELSE 'MESSAGE'
                END AS kind,
                CASE
                  WHEN lower(btrim(communication_direction)) IN ('incoming','received','receive','inbound','in') THEN 'INCOMING'
                  WHEN lower(btrim(communication_direction)) IN ('outgoing','sent','send','dialed','dialled','outbound','out') THEN 'OUTGOING'
                  WHEN lower(btrim(communication_direction)) IN ('missed','missed call','unanswered') THEN 'MISSED'
                  WHEN raw_type IN ('CALL','CALLS','CALL_LOG') AND lower(title) ~ '^(incoming|received|inbound) call($| [(])' THEN 'INCOMING'
                  WHEN raw_type IN ('CALL','CALLS','CALL_LOG') AND lower(title) ~ '^(outgoing|dialed|dialled|outbound) call($| [(])' THEN 'OUTGOING'
                  WHEN raw_type IN ('CALL','CALLS','CALL_LOG') AND lower(title) ~ '^missed call($| [(])' THEN 'MISSED'
                  ELSE 'UNKNOWN'
                END AS direction
              FROM artifacts a
            ),
            identified AS (
              SELECT c.*,
                COALESCE(nullif(btrim(communication_group), ''), nullif(btrim(phone_number), ''),
                  CASE
                    WHEN direction IN ('INCOMING','MISSED') THEN nullif(btrim(source), '')
                    WHEN direction = 'OUTGOING' THEN nullif(btrim(target), '')
                    WHEN nullif(btrim(source), '') IS NULL THEN nullif(btrim(target), '')
                    WHEN nullif(btrim(target), '') IS NULL THEN nullif(btrim(source), '')
                  END,
                  nullif(btrim(contact_name), '')) AS raw_contact
              FROM classified c
            )
            SELECT id, case_id, device_id, device_name, source AS sender, target AS receiver,
              %s AS contact,
              %s AS sender_identifier,
              %s AS receiver_identifier,
              direction, kind AS type, event_time,
              CASE WHEN kind = 'CALL' THEN coalesce(call_duration_seconds,
                CASE WHEN title ~ '^[^()]* [(][0-9]{1,9} s[)]$' THEN
                  cast(substring(title FROM position(' (' IN title) + 2 FOR
                    char_length(title) - position(' (' IN title) - 4) AS bigint)
                END) END AS duration_seconds,
              CASE
                WHEN kind IN ('WHATSAPP','TELEGRAM') THEN kind
                WHEN nullif(btrim(application_source), '') IS NOT NULL THEN upper(btrim(application_source))
                WHEN kind = 'SMS' THEN raw_type
                WHEN kind = 'CALL' THEN 'PHONE'
                WHEN kind = 'EMAIL' THEN 'EMAIL'
                ELSE 'UNKNOWN'
              END AS application,
              content, source_record_ref AS original_reference, source_file_id,
              original_timestamp, original_timezone, timestamp_status, phone_number, contact_name, raw_contact, communication_group,
              communication_direction AS original_direction, application_source AS original_application
            FROM identified
            """.formatted(ARTIFACT_TYPE_FILTER, identifierExpression("raw_contact"),
            identifierExpression("source"), identifierExpression("target"));

    private static final String RECORD_COLUMNS = """
            id, device_id, device_name, sender, receiver, contact, direction, type, event_time, duration_seconds,
            application, content, original_reference, source_file_id, original_timestamp, original_timezone,
            phone_number, contact_name, raw_contact, original_direction, original_application, case_id, timestamp_status, communication_group
            """;
    private static final RowMapper<CommunicationRecord> RECORD_MAPPER = (rs, row) -> new CommunicationRecord(
            rs.getLong("id"), rs.getLong("id"), rs.getLong("device_id"), rs.getString("device_name"),
            rs.getString("sender"), rs.getString("receiver"), rs.getString("contact"), rs.getString("direction"),
            rs.getString("type"), instant(rs, "event_time"), rs.getObject("duration_seconds", Long.class),
            rs.getString("application"), rs.getString("content"), rs.getString("original_reference"),
            rs.getObject("source_file_id", Long.class), rs.getString("original_timestamp"),
            rs.getString("original_timezone"), rs.getString("phone_number"), rs.getString("contact_name"),
            rs.getString("raw_contact"), rs.getString("original_direction"), rs.getString("original_application"),
            rs.getLong("case_id"), rs.getString("timestamp_status"), rs.getString("communication_group"));

    private static final String SORT = " ORDER BY event_time DESC NULLS LAST, id DESC";
    private final NamedParameterJdbcTemplate jdbc;

    public CommunicationRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long countAcrossCases(Optional<Set<Long>> scope) {
        if (scope.isPresent() && scope.get().isEmpty()) return 0;
        String sql = "SELECT count(*) FROM evidence e JOIN device d ON d.id = e.device_id WHERE " + ARTIFACT_TYPE_FILTER;
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (scope.isPresent()) {
            sql += " AND d.investigation_case_id IN (:caseIds)";
            params.addValue("caseIds", scope.get());
        } else {
            sql += " AND d.investigation_case_id IS NOT NULL";
        }
        return Objects.requireNonNull(jdbc.queryForObject(sql, params, Long.class));
    }

    public long count(long caseId, Filter filter, Integer day, Integer hour) {
        Scope scope = scope(caseId, filter, day, hour);
        return Objects.requireNonNull(jdbc.queryForObject("SELECT count(*) " + scope.sql(), scope.params(), Long.class));
    }

    public List<CommunicationRecord> records(long caseId, Filter filter, Integer day, Integer hour, int page, int size) {
        Scope scope = scope(caseId, filter, day, hour);
        scope.params().addValue("rows", size).addValue("offset", (long) page * size);
        return jdbc.query("SELECT " + RECORD_COLUMNS + scope.sql() + SORT + " LIMIT :rows OFFSET :offset",
                scope.params(), RECORD_MAPPER);
    }

    public void streamRecords(long caseId, Filter filter, Integer day, Integer hour, Consumer<CommunicationRecord> consumer) {
        Scope scope = scope(caseId, filter, day, hour);
        jdbc.execute("SELECT " + RECORD_COLUMNS + scope.sql() + SORT, scope.params(), statement -> {
            statement.setFetchSize(1000);
            try (ResultSet result = statement.executeQuery()) {
                int row = 0;
                while (result.next()) {
                    consumer.accept(RECORD_MAPPER.mapRow(result, row++));
                }
            }
            return null;
        });
    }

    public Instant latestTimestamp(long caseId, Filter filter) {
        Scope scope = scope(caseId, filter, null, null);
        return jdbc.queryForObject("SELECT max(event_time) AS latest " + scope.sql(), scope.params(),
                (rs, row) -> instant(rs, "latest"));
    }

    public record Totals(long total, long incoming, long outgoing, long missed, long duration) {}

    public Stats stats(long caseId, Filter filter) {
        Scope scope = scope(caseId, filter, null, null);
        Totals totals = Objects.requireNonNull(jdbc.queryForObject("""
                SELECT count(*), count(*) FILTER (WHERE direction = 'INCOMING'),
                    count(*) FILTER (WHERE direction = 'OUTGOING'), count(*) FILTER (WHERE direction = 'MISSED'),
                    coalesce(sum(duration_seconds), 0)
                """ + scope.sql(), scope.params(),
                (rs, row) -> new Totals(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5))));
        List<ContactCount> contacts = contacts(caseId, filter, 100);
        List<Bucket> apps = new ArrayList<>();
        List<Bucket> directions = new ArrayList<>();
        List<Bucket> daily = new ArrayList<>();
        List<Bucket> hourly = new ArrayList<>();
        List<Bucket> weekdays = new ArrayList<>();
        jdbc.query("""
                WITH items AS (
                    SELECT application, direction, cast(event_time AS date) AS event_day,
                      cast(extract(hour FROM event_time) AS integer) AS event_hour,
                      cast(extract(isodow FROM event_time) AS integer) AS event_weekday
                """ + scope.sql() + """
                )
                SELECT 'app' AS bucket, application AS label, count(*) AS total FROM items GROUP BY application
                UNION ALL SELECT 'direction', direction, count(*) FROM items GROUP BY direction
                UNION ALL SELECT 'day', cast(event_day AS varchar), count(*) FROM items GROUP BY event_day
                UNION ALL SELECT 'hour', lpad(cast(event_hour AS varchar), 2, '0'), count(*) FROM items GROUP BY event_hour
                UNION ALL SELECT 'weekday', cast(event_weekday AS varchar), count(*) FROM items GROUP BY event_weekday
                ORDER BY bucket, label
                """, scope.params(), rs -> {
            String label = rs.getString("label");
            if (label != null) {
                Bucket bucket = new Bucket(label, rs.getLong("total"));
                switch (rs.getString("bucket")) {
                    case "app" -> apps.add(bucket);
                    case "direction" -> directions.add(bucket);
                    case "day" -> daily.add(bucket);
                    case "hour" -> hourly.add(bucket);
                    case "weekday" -> weekdays.add(bucket);
                    default -> throw new IllegalStateException("Unrecognized communication analytics bucket");
                }
            }
        });
        return new Stats(totals.total(), totals.incoming(), totals.outgoing(), totals.missed(), totals.duration(),
                contacts, apps, directions, daily, hourly, weekdays);
    }

    public List<ContactCount> contacts(long caseId, Filter filter, int limit) {
        Scope scope = scope(caseId, filter, null, null);
        scope.params().addValue("limit", limit);
        return jdbc.query("""
                WITH selected AS (SELECT id, contact, sender_identifier, receiver_identifier
                """ + scope.sql() + """
                ), identifiers AS (
                    SELECT id, coalesce(contact, sender_identifier) AS identifier FROM selected
                    UNION SELECT id, receiver_identifier FROM selected WHERE contact IS NULL
                )
                SELECT identifier, count(*) AS total FROM identifiers WHERE identifier IS NOT NULL
                GROUP BY identifier ORDER BY total DESC, identifier LIMIT :limit
                """, scope.params(), (rs, row) -> new ContactCount(rs.getString("identifier"), rs.getLong("total")));
    }

    public List<String> newContacts(long caseId, Filter before, Filter after) {
        Scope early = scope(caseId, before, null, null);
        Scope late = scope(caseId, after, null, null);
        late.params().addValue("beforeStart", early.params().getValue("dateFrom"))
                .addValue("beforeEnd", early.params().getValue("dateTo"));
        String earlySql = early.sql().replace(":dateFrom", ":beforeStart").replace(":dateTo", ":beforeEnd");
        return jdbc.queryForList("""
                WITH early AS (SELECT contact, sender_identifier, receiver_identifier
                """ + earlySql + """
                ), late AS (SELECT contact, sender_identifier, receiver_identifier
                """ + late.sql() + """
                ), earlier_identifiers AS (
                    SELECT coalesce(contact, sender_identifier) AS identifier FROM early
                    UNION SELECT receiver_identifier FROM early WHERE contact IS NULL
                ), later_identifiers AS (
                    SELECT coalesce(contact, sender_identifier) AS identifier FROM late
                    UNION SELECT receiver_identifier FROM late WHERE contact IS NULL
                )
                SELECT identifier FROM later_identifiers WHERE identifier IS NOT NULL
                EXCEPT SELECT identifier FROM earlier_identifiers
                ORDER BY identifier LIMIT 500
                """, late.params(), String.class);
    }

    public List<HeatCell> heatmap(long caseId, Filter filter) {
        Scope scope = scope(caseId, filter, null, null);
        return jdbc.query("""
                SELECT cast(extract(isodow FROM event_time) AS integer) AS weekday,
                    cast(extract(hour FROM event_time) AS integer) AS event_hour, count(*)
                """ + scope.sql() + " AND event_time IS NOT NULL GROUP BY weekday, event_hour ORDER BY weekday, event_hour",
                scope.params(), (rs, row) -> new HeatCell(rs.getInt(1), rs.getInt(2), rs.getLong(3)));
    }

    public List<DeviceComparison> deviceComparison(long caseId, Filter filter, Instant incident) {
        Scope scope = scope(caseId, filter, null, null);
        scope.params().addValue("incident", local(incident));
        return jdbc.query("""
                SELECT device_id, device_name, count(*) FILTER (WHERE event_time < :incident),
                    count(*) FILTER (WHERE event_time >= :incident)
                """ + scope.sql() + " GROUP BY device_id, device_name ORDER BY device_id", scope.params(),
                (rs, row) -> new DeviceComparison(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4)));
    }

    public List<Long> evidenceIds(long caseId, Filter filter, int limit) {
        Scope scope = scope(caseId, filter, null, null);
        scope.params().addValue("limit", limit);
        return jdbc.queryForList("SELECT id " + scope.sql() + SORT + " LIMIT :limit", scope.params(), Long.class);
    }

    public List<AnalysisRecord> analysisRecords(long caseId, Filter filter, int limit) {
        Scope scope = scope(caseId, filter, null, null);
        scope.params().addValue("limit", limit);
        return jdbc.query("SELECT id, device_id, event_time, direction, contact, application, duration_seconds, type "
                        + scope.sql() + " AND event_time IS NOT NULL" + SORT + " LIMIT :limit", scope.params(),
                (rs, row) -> new AnalysisRecord(rs.getLong("id"), rs.getLong("device_id"), instant(rs, "event_time"),
                        rs.getString("direction"), rs.getString("contact"), rs.getString("application"),
                        rs.getObject("duration_seconds", Long.class), rs.getString("type")));
    }

    public record GraphRecord(long evidenceId, long deviceId, String deviceName, String sender, String receiver,
                              String contact, String type, Instant timestamp, Long durationSeconds) {}

    public List<GraphRecord> graphRecords(long caseId, Filter filter, int limit) {
        Scope scope = scope(caseId, filter, null, null);
        scope.params().addValue("limit", limit);
        return jdbc.query("""
                SELECT id, device_id, device_name, sender, receiver, contact, type, event_time, duration_seconds
                """ + scope.sql() + SORT + " LIMIT :limit", scope.params(),
                (rs, row) -> new GraphRecord(rs.getLong("id"), rs.getLong("device_id"), rs.getString("device_name"),
                        rs.getString("sender"), rs.getString("receiver"), rs.getString("contact"), rs.getString("type"),
                        instant(rs, "event_time"), rs.getObject("duration_seconds", Long.class)));
    }

    String anomalyEvidencePredicate(long caseId, Filter filter, MapSqlParameterSource parameters) {
        Scope scope = scope(caseId, filter, null, null);
        parameters.addValues(scope.params().getValues());
        return " AND EXISTS (SELECT 1" + scope.sql()
                + " AND id IN (SELECT ae.evidence_id FROM communication_anomaly_evidence ae WHERE ae.anomaly_id = a.id))";
    }

    private record Scope(String sql, MapSqlParameterSource params) {}

    private static String identifierExpression(String column) {
        return """
                CASE WHEN btrim(%1$s) ~ '^[+0-9(). -]+$' AND btrim(%1$s) ~ '[0-9]'
                    THEN regexp_replace(btrim(%1$s), '[^+0-9]', '', 'g')
                    ELSE lower(nullif(btrim(%1$s), ''))
                END
                """.formatted(column);
    }

    private static Scope scope(long caseId, Filter filter, Integer day, Integer hour) {
        var params = new MapSqlParameterSource("caseId", caseId);
        var sql = new StringBuilder(" FROM (" + COMMUNICATION_SOURCE + ") AS communication_record WHERE case_id = :caseId");
        restrict(sql, params, "device_id = :deviceId", "deviceId", filter.deviceId());
        restrict(sql, params, "event_time >= :dateFrom", "dateFrom", local(filter.from()));
        restrict(sql, params, "event_time < :dateTo", "dateTo", local(filter.to()));
        restrict(sql, params, """
                (contact = :contact OR (contact IS NULL AND (sender_identifier = :contact OR receiver_identifier = :contact)))
                """, "contact", filter.contact());
        restrict(sql, params, "direction = :direction", "direction", filter.direction());
        restrict(sql, params, "application = :application", "application", filter.application());
        restrict(sql, params, "type = :type", "type", filter.type());
        restrict(sql, params, "extract(isodow FROM event_time) = :weekday", "weekday", day);
        restrict(sql, params, "extract(hour FROM event_time) = :hour", "hour", hour);
        restrict(sql, params, """
                position(:search IN lower(concat_ws(' ', content, sender, receiver, contact_name, phone_number, application, type,
                  original_reference))) > 0
                """, "search", filter.search() == null ? null : filter.search().toLowerCase(Locale.ROOT));
        return new Scope(sql.toString(), params);
    }

    private static void restrict(StringBuilder sql, MapSqlParameterSource params, String clause, String name, Object value) {
        if (value != null) {
            sql.append(" AND ").append(clause);
            params.addValue(name, value);
        }
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getTimestamp(column, Calendar.getInstance(TimeZone.getTimeZone("UTC")));
        return value == null ? null : value.toInstant();
    }

    private static LocalDateTime local(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}

