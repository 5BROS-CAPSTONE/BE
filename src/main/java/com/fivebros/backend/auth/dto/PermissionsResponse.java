package com.fivebros.backend.auth.dto;

import java.util.List;

import com.fivebros.backend.security.Role;

/** Role hiện tại của người đang đăng nhập và các permission của role đó, sắp xếp tăng dần. */
public record PermissionsResponse(Role role, List<String> permissions) {}
