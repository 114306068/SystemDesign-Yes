package tw.consent.repo;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.CheckField;

public interface CheckFieldRepo extends JpaRepository<CheckField, String> {
    List<CheckField> findByDocTypeKeyAndEnabledTrueOrderBySortOrder(String docTypeKey);

    List<CheckField> findByDocTypeKeyOrderBySortOrder(String docTypeKey);
}
