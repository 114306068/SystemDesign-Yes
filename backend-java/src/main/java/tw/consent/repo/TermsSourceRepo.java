package tw.consent.repo;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.TermsSource;

public interface TermsSourceRepo extends JpaRepository<TermsSource, Long> {
    Optional<TermsSource> findByUrl(String url);
}
