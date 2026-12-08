package tw.consent.model;

import java.io.Serializable;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/** 勾選框與條款網址的多對多關係。 */
@Entity
@Table(name = "consent_item_documents")
@IdClass(ConsentItemDocument.Key.class)
public class ConsentItemDocument {
    @Id
    @Column(name = "consent_item_id")
    public Long consentItemId;

    @Id
    @Column(name = "source_id")
    public Long sourceId;

    public ConsentItemDocument() {}

    public ConsentItemDocument(Long consentItemId, Long sourceId) {
        this.consentItemId = consentItemId;
        this.sourceId = sourceId;
    }

    public static class Key implements Serializable {
        public Long consentItemId;
        public Long sourceId;

        public Key() {}

        public Key(Long consentItemId, Long sourceId) {
            this.consentItemId = consentItemId;
            this.sourceId = sourceId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(consentItemId, k.consentItemId)
                    && Objects.equals(sourceId, k.sourceId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(consentItemId, sourceId);
        }
    }
}
