package tw.consent.repo;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.ConsentItem;

public interface ConsentItemRepo extends JpaRepository<ConsentItem, Long> {
    Optional<ConsentItem> findByWebsiteIdAndTextHash(Long websiteId, String textHash);
}
