package com.fivebros.backend.account.dto;

import com.fivebros.backend.account.CustomerProfile;

public record CustomerProfileResponse(String displayName, String phone) {

    public static CustomerProfileResponse from(CustomerProfile profile) {
        return profile == null ? null : new CustomerProfileResponse(profile.getDisplayName(), profile.getPhone());
    }
}
