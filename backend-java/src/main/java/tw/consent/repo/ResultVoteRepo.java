package tw.consent.repo;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.ResultVote;

public interface ResultVoteRepo extends JpaRepository<ResultVote, Long> {
    boolean existsByResultIdAndDeviceId(Long resultId, String deviceId);
}
