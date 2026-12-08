package tw.consent.repo;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.ErrorReport;

public interface ErrorReportRepo extends JpaRepository<ErrorReport, Long> {
    List<ErrorReport> findByStatus(String status);

    List<ErrorReport> findByResultIdAndStatus(Long resultId, String status);

    long countByResultIdAndStatus(Long resultId, String status);

    long countByStatus(String status);
}
