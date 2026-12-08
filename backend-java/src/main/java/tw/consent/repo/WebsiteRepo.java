package tw.consent.repo;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.Website;

public interface WebsiteRepo extends JpaRepository<Website, Long> {
    Optional<Website> findByDomain(String domain);

    /** 依網域找網站，第一次出現的網域就新增一筆（預設允許自動分析） */
    default Website findOrCreate(String domain) {
        return findByDomain(domain).orElseGet(() -> {
            Website w = new Website();
            w.domain = domain;
            return save(w);
        });
    }
}
