package tw.consent.repo;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.CorporateGroup;

public interface CorporateGroupRepo extends JpaRepository<CorporateGroup, Long> {
    Optional<CorporateGroup> findByName(String name);
}
