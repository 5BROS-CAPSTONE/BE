package com.fivebros.backend.mission;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Thông tin khách phải khai thêm trong parameters của phiếu. Cánh đồng, mục tiêu và ngày mong muốn không có ở đây
 * vì là cột riêng của phiếu và luôn bắt buộc; đưa vào required_field_schema thì khách không gửi được phiếu.
 */
public enum RequiredField {
    TARGET_AREA("targetArea"),
    CROP_TYPE("cropType"),
    CROP_STAGE("cropStage"),
    TIME_WINDOW("timeWindow"),
    MATERIAL("material"),
    NOTE("note"),
    /** Mục đích của Phun, Tưới; mục tiêu của Khảo sát. */
    PURPOSE("purpose"),
    /** Kết quả khách muốn nhận sau khi khảo sát. */
    EXPECTED_OUTPUT("expectedOutput"),
    /** Tổng dung dịch phun, lít. */
    SPRAY_VOLUME("sprayVolumeL"),
    /** Tổng lượng nước tưới, lít. */
    WATER_VOLUME("waterVolumeL"),
    /** Tổng khối lượng phân, kg. */
    FERTILIZER_MASS("fertilizerMassKg");

    private final String key;

    RequiredField(String key) {
        this.key = key;
    }

    @JsonValue
    public String key() {
        return key;
    }
}
