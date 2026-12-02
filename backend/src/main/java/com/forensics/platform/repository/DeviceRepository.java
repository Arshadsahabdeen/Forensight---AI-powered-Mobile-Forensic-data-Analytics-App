package com.forensics.platform.repository;

import com.forensics.platform.entity.Device;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;

public interface DeviceRepository extends JpaRepository<Device, Long>, JpaSpecificationExecutor<Device> {
    List<Device> findByInvestigationCaseId(Long caseId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Device d where d.id = :id")
    Optional<Device> findLockedById(Long id);

    void deleteByInvestigationCaseId(Long caseId);

    Optional<Device> findByInvestigationCaseIdAndImei(Long caseId, String imei);

    boolean existsByInvestigationCaseIdAndImeiIgnoreCase(Long caseId, String imei);
}
