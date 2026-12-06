package tw.consent.repo;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.DocType;

public interface DocTypeRepo extends JpaRepository<DocType, String> {}
