package com.fivebros.backend.ticket;

import java.io.IOException;

import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;

/** Nơi giữ nội dung file đính kèm. Database chỉ giữ tên, loại, dung lượng và khoá của file. */
public interface AttachmentStorage {
    /** Máy hoặc server chưa đặt nơi lưu file thì trả false. */
    default boolean configured() {
        return true;
    }

    void save(String key, byte[] content, MediaType type) throws IOException;

    /** @return null khi không có file */
    Resource load(String key) throws IOException;

    void delete(String key) throws IOException;
}
