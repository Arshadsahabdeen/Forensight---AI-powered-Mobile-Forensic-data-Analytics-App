package com.forensics.platform.repository;

import com.forensics.platform.dto.GeoDtos.Filters;
import com.forensics.platform.dto.GeoDtos.Point;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Calendar;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.function.Consumer;

@Repository
public class GeoRepository {
    private static final String SOURCE = """
            coalesce(nullif(trim(e.location_source), ''), nullif(trim(e.application_source), ''),
                case when upper(e.artifact_type) in
                ('LOCATION', 'GPS', 'NAVIGATION', 'MAP_LOCATION') then nullif(trim(e.source), '') end)
            """.strip();
    private static final String EVENT_TIME =
            "case when e.location_timestamp_status is null then e.event_time else e.location_event_time end";
    private static final String DEVICE_NAME = "coalesce(nullif(trim(d.device_name), ''), nullif(trim(d.model), ''), 'Device ' || d.id)";
    private static final String FROM = """
            from evidence e
            join device d on d.id = e.device_id
            where d.investigation_case_id = :caseId
                and e.latitude between -90 and 90
                and e.longitude between -180 and 180
            """;
    private static final String POINT_SELECT = """
            select e.id, d.investigation_case_id as case_id, e.device_id, %s as device_name,
                e.latitude, e.longitude, %s as event_time, %s as location_source, e.location_accuracy_meters,
                e.artifact_type, e.title, e.location, e.source_file_id, e.source_record_ref,
                case when e.location_timestamp_status is null then e.original_timestamp
                    else e.location_original_timestamp end as original_timestamp,
                case when e.location_timestamp_status is null then e.original_timezone
                    else e.location_original_timezone end as original_timezone,
                coalesce(e.location_timestamp_status, e.timestamp_status) as timestamp_status
            """.formatted(DEVICE_NAME, EVENT_TIME, SOURCE);
    private static final String ORDER = " order by " + EVENT_TIME + " asc nulls last, e.id asc";

    private static final RowMapper<Point> POINT = (row, index) -> {
        long id = row.getLong("id");
        Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        Timestamp time = row.getTimestamp("event_time", utc);
        Double accuracy = row.getObject("location_accuracy_meters", Double.class);
        if (accuracy != null && (!Double.isFinite(accuracy) || accuracy < 0)) {
            accuracy = null;
        }
        return new Point(id, id, row.getLong("case_id"), row.getLong("device_id"), row.getString("device_name"),
                row.getDouble("latitude"), row.getDouble("longitude"), time == null ? null : time.toInstant(),
                row.getString("location_source"), accuracy, row.getString("artifact_type"), row.getString("title"),
                row.getString("location"), row.getObject("source_file_id", Long.class), row.getString("source_record_ref"),
                row.getString("original_timestamp"), row.getString("original_timezone"), row.getString("timestamp_status"));
    };

    private final NamedParameterJdbcTemplate jdbc;

    public GeoRepository(DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setFetchSize(1000);
        this.jdbc = new NamedParameterJdbcTemplate(template);
    }

    public record Counts(long locations, long devices) {}

    public boolean hasDevice(long caseId, long deviceId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from device where id = :deviceId and investigation_case_id = :caseId)
                """, new MapSqlParameterSource("caseId", caseId).addValue("deviceId", deviceId), Boolean.class));
    }

    public Counts counts(long caseId, Filters filters) {
        Query query = query(caseId, filters);
        return jdbc.queryForObject("select count(*) as locations, count(distinct e.device_id) as devices " + query.sql(),
                query.params(), (row, index) -> new Counts(row.getLong("locations"), row.getLong("devices")));
    }

    public List<Point> points(long caseId, Filters filters, long offset, int size) {
        return points(caseId, filters, offset, size, null);
    }

    public List<Point> points(long caseId, Filters filters, long offset, int size, Collection<Long> evidenceIds) {
        Query query = query(caseId, filters);
        String selected = "";
        if (evidenceIds != null) {
            if (evidenceIds.isEmpty()) {
                return List.of();
            }
            selected = " and e.id in (:evidenceIds)";
            query.params().addValue("evidenceIds", evidenceIds);
        }
        query.params().addValue("offset", offset).addValue("size", size);
        return jdbc.query(POINT_SELECT + query.sql() + selected + ORDER + " limit :size offset :offset", query.params(), POINT);
    }

    public void forEachPoint(long caseId, Filters filters, Consumer<Point> consumer) {
        Query query = query(caseId, filters);
        jdbc.query(POINT_SELECT + query.sql() + ORDER, query.params(), row -> {
            consumer.accept(POINT.mapRow(row, 0));
        });
    }

    public Map<String, Long> bySource(long caseId, Filters filters) {
        return distribution(query(caseId, filters), "coalesce(" + SOURCE + ", 'Unknown')", "");
    }

    public Map<String, Long> byDay(long caseId, Filters filters) {
        return distribution(query(caseId, filters), "cast(cast(" + EVENT_TIME + " as date) as varchar)", " and " + EVENT_TIME + " is not null");
    }

    public List<String> artifactTypes(long caseId, Long deviceId) {
        Query query = query(caseId, new Filters(deviceId, null, null, null, null));
        return jdbc.queryForList("select distinct e.artifact_type " + query.sql()
                + " and e.artifact_type is not null and trim(e.artifact_type) <> '' order by e.artifact_type",
                query.params(), String.class);
    }

    private Map<String, Long> distribution(Query query, String group, String condition) {
        return jdbc.query("select " + group + " as label, count(*) as observations " + query.sql() + condition
                + " group by " + group + " order by label", query.params(), rows -> {
            Map<String, Long> results = new LinkedHashMap<>();
            while (rows.next()) {
                results.put(rows.getString("label"), rows.getLong("observations"));
            }
            return results;
        });
    }

    private Query query(long caseId, Filters filters) {
        var sql = new StringBuilder(FROM);
        var params = new MapSqlParameterSource("caseId", caseId);
        if (filters.deviceId() != null) {
            sql.append(" and e.device_id = :deviceId");
            params.addValue("deviceId", filters.deviceId());
        }
        if (filters.artifactType() != null && !filters.artifactType().isBlank()) {
            sql.append(" and lower(e.artifact_type) = :artifactType");
            params.addValue("artifactType", filters.artifactType().strip().toLowerCase(Locale.ROOT));
        }
        addTime(sql, params, "startTime", " >= ", filters.startTime());
        addTime(sql, params, "endTime", " <= ", filters.endTime());
        if (filters.search() != null && !filters.search().isBlank()) {
            sql.append(" and (");
            sql.append("lower(coalesce(e.title, '')) like :search escape '!'"
                    + " or lower(coalesce(e.location, '')) like :search escape '!'"
                    + " or lower(coalesce(e.artifact_type, '')) like :search escape '!'"
                    + " or lower(coalesce(" + SOURCE + ", '')) like :search escape '!'"
                    + " or lower(coalesce(e.source_record_ref, '')) like :search escape '!'"
                    + " or lower(" + DEVICE_NAME + ") like :search escape '!')");
            String search = filters.search().strip().toLowerCase(Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_");
            params.addValue("search", "%" + search + "%");
        }
        return new Query(sql.toString(), params);
    }

    private void addTime(StringBuilder sql, MapSqlParameterSource params, String name, String operator, Instant value) {
        if (value != null) {
            sql.append(" and ").append(EVENT_TIME).append(operator).append(':').append(name);
            params.addValue(name, java.time.LocalDateTime.ofInstant(value, java.time.ZoneOffset.UTC), java.sql.Types.TIMESTAMP);
        }
    }

    private record Query(String sql, MapSqlParameterSource params) {}
}
