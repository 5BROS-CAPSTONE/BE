package com.fivebros.backend.common.error;

import org.springframework.http.HttpStatus;

/**
 * Dữ liệu có thật nhưng người gọi không được biết là có. Trả 404 giống hệt khi không tồn tại, còn nhật ký vẫn ghi
 * một lần bị từ chối quyền với {@code deniedReason}.
 */
public class HiddenResourceException extends ApiException {

    private final String deniedReason;

    public HiddenResourceException(ApiException notFound, String deniedReason) {
        super(HttpStatus.NOT_FOUND, notFound.code(), notFound.getMessage());
        this.deniedReason = deniedReason;
    }

    public String deniedReason() {
        return deniedReason;
    }
}
