package tw.consent.service;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tw.consent.model.ConsentRecordSync;
import tw.consent.repo.ConsentRecordSyncRepo;

/**
 * 同意紀錄同步（DFD 4.0 的伺服器端，D3 同意紀錄）。
 * 同意紀錄預設只存在使用者的瀏覽器；使用者主動開啟同步時才會用到，並可隨時刪除伺服器上的副本。
 */
@Service
public class ConsentSyncService {

    private final ConsentRecordSyncRepo consentRecords;

    public ConsentSyncService(ConsentRecordSyncRepo consentRecords) {
        this.consentRecords = consentRecords;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> records(String deviceId) {
        checkDeviceId(deviceId);
        return consentRecords.findByDeviceIdOrderById(deviceId).stream().map(r -> r.data).toList();
    }

    /** 上傳本機的同意紀錄（整批覆蓋），回傳收到幾筆。 */
    @Transactional
    public int replace(String deviceId, List<Map<String, Object>> records) {
        checkDeviceId(deviceId);
        consentRecords.deleteByDeviceId(deviceId);
        for (Map<String, Object> rec : records) {
            String rid = String.valueOf(rec.getOrDefault("id", ""));
            rid = rid.length() > 64 ? rid.substring(0, 64) : rid;
            if (!rid.isEmpty()) {
                ConsentRecordSync s = new ConsentRecordSync();
                s.deviceId = deviceId;
                s.recordId = rid;
                s.data = rec;
                consentRecords.save(s);
            }
        }
        return records.size();
    }

    @Transactional
    public void delete(String deviceId) {
        checkDeviceId(deviceId);
        consentRecords.deleteByDeviceId(deviceId);
    }

    private static void checkDeviceId(String deviceId) {
        if (deviceId == null || deviceId.length() < 8 || deviceId.length() > 64) {
            throw new ServiceException(ServiceException.Reason.UNPROCESSABLE, "X-Device-Id 長度須為 8 到 64 個字");
        }
    }
}
