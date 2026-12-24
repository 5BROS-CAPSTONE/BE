package com.fivebros.backend.mission;

import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.MapKeyEnumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Loại nhiệm vụ khách được đặt (CFG-01) và năng lực drone cần có để làm được (CFG-02). */
@Entity
@Table(name = "mission_types")
public class MissionType {

    @Id
    UUID id;

    /** Không đổi sau khi tạo: phiếu và nhật ký đã tham chiếu mã này. */
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    String code;

    @Column(nullable = false, columnDefinition = "text")
    String name;

    @Column(columnDefinition = "text")
    String description;

    /** Dạng {"required": [...], "properties": {...}}; TicketRequirements đọc để kiểm tra phiếu khi khách gửi. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    String requiredFieldSchema;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    String operatingParameters;

    @Column(name = "is_active", nullable = false)
    boolean active;

    /** Chế độ xuất phát được dùng; giá trị true là chế độ mặc định. */
    @ElementCollection
    @BatchSize(size = 100)
    @CollectionTable(name = "mission_type_departure_modes", joinColumns = @JoinColumn(name = "mission_type_id"))
    @MapKeyColumn(name = "departure_mode", columnDefinition = "text")
    @MapKeyEnumerated(EnumType.STRING)
    @Column(name = "default_mode", nullable = false)
    Map<DepartureMode, Boolean> departureModes = new EnumMap<>(DepartureMode.class);

    @ElementCollection
    @BatchSize(size = 100)
    @CollectionTable(name = "mission_type_capabilities", joinColumns = @JoinColumn(name = "mission_type_id"))
    @Column(name = "capability", nullable = false, length = 64)
    Set<String> capabilities = new TreeSet<>();

    @Version
    Long version;

    protected MissionType() {}

    MissionType(String code) {
        this.id = UUID.randomUUID();
        this.code = code;
        this.active = true;
    }

    void useDepartureModes(Collection<DepartureMode> modes, DepartureMode defaultMode) {
        departureModes.keySet().retainAll(modes);
        modes.forEach(mode -> departureModes.put(mode, mode == defaultMode));
    }
}
