package tw.consent.repo;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import tw.consent.model.AnalysisResult;

public interface AnalysisResultRepo extends JpaRepository<AnalysisResult, Long> {
    List<AnalysisResult> findByVersionId(Long versionId);

    long countByStatus(String status);

    @Query("select r.confidence, count(r) from AnalysisResult r group by r.confidence")
    List<Object[]> countByConfidence();

    /** 待審核清單：狀態為 status、或有人回報的欄位（確定程度為 excludedConfidence 的除外） */
    @Query("""
            select r from AnalysisResult r
            where (r.status = :status or r.id in :reportedIds) and r.confidence <> :excludedConfidence
            """)
    List<AnalysisResult> findReviewQueue(String status, Collection<Long> reportedIds, String excludedConfidence);
}
