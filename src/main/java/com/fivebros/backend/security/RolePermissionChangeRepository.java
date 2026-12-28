package com.fivebros.backend.security;

import org.springframework.data.jpa.repository.JpaRepository;

interface RolePermissionChangeRepository extends JpaRepository<RolePermissionChange, Role> {}
