package com.fivebros.backend.ticket;

import static com.fivebros.backend.ticket.TicketRequirements.invalid;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
    private final AttachmentStorage storage;

    TicketAttachments(
            TicketService tickets,
            TicketData data,
            ObjectMapper json,
            SystemSettingsService settings,
            Clock clock,
            AttachmentStorage storage) {
        this.tickets = tickets;
        this.data = data;
        this.json = json;
        this.settings = settings;
        this.clock = clock;
        this.storage = storage;
    }

    @Transactional
    public Attachment upload(
            UUID id, UUID actor, long version, String fileName, MediaType mediaType, InputStream input) {
        Ticket ticket = forEdit(id, actor, version);
        if (isField(ticket)) {
            var field = data.field(id).orElseThrow(() -> invalid("Save the field action before attaching a document"));
            if (field.action() != FieldAction.ADD && field.action() != FieldAction.UPDATE) {
                throw invalid("Use a field add or update request to attach evidence");
            }
        }
        if (fileName.isBlank()
                || fileName.length() > 255
                || fileName.codePoints().anyMatch(Character::isISOControl)
                || fileName.contains("/")
                || fileName.contains("\\")) throw invalid("The file name is invalid");
        DocumentType type = DocumentType.from(mediaType);
        if (data.documentCount(id, ticket.customerId) >= TicketData.DOCUMENT_LIMIT_COUNT) {
            throw invalidDocument("Attach at most ten documents per request");
        }
        UUID attachmentId = UUID.randomUUID();
        String key = attachmentId + type.extension;
        byte[] content = readDocument(input, type);
        long size = content.length;
        // Đăng ký trước khi lưu: lưu dở dang hoặc giao dịch bị huỷ thì không để lại file thừa.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) deleteFailedUpload(key);
            }
        });
        try {
            storage.save(key, content, type.mediaType);
        } catch (IOException e) {
            throw unavailable(e);
        }
        var item = new Attachment(attachmentId, fileName, size, clock.instant(), false);
        data.addAttachment(id, actor, actor.equals(ticket.customerId), item, type.mediaType.toString(), key);
        data.event(
                ticket,
                actor,
                null,
                isField(ticket) ? "FIELD_DOCUMENT_UPLOADED" : "DOCUMENT_UPLOADED",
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

    /** Không để readOnly, vì mỗi lần mở file đều ghi nhật ký. */
    @Transactional
    public Download download(UUID id, UUID attachment, UUID actor, boolean customer) {
        Ticket ticket = tickets.visible(id, actor);
        var item = metadata(id, attachment, customer);
        var type = DocumentType.from(MediaType.parseMediaType(data.attachmentMime(attachment)));
        Resource resource;
        try {
            resource = storage.load(attachment + type.extension);
        } catch (IOException e) {
            throw unavailable(e);
        }
        if (resource == null) throw missing();
        tickets.audit(
                ticket, actor, AuditCodes.Action.DOWNLOAD_DOCUMENT, null, Map.of("attachmentId", attachment), null);
        return new Download(item, resource, type.mediaType);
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
                    isField(ticket) ? "FIELD_DOCUMENT_REMOVED" : "DOCUMENT_REMOVED",
                    null,
                    json.createObjectNode().put("attachmentId", attachment.toString()),
                    clock.instant());
            tickets.audit(
                    ticket, actor, AuditCodes.Action.REMOVE_DOCUMENT, Map.of("attachmentId", attachment), null, null);
        }
    }

    private Ticket forEdit(UUID id, UUID actor, long version) {
        Ticket ticket = tickets.locked(id, actor, version);
        boolean draft = ticket.status == TicketStatus.DRAFT && actor.equals(ticket.createdBy);
        boolean supplement = ticket.status == TicketStatus.NEEDS_INFO && actor.equals(ticket.customerId);
        if (!actor.equals(ticket.currentAssigneeId) || !(draft || supplement)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "TICKET_ACCESS_DENIED", "The ticket is not open for customer evidence");
        }
        return ticket;
    }

    private static boolean isField(Ticket ticket) {
        return Kind.FIELD_REQUEST.name().equals(ticket.ticketType);
    }

    private Attachment metadata(UUID id, UUID attachment, boolean customer) {
        return data.attachments(id, customer, attachment).stream().findFirst().orElseThrow(TicketAttachments::missing);
    }

    private byte[] readDocument(InputStream input, DocumentType type) {
        SystemSettings limits = type == DocumentType.PDF ? settings.current() : null;
        long maximum = limits == null ? TicketData.IMAGE_LIMIT_BYTES : limits.pdfMaxBytes();
        byte[] content;
        try {
            content = input.readNBytes(Math.toIntExact(maximum + 1));
        } catch (IOException e) {
            throw invalidDocument("The upload was interrupted");
        }
        if (!Arrays.equals(type.signature, Arrays.copyOf(content, Math.min(content.length, type.signature.length)))) {
            throw invalidDocument("The file contents do not match the supplied document type");
        }
        if (limits != null && content.length >= maximum) {
            throw new ApiException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "PDF_TOO_LARGE",
                    "Each PDF must be smaller than " + limits.getPdfMaxMb() + " MB");
        }
        if (content.length > maximum) {
            throw new ApiException(
                    HttpStatus.PAYLOAD_TOO_LARGE, "INVALID_DOCUMENT_FILE", "Each image must be at most 10 MB");
        }
        return content;
    }

    private static ApiException unavailable(IOException cause) {
        log.warn("Ticket document storage failed", cause);
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ATTACHMENT_STORAGE_UNAVAILABLE", "Document storage is unavailable");
    }

    private static ApiException invalidDocument(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT_FILE", detail);
    }

    private enum DocumentType {
        PDF(MediaType.APPLICATION_PDF, ".pdf", "%PDF-".getBytes(StandardCharsets.US_ASCII)),
        JPEG(MediaType.IMAGE_JPEG, ".jpg", new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff}),
        PNG(MediaType.IMAGE_PNG, ".png", new byte[] {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a});

        private final MediaType mediaType;
        private final String extension;
        private final byte[] signature;

        DocumentType(MediaType mediaType, String extension, byte[] signature) {
            this.mediaType = mediaType;
            this.extension = extension;
            this.signature = signature;
        }

        static DocumentType from(MediaType mediaType) {
            return Arrays.stream(values())
                    .filter(type -> type.mediaType.equalsTypeAndSubtype(mediaType))
                    .findFirst()
                    .orElseThrow(() -> invalidDocument("Use a PDF, JPG or PNG document"));
        }
    }

    private void deleteFailedUpload(String key) {
        try {
            storage.delete(key);
        } catch (IOException | ApiException e) {
            log.warn("Could not remove a failed ticket document upload", e);
        }
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "TICKET_ATTACHMENT_NOT_FOUND", "Ticket document not found");
    }

    record Download(Attachment metadata, Resource resource, MediaType mediaType) {}
}
