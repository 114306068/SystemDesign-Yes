package tw.consent.service;

import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tw.consent.analysis.FieldAnswer;
import tw.consent.config.AppSettings;
import tw.consent.model.AnalysisResult.Confidence;
import tw.consent.model.AnalysisResult;
import tw.consent.model.ErrorReport;
import tw.consent.model.ResultVote;
import tw.consent.repo.AnalysisResultRepo;
import tw.consent.repo.ErrorReportRepo;
import tw.consent.repo.ResultVoteRepo;

/**
 * 使用者對分析結果的回饋：確認「原文確實這樣寫」，或回報錯誤。
 *
 * <p>確定程度的規則：AI 初判或規則判斷的結果，累積足夠多使用者確認、且沒有待處理的回報時，
 * 升為「使用者已確認」；之後只要有人回報錯誤，就降回「AI 初判」並排入管理員審核。
 */
@Service
public class FeedbackService {

    private final AppSettings settings;
    private final CardBuilder cards;
    private final AnalysisResultRepo results;
    private final ResultVoteRepo votes;
    private final ErrorReportRepo reports;

    public FeedbackService(AppSettings settings, CardBuilder cards, AnalysisResultRepo results, ResultVoteRepo votes,
                           ErrorReportRepo reports) {
        this.settings = settings;
        this.cards = cards;
        this.results = results;
        this.votes = votes;
        this.reports = reports;
    }

    /** 使用者點「原文確實這樣寫」。同一台裝置只算一次。 */
    @Transactional
    public Map<String, Object> confirm(Long resultId, String deviceId) {
        AnalysisResult result = findResult(results, resultId);
        if (!votes.existsByResultIdAndDeviceId(resultId, deviceId)) {
            ResultVote v = new ResultVote();
            v.resultId = resultId;
            v.deviceId = deviceId;
            votes.save(v);
            result.confirmVotes += 1;
            long pending = reports.countByResultIdAndStatus(resultId, ErrorReport.Status.PENDING);
            if ((Confidence.AI.equals(result.confidence) || Confidence.RULES.equals(result.confidence))
                    && !FieldAnswer.UNDETERMINED.equals(result.status)
                    && result.confirmVotes >= settings.getCommunityConfirmThreshold()
                    && pending == 0) {
                result.confidence = Confidence.COMMUNITY;
            }
            results.save(result);
        }
        return cards.resultToMap(result);
    }

    /** 使用者回報分析錯誤，排入管理員審核。 */
    @Transactional
    public void report(Long resultId, String deviceId, String message) {
        AnalysisResult result = findResult(results, resultId);
        ErrorReport r = new ErrorReport();
        r.resultId = resultId;
        r.deviceId = deviceId;
        r.message = message;
        reports.save(r);
        // 有人回報的結果，不再顯示為「使用者已確認」
        if (Confidence.COMMUNITY.equals(result.confidence)) {
            result.confidence = Confidence.AI;
            results.save(result);
        }
    }

    static AnalysisResult findResult(AnalysisResultRepo results, Long id) {
        return results.findById(id).orElseThrow(() -> ServiceException.notFound("找不到這筆結果"));
    }
}
