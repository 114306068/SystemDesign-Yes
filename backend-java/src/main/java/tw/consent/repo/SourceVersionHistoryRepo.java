package tw.consent.repo;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.SourceVersionHistory;

public interface SourceVersionHistoryRepo extends JpaRepository<SourceVersionHistory, Long> {
    List<SourceVersionHistory> findByVersionId(Long versionId);

    List<SourceVersionHistory> findBySourceIdAndVersionIdAndSupersededAtIsNull(Long sourceId, Long versionId);
}
