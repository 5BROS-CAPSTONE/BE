package com.fivebros.backend.fleet;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.ticket.AttachmentStorage;

/** Giữ file SoH gốc của mỗi lần import, chung nơi lưu với file đính kèm của phiếu. */
@Component
class BatterySohFiles {
    private static final Logger log = LoggerFactory.getLogger(BatterySohFiles.class);

    private final AttachmentStorage storage;

    BatterySohFiles(AttachmentStorage storage) {
        this.storage = storage;
    }

    record Download(String fileName, Resource resource, MediaType mediaType) {}

    /**
     * Gọi trong transaction của lần import; import bị huỷ thì file cũng được xoá.
     *
     * @return khoá của file, hoặc mã băm nội dung khi server chưa đặt nơi lưu file
     */
    String keep(UUID batch, BatterySohImportFile file) {
        if (!storage.configured()) {
            log.warn("File storage is not configured, SoH import {} keeps only the file hash", batch);
            return file.reference();
        }
        String key = "soh-" + batch + file.format().extension;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) discard(key);
            }
        });
        try {
            storage.save(key, file.content(), file.format().mediaType);
        } catch (IOException e) {
            throw unavailable(e);
        }
        return key;
    }

    /** Lần import cũ chỉ có mã băm nên không có file để tải. */
    Download open(BatteryRecords.ImportFile file) {
        var format = Arrays.stream(BatterySohImportFile.Format.values())
                .filter(type -> file.key().endsWith(type.extension))
                .findFirst()
                .orElseThrow(BatterySohFiles::missing);
        Resource resource;
        try {
            resource = storage.load(file.key());
        } catch (IOException e) {
            throw unavailable(e);
        }
        if (resource == null) throw missing();
        var day = LocalDate.ofInstant(file.importedAt(), BatterySohService.BUSINESS_ZONE);
        return new Download("soh-" + day + format.extension, resource, format.mediaType);
    }

    static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "SOH_IMPORT_FILE_NOT_FOUND", "SoH import file not found");
    }

    private void discard(String key) {
        try {
            storage.delete(key);
        } catch (IOException | ApiException e) {
            log.warn("Could not remove the file of a failed SoH import", e);
        }
    }

    private static ApiException unavailable(IOException cause) {
        log.warn("SoH import file storage failed", cause);
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ATTACHMENT_STORAGE_UNAVAILABLE", "Document storage is unavailable");
    }
}
