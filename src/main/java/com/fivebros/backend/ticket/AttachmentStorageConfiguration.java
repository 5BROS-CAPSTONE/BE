package com.fivebros.backend.ticket;

import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import com.fivebros.backend.common.error.ApiException;

/** Có đủ cấu hình Supabase thì dùng Supabase Storage, không thì dùng thư mục, thiếu cả hai thì báo chưa cấu hình. */
@Configuration
class AttachmentStorageConfiguration {
    @Bean
    AttachmentStorage attachmentStorage(
            @Value("${SUPABASE_STORAGE_URL:}") String url,
            @Value("${SUPABASE_STORAGE_KEY:}") String key,
            @Value("${SUPABASE_STORAGE_BUCKET:}") String bucket,
            @Value("${S8_ATTACHMENT_DIRECTORY:}") String directory) {
        long given =
                Stream.of(url, key, bucket).filter(value -> !value.isBlank()).count();
        if (given == 3) return new SupabaseAttachmentStorage(url, key, bucket);
        if (given > 0) {
            throw new IllegalStateException(
                    "Set all of SUPABASE_STORAGE_URL, SUPABASE_STORAGE_KEY and SUPABASE_STORAGE_BUCKET, or none");
        }
        return directory.isBlank() ? new NotConfigured() : new DirectoryAttachmentStorage(directory);
    }

    private static class NotConfigured implements AttachmentStorage {
        @Override
        public boolean configured() {
            return false;
        }

        @Override
        public void save(String key, byte[] content, MediaType type) {
            throw unavailable();
        }

        @Override
        public Resource load(String key) {
            throw unavailable();
        }

        @Override
        public void delete(String key) {
            throw unavailable();
        }

        private static ApiException unavailable() {
            return new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ATTACHMENT_STORAGE_UNAVAILABLE",
                    "Ticket document storage is not configured");
        }
    }
}
