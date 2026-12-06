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

    /** 待審核清單：無法判斷、或有人回報的欄位（已人工確認的除外） */
    @Query("""
            select r from AnalysisResult r
            where (r.status = 'undetermined' or r.id in :reportedIds) and r.confidence <> 'confirmed'
            """)
    List<AnalysisResult> findReviewQueue(Collection<Long> reportedIds);
}
