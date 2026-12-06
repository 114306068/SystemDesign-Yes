package tw.consent.repo;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.Website;

public interface WebsiteRepo extends JpaRepository<Website, Long> {
    Optional<Website> findByDomain(String domain);
}
