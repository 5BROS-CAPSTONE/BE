package com.fivebros.backend.account;

import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fivebros.backend.account.dto.ConsentRequest;
import com.fivebros.backend.audit.AuditCodes;
import com.fivebros.backend.audit.AuditService;

/** Ghi việc khách đồng ý hoặc không đồng ý cung cấp thông tin vào nhật ký, nơi database chặn sửa và xoá. */
@Service
public class CustomerConsentService {

    private final AuditService audit;

    public CustomerConsentService(AuditService audit) {
        this.audit = audit;
    }

    @Transactional
    public void record(UUID customerId, ConsentRequest answer) {
        audit.record(
                customerId,
                AuditCodes.Entity.CUSTOMER_PROFILE,
                customerId,
                answer.agreed() ? AuditCodes.Action.CONSENT_GIVEN : AuditCodes.Action.CONSENT_DECLINED,
                null,
                Map.of("consentItems", answer.items().stream().sorted().toList(), "fileCount", answer.fileCount()),
                null);
    }
}
