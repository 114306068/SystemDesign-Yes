package tw.consent.repo;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.CorrectionLog;

public interface CorrectionLogRepo extends JpaRepository<CorrectionLog, Long> {
    List<CorrectionLog> findByResultIdOrderById(Long resultId);
}
