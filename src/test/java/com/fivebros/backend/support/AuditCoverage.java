package com.fivebros.backend.support;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;

import jakarta.persistence.EntityManager;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Luật AUTH-05: API ghi nào thành công cũng phải để lại dòng trong audit_events. Mọi integration test đều chạy qua
 * bộ lọc này, nên module mới quên gọi AuditService thì test của chính module đó đỏ.
 */
@TestConfiguration(proxyBeanMethods = false)
public class AuditCoverage {

    /** Không thay đổi dữ liệu nghiệp vụ: xem trước ranh giới, đọc thử file KML, tự gia hạn phiên. */
    private static final Set<String> NOT_AUDITED =
            Set.of("/api/v1/fields/boundary/preview", "/api/v1/fields/import-kml/preview", "/api/v1/auth/refresh");

    private static final Set<String> READ_ONLY_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private static final ThreadLocal<Boolean> RECORDED = ThreadLocal.withInitial(() -> false);

    @Bean
    OncePerRequestFilter auditCoverageFilter(EntityManager entityManager) {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                RECORDED.set(false);
                chain.doFilter(request, response);
                boolean succeeded = response.getStatus() >= 200 && response.getStatus() < 300;
                boolean needsAudit = succeeded
                        && !READ_ONLY_METHODS.contains(request.getMethod())
                        && !NOT_AUDITED.contains(request.getRequestURI());
                if (needsAudit && !RECORDED.get() && entityManager.isJoinedToTransaction()) {
                    // MockMvc can join a fixture transaction that rolls back only after the test.
                    entityManager.flush();
                }
                if (needsAudit && !RECORDED.get()) {
                    throw new AssertionError(request.getMethod() + " " + request.getRequestURI()
                            + " đổi dữ liệu nhưng không ghi audit_events. Gọi AuditService trong service của API này.");
                }
            }
        };
    }

    /** Hibernate gọi trước mỗi câu SQL, trên cùng thread với request của MockMvc. */
    public static class Inspector implements StatementInspector {
        @Override
        public String inspect(String sql) {
            String statement = sql.toLowerCase(Locale.ROOT);
            if (statement.contains("insert into") && statement.contains("audit_events")) {
                RECORDED.set(true);
            }
            return sql;
        }
    }
}
