package com.fivebros.backend.security.dto;

import java.time.Instant;
import java.util.List;

import com.fivebros.backend.security.Role;

public record RoleResponse(
        Role name,
        String label,
        /** Quyền đang có hiệu lực. */
        List<String> permissions,
        /** Quyền khi chưa ai chỉnh, dùng cho nút Khôi phục mặc định. */
        List<String> defaultPermissions,
        /** Quyền Admin được thêm hoặc bỏ; rỗng nghĩa là vai trò này bị khóa. */
        List<String> adjustablePermissions,
        /** Ba trường sau là null với vai trò bị khóa; tên và thời điểm là null khi chưa ai chỉnh. */
        String updatedByName,
        Instant updatedAt,
        Long version) {}
