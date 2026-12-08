package tw.consent.repo;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.TermsVersion;

public interface TermsVersionRepo extends JpaRepository<TermsVersion, Long> {
    Optional<TermsVersion> findByContentHash(String contentHash);

    List<TermsVersion> findTop200ByOrderByHitsDesc();
}
