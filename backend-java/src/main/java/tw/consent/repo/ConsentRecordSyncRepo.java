package tw.consent.repo;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import tw.consent.model.ConsentRecordSync;

public interface ConsentRecordSyncRepo extends JpaRepository<ConsentRecordSync, Long> {
    List<ConsentRecordSync> findByDeviceIdOrderById(String deviceId);

    @Modifying
    @Query("delete from ConsentRecordSync r where r.deviceId = :deviceId")
    void deleteByDeviceId(String deviceId);
}
