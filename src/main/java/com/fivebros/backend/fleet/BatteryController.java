package com.fivebros.backend.fleet;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.fivebros.backend.common.PageResponse;
import com.fivebros.backend.fleet.dto.BatteryDtos.*;

@Validated
@RestController
@RequestMapping("/api/v1")
@Tag(
        name = "Fleet - Batteries",
        description = "Battery inventory, installations and SoH; TECHNICIAN writes, ADMIN reads.")
public class BatteryController {
    private final BatteryService batteries;
    private final BatterySohService soh;

    public BatteryController(BatteryService batteries, BatterySohService soh) {
        this.batteries = batteries;
        this.soh = soh;
    }

    @GetMapping("/batteries")
    @PreAuthorize("hasAuthority('battery:read')")
    public PageResponse<BatterySummary> list(
            @RequestParam(defaultValue = "") @Size(max = 100) String search,
            @RequestParam(required = false) Status status,
            @RequestParam(required = false) UUID uavProfileId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return batteries.list(search, status, uavProfileId, page, size);
    }

    @GetMapping("/batteries/{id}")
    @PreAuthorize("hasAuthority('battery:read')")
    public BatteryDetails get(@PathVariable UUID id) {
        return batteries.get(id);
    }

    @GetMapping("/batteries/{id}/soh-history")
    @PreAuthorize("hasAuthority('battery:read')")
    public List<SohReading> sohHistory(@PathVariable UUID id) {
        return soh.history(id);
    }

    @PostMapping("/batteries/{id}/soh")
    @PreAuthorize("hasAuthority('battery:update')")
    public ResponseEntity<SohUpdate> recordSoh(
            @PathVariable UUID id, @Valid @RequestBody RecordSoh request, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(201).body(soh.record(UUID.fromString(jwt.getSubject()), id, request));
    }

    @PostMapping(path = "/batteries/soh/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('battery:update')")
    public ResponseEntity<SohImportResult> importSoh(
            @RequestPart("file") MultipartFile file, @AuthenticationPrincipal Jwt jwt) {
        var result = soh.importReadings(UUID.fromString(jwt.getSubject()), BatterySohImportFile.parse(file));
        return ResponseEntity.status(result.errors().isEmpty() ? 201 : 400).body(result);
    }

    /** File gốc của một lần import, để đối chiếu với số đã lưu. */
    @GetMapping("/batteries/soh/imports/{batch}/file")
    @PreAuthorize("hasAuthority('battery:read')")
    public ResponseEntity<Resource> importedFile(@PathVariable UUID batch) {
        var file = soh.importedFile(batch);
        return ResponseEntity.ok()
                .contentType(file.mediaType())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + file.fileName())
                .header("X-Content-Type-Options", "nosniff")
                .body(file.resource());
    }

    @GetMapping(value = "/batteries/soh/template", produces = "text/csv")
    @PreAuthorize("hasAuthority('battery:read')")
    public ResponseEntity<String> sohTemplate() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=soh-template.csv")
                .body(BatterySohImportFile.HEADER + "\r\n");
    }

    @PostMapping("/batteries")
    @PreAuthorize("hasAuthority('battery:create')")
    public ResponseEntity<BatterySummary> create(
            @Valid @RequestBody CreateBattery request, @AuthenticationPrincipal Jwt jwt) {
        BatterySummary battery = batteries.create(UUID.fromString(jwt.getSubject()), request);
        return ResponseEntity.created(URI.create("/api/v1/batteries/" + battery.id()))
                .body(battery);
    }

    @PutMapping("/batteries/{id}")
    @PreAuthorize("hasAuthority('battery:update')")
    public BatterySummary update(
            @PathVariable UUID id, @Valid @RequestBody UpdateBattery request, @AuthenticationPrincipal Jwt jwt) {
        return batteries.update(UUID.fromString(jwt.getSubject()), id, request);
    }

    @PostMapping("/batteries/{id}/retire")
    @PreAuthorize("hasAuthority('battery:update')")
    public BatterySummary retire(
            @PathVariable UUID id, @Valid @RequestBody RetireBattery request, @AuthenticationPrincipal Jwt jwt) {
        return batteries.retire(UUID.fromString(jwt.getSubject()), id, request);
    }

    @GetMapping("/drones/{id}/batteries")
    @PreAuthorize("hasAuthority('battery:read')")
    public BatterySet batterySet(@PathVariable UUID id) {
        return batteries.getBatterySet(id);
    }

    @PostMapping("/drones/{id}/batteries")
    @PreAuthorize("hasAuthority('battery:update')")
    public BatterySet install(
            @PathVariable UUID id, @Valid @RequestBody InstallBatteries request, @AuthenticationPrincipal Jwt jwt) {
        return batteries.install(UUID.fromString(jwt.getSubject()), id, request);
    }

    @PutMapping("/drones/{id}/batteries/{batteryId}")
    @PreAuthorize("hasAuthority('battery:update')")
    public BatterySet replace(
            @PathVariable UUID id,
            @PathVariable UUID batteryId,
            @Valid @RequestBody ReplaceBattery request,
            @AuthenticationPrincipal Jwt jwt) {
        return batteries.replace(UUID.fromString(jwt.getSubject()), id, batteryId, request);
    }

    @DeleteMapping("/drones/{id}/batteries/{batteryId}")
    @PreAuthorize("hasAuthority('battery:update')")
    public BatterySet detach(
            @PathVariable UUID id,
            @PathVariable UUID batteryId,
            @RequestParam(required = false) @Size(max = 2000) String reason,
            @AuthenticationPrincipal Jwt jwt) {
        return batteries.detach(UUID.fromString(jwt.getSubject()), id, batteryId, reason);
    }
}
