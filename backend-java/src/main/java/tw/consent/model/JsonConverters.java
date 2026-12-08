package tw.consent.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** 把清單、物件以 JSON 文字存進資料庫（對應 Python 版的 JSON 欄位）。 */
public final class JsonConverters {

    private JsonConverters() {}

    static final ObjectMapper JSON = new ObjectMapper();

    @Converter
    public static class StringList implements AttributeConverter<List<String>, String> {
        @Override
        public String convertToDatabaseColumn(List<String> value) {
            try {
                return JSON.writeValueAsString(value == null ? List.of() : value);
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
        }

        @Override
        public List<String> convertToEntityAttribute(String db) {
            try {
                return db == null ? new ArrayList<>() : JSON.readValue(db, new TypeReference<List<String>>() {});
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
        }
    }

    @Converter
    public static class ObjectMap implements AttributeConverter<Map<String, Object>, String> {
        @Override
        public String convertToDatabaseColumn(Map<String, Object> value) {
            try {
                return JSON.writeValueAsString(value == null ? Map.of() : value);
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
        }

        @Override
        public Map<String, Object> convertToEntityAttribute(String db) {
            try {
                return db == null ? new LinkedHashMap<>()
                        : JSON.readValue(db, new TypeReference<LinkedHashMap<String, Object>>() {});
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
        }
    }
}
