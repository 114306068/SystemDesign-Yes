package tw.consent.repo;

import org.springframework.data.jpa.repository.JpaRepository;

import tw.consent.model.ConsentItemDocument;

public interface ConsentItemDocumentRepo extends JpaRepository<ConsentItemDocument, ConsentItemDocument.Key> {}
