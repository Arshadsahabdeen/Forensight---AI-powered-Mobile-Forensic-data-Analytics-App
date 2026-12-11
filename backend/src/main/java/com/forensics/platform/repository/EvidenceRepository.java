package com.forensics.platform.repository;

import com.forensics.platform.entity.Evidence;
import com.forensics.platform.entity.TimestampStatus;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

public interface EvidenceRepository
        extends JpaRepository<Evidence, Long>, JpaSpecificationExecutor<Evidence> {
    interface BatchRecord {
        Long getEvidenceId();
        Long getDeviceId();
        Long getFileId();
        String getArtifactType();
        String getSource();
        String getTarget();
        String getPhoneNumber();
        String getContent();
        String getApplicationSource();
        String getCommunicationGroup();
        Instant getEventTime();
        TimestampStatus getTimestampStatus();
        String getSourceRecordRef();
        String getMediaSha256();
        boolean getMediaHashVerified();
    }

    String BATCH_FIELDS = """
            e.id as evidenceId, e.device.id as deviceId,
            e.artifactType as artifactType, e.source as source, e.target as target,
            e.phoneNumber as phoneNumber, e.content as content, e.applicationSource as applicationSource,
            e.communicationGroup as communicationGroup, e.eventTime as eventTime, e.timestampStatus as timestampStatus
            """;
    String BATCH_ARTIFACTS = """
            and e.artifactType in ('CONTACT', 'CALL', 'CHAT', 'SMS', 'EMAIL', 'ACCOUNT', 'PHOTO', 'VIDEO', 'WIFI_LOCATION')
            order by e.id
            """;

    @QueryHints(@QueryHint(name = "org.hibernate.fetchSize", value = "512"))
    @Query("select e.sourceFile.id as fileId, e.sourceRecordRef as sourceRecordRef, "
            + " e.mediaSha256 as mediaSha256, e.mediaHashVerified as mediaHashVerified, " + BATCH_FIELDS
            + " from Evidence e where e.sourceFile.id in :fileIds " + BATCH_ARTIFACTS)
    Stream<BatchRecord> streamBatchRecords(@Param("fileIds") Collection<Long> fileIds);

    @QueryHints(@QueryHint(name = "org.hibernate.fetchSize", value = "512"))
    @Query("select o.fileId as fileId, o.sourceRecordRef as sourceRecordRef, "
            + " o.mediaSha256 as mediaSha256, o.mediaHashVerified as mediaHashVerified, " + BATCH_FIELDS
            + " from EvidenceOccurrence o join Evidence e on o.evidenceId = e.id where o.fileId in :fileIds " + BATCH_ARTIFACTS)
    Stream<BatchRecord> streamBatchDuplicates(@Param("fileIds") Collection<Long> fileIds);

    @Override
    @EntityGraph(attributePaths = {"device", "device.investigationCase", "sourceFile"})
    Page<Evidence> findAll(Specification<Evidence> specification, Pageable pageable);

    @Override
    @EntityGraph(attributePaths = {"device", "device.investigationCase", "sourceFile"})
    List<Evidence> findAll(Specification<Evidence> specification);

    @EntityGraph(attributePaths = {"device", "device.investigationCase", "sourceFile"})
    Optional<Evidence> findWithDetailsById(Long id);

    @EntityGraph(attributePaths = {"device", "sourceFile"})
    Optional<Evidence> findByIdAndDeviceInvestigationCaseId(Long id, Long caseId);

    @EntityGraph(attributePaths = {"device", "device.investigationCase", "sourceFile"})
    List<Evidence> findByIdIn(Collection<Long> ids);

    @EntityGraph(attributePaths = "device")
    List<Evidence> findByDeviceInvestigationCaseId(Long caseId);

    /**
     * All records of a case with the associations needed for timeline/correlation building.
     */
    @Query("""
            select e from Evidence e
            join fetch e.device d
            join fetch d.investigationCase c
            left join fetch e.sourceFile f
            where c.id = :caseId
            """)
    List<Evidence> findAllForCase(@Param("caseId") Long caseId);

    @Query("""
            select new com.forensics.platform.dto.ContradictionDtos$Observation(
              e.id, d.id, d.deviceName, e.artifactType, f.id, e.sourceRecordRef, e.eventTime, e.timestampStatus,
              e.locationEventTime, e.locationTimestampStatus, e.latitude, e.longitude, e.locationAccuracyMeters,
              e.source, e.target, e.applicationSource, e.communicationDirection, e.callDurationSeconds)
            from Evidence e join e.device d left join e.sourceFile f
            where d.investigationCase.id = :caseId and e.artifactType in ('LOCATION', 'CALL')
            order by e.id desc
            """)
    List<com.forensics.platform.dto.ContradictionDtos.Observation> findForContradictionScan(
            @Param("caseId") long caseId, Pageable pageable);

    interface AssistantIdentifierRow {
        Long getEvidenceId();
        Long getCaseId();
        String getCaseNumber();
        String getCaseTitle();
        String getSource();
        String getTarget();
        String getPhoneNumber();
    }

    @Query("""
            select e.id as evidenceId, c.id as caseId, c.caseNumber as caseNumber, c.title as caseTitle,
                   e.source as source, e.target as target, e.phoneNumber as phoneNumber
            from Evidence e join e.device d join d.investigationCase c
            where c.id <> :caseId and (:unrestricted = true or c.id in :visible)
                  and (e.source is not null or e.target is not null or e.phoneNumber is not null)
            order by e.id desc
            """)
    List<AssistantIdentifierRow> findAssistantComparisonRows(@Param("caseId") long caseId,
            @Param("unrestricted") boolean unrestricted, @Param("visible") Collection<Long> visible, Pageable pageable);

    long countByDeviceId(Long deviceId);

    long countByDeviceIdAndEventTimeIsNotNull(Long deviceId);

    long countByDeviceInvestigationCaseId(Long caseId);

    long countBySourceFileId(Long sourceFileId);

    List<Evidence> findBySourceFileIdOrderById(Long sourceFileId);

    List<Evidence> findByDeviceId(Long deviceId);

    boolean existsByDeviceIdAndRecordHash(Long deviceId, String recordHash);

    interface StoredRecordHash {
        Long getId();
        String getHash();
        Long getFileId();
    }

    @Query("""
            select e.id as id, e.recordHash as hash, e.sourceFile.id as fileId
            from Evidence e where e.device.id = :deviceId and e.recordHash is not null order by e.id
            """)
    List<StoredRecordHash> findRecordHashesForDevice(@Param("deviceId") Long deviceId);

    long countByCreatedAtBetween(Instant start, Instant end);

    @Query("select count(e) from Evidence e where e.device.investigationCase.id in :caseIds")
    long countForCases(@Param("caseIds") Collection<Long> caseIds);

    @Query("""
        select e.artifactType, count(e)
        from Evidence e
        group by e.artifactType
        order by count(e) desc
    """)
    List<Object[]> countByArtifactType();

    @Query("""
        select e.artifactType, count(e)
        from Evidence e
        where e.device.investigationCase.id = :caseId
        group by e.artifactType
        order by count(e) desc
    """)
    List<Object[]> countByArtifactTypeForCase(@Param("caseId") Long caseId);

    @Query("select distinct e.artifactType from Evidence e where e.artifactType is not null order by e.artifactType")
    List<String> findDistinctArtifactTypes();
}
