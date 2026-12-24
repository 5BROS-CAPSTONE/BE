package com.fivebros.backend.mission.dto;

import java.util.List;
import java.util.Set;

import com.fivebros.backend.mission.DepartureMode;
import com.fivebros.backend.mission.RequiredField;

/** Phần Admin khai báo, giống nhau khi thêm và khi sửa. */
public interface MissionTypeDetails {
    String name();

    String description();

    Set<RequiredField> requiredFields();

    Set<DepartureMode> departureModes();

    DepartureMode defaultDepartureMode();

    List<OperatingParameter> operatingParameters();
}
