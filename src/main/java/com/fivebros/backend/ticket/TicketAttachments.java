package com.fivebros.backend.ticket;

import static com.fivebros.backend.ticket.TicketRequirements.invalid;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import com.fivebros.backend.audit.AuditCodes;
import com.fivebros.backend.common.error.ApiException;
import com.fivebros.backend.settings.SystemSettings;
import com.fivebros.backend.settings.SystemSettingsService;
import com.fivebros.backend.ticket.dto.TicketDtos.Attachment;
import com.fivebros.backend.ticket.dto.TicketDtos.FieldAction;
import com.fivebros.backend.ticket.dto.TicketDtos.Kind;

@Service
class TicketAttachments {
    private static final Logger log = LoggerFactory.getLogger(TicketAttachments.class);
    private final TicketService tickets;
    private final TicketData data;
    private final ObjectMapper json;
    private final SystemSettingsService settings;
    private final Clock clock;
    private final String directory;

    TicketAttachments(
            TicketService tickets,
            TicketData data,
            ObjectMapper json,
            SystemSettingsService settings,
            Clock clock,
            @Value("${S8_ATTACHMENT_DIRECTORY:}") String directory) {
        this.tickets = tickets;
        this.data = data;
        this.json = json;
        this.settings = settings;
        this.clock = clock;
        this.directory = directory;
    }

    @Transactional
    public Attachment upload(UUID id, UUID actor, long version, String fileName, InputStream input) {
        Ticket ticket = forEdit(id, actor, version);
        var field = data.field(id).orElseThrow(() -> invalid("Save the field action before attaching a PDF"));
        if (field.action() != FieldAction.ADD && field.action() != FieldAction.UPDATE) {
            throw invalid("Use a field add or update request to attach evidence");
        }
        if (fileName.isBlank()
                || fileName.length() > 255
                || fileName.codePoints().anyMatch(Character::isISOControl)
                || fileName.contains("/")
                || fileName.contains("\\")) throw invalid("The file name is invalid");
        UUID attachmentId = UUID.randomUUID();
        Path file = path(attachmentId);
        long size = writePdf(input, file);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) deleteFailedUpload(file);
            }
        });
        var item = new Attachment(attachmentId, fileName, size, clock.instant(), false);
        data.addAttachment(id, actor, item);
        data.event(
                ticket,
                actor,
                null,
                "FIELD_DOCUMENT_UPLOADED",
                null,
                json.createObjectNode().put("attachmentId", attachmentId.toString()),
                item.uploadedAt());
        tickets.audit(
                ticket,
                actor,
                AuditCodes.Action.UPLOAD_DOCUMENT,
                null,
                Map.of("attachmentId", attachmentId, "sizeBytes", size),
                null);
        return item;
    }

    @Transactional(readOnly = true)
    public List<Attachment> list(UUID id, UUID actor, boolean customer) {
        tickets.visible(id, actor);
        return data.attachments(id, customer, null);
    }

    @Transactional(readOnly = true)
    public Download download(UUID id, UUID attachment, UUID actor, boolean customer) {
        tickets.visible(id, actor);
        var item = metadata(id, attachment, customer);
        var resource = new FileSystemResource(path(attachment));
        if (!resource.isReadable()) throw missing();
        return new Download(item, resource);
    }

    @Transactional
    public void remove(UUID id, UUID attachment, UUID actor, long version) {
        Ticket ticket = forEdit(id, actor, version);
        if (ticket.status != TicketStatus.DRAFT) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "TICKET_STATE_CONFLICT",
                    "A submitted document remains in the history. Upload a replacement when asked for more information");
        }
        if (!metadata(id, attachment, true).removed()) {
            data.event(
                    ticket,
                    actor,
                    null,
                    "FIELD_DOCUMENT_REMOVED",
                    null,
                    json.createObjectNode().put("attachmentId", attachment.toString()),
                    clock.instant());
            tickets.audit(
                    ticket, actor, AuditCodes.Action.REMOVE_DOCUMENT, Map.of("attachmentId", attachment), null, null);
        }
    }

    private Ticket forEdit(UUID id, UUID actor, long version) {
        Ticket ticket = tickets.locked(id, actor, version);
        if (!actor.equals(ticket.currentAssigneeId)
                || ticket.status != TicketStatus.DRAFT && ticket.status != TicketStatus.NEEDS_INFO) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "TICKET_ACCESS_DENIED", "The ticket is not open for customer evidence");
        }
        if (!Kind.FIELD_REQUEST.name().equals(ticket.ticketType)) throw invalid("Evidence upload is for field tickets");
        return ticket;
    }

    private Attachment metadata(UUID id, UUID attachment, boolean customer) {
        return data.attachments(id, customer, attachment).stream().findFirst().orElseThrow(TicketAttachments::missing);
    }

    private Path path(UUID id) {
        if (directory.isBlank()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ATTACHMENT_STORAGE_UNAVAILABLE",
                    "Ticket document storage is not configured");
        }
        return Path.of(directory).toAbsolutePath().normalize().resolve(id + ".pdf");
    }

    private long writePdf(InputStream input, Path target) {
        SystemSettings limits = settings.current();
        boolean created = false;
        boolean complete = false;
        try {
            byte[] header = input.readNBytes(5);
            if (!"%PDF-".equals(new String(header, StandardCharsets.US_ASCII))) {
                throw invalid("Only PDF documents are accepted");
            }
            Files.createDirectories(target.getParent());
            long size = header.length;
            try (var out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                created = true;
                out.write(header);
                byte[] buffer = new byte[8192];
                for (int length; (length = input.read(buffer)) != -1; ) {
                    size += length;
                    if (size >= limits.pdfMaxBytes()) {
                        throw new ApiException(
                                HttpStatus.PAYLOAD_TOO_LARGE,
                                "PDF_TOO_LARGE",
                                "Each PDF must be smaller than " + limits.getPdfMaxMb() + " MB");
                    }
                    out.write(buffer, 0, length);
                }
            }
            complete = true;
            return size;
        } catch (IOException e) {
            log.warn("Could not store S8 evidence", e);
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE, "ATTACHMENT_STORAGE_UNAVAILABLE", "Could not store the evidence");
        } finally {
            if (created && !complete) deleteFailedUpload(target);
        }
    }

    private static void deleteFailedUpload(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Could not remove a failed S8 upload", e);
        }
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "TICKET_ATTACHMENT_NOT_FOUND", "Ticket document not found");
    }

    record Download(Attachment metadata, FileSystemResource resource) {}
}
