package com.fivebros.backend.ticket;

import static com.fivebros.backend.ticket.TicketController.actorId;
import static com.fivebros.backend.ticket.TicketController.isCustomer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.PositiveOrZero;

import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

import com.fivebros.backend.ticket.dto.TicketDtos.Attachment;

@RestController
@RequestMapping("/api/v1/tickets/{id}/attachments")
@PreAuthorize("hasAnyRole('CUSTOMER', 'MANAGER', 'EXPERT')")
public class TicketAttachmentController {
    private final TicketAttachments attachments;

    public TicketAttachmentController(TicketAttachments attachments) {
        this.attachments = attachments;
    }

    @PostMapping(consumes = {MediaType.APPLICATION_PDF_VALUE, MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE})
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(
            "hasRole('CUSTOMER') or (hasRole('MANAGER') and @ticketAccessService.canUploadForCustomer(#id, authentication.name))")
    public Attachment upload(
            @PathVariable UUID id,
            @RequestParam @PositiveOrZero long version,
            @RequestParam String fileName,
            JwtAuthenticationToken actor,
            HttpServletRequest request)
            throws IOException {
        return attachments.upload(
                id,
                actorId(actor),
                version,
                fileName,
                MediaType.parseMediaType(request.getContentType()),
                request.getInputStream());
    }

    @GetMapping
    public List<Attachment> list(@PathVariable UUID id, JwtAuthenticationToken actor) {
        return attachments.list(id, actorId(actor), isCustomer(actor));
    }

    @GetMapping("/{attachment}")
    public ResponseEntity<Resource> download(
            @PathVariable UUID id, @PathVariable UUID attachment, JwtAuthenticationToken actor) {
        var file = attachments.download(id, attachment, actorId(actor), isCustomer(actor));
        String disposition = ContentDisposition.attachment()
                .filename(file.metadata().fileName(), StandardCharsets.UTF_8)
                .build()
                .toString();
        return ResponseEntity.ok()
                .contentType(file.mediaType())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .header("X-Content-Type-Options", "nosniff")
                .body(file.resource());
    }

    @PostMapping("/{attachment}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(
            "hasRole('CUSTOMER') or (hasRole('MANAGER') and @ticketAccessService.canUploadForCustomer(#id, authentication.name))")
    public void remove(
            @PathVariable UUID id,
            @PathVariable UUID attachment,
            @RequestParam @PositiveOrZero long version,
            JwtAuthenticationToken actor) {
        attachments.remove(id, attachment, actorId(actor), version);
    }
}
