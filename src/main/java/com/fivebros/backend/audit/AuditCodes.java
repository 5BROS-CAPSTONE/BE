package com.fivebros.backend.audit;

import java.util.Set;

/**
 * Mã loại đối tượng và mã hành động ghi vào audit_events. FE dịch các mã này sang tiếng Việt, nên thêm mã mới
 * thì thêm nhãn bên FE. Mã cũ không đổi tên, vì dòng nhật ký đã ghi giữ nguyên mã.
 */
public final class AuditCodes {

    private AuditCodes() {}

    public static final class Entity {
        private Entity() {}

        public static final String ACCOUNT = "USER_ACCOUNT";
        /** Quyền của một vai trò; entityKey là mã vai trò. */
        public static final String ROLE = "ROLE";

        public static final String CUSTOMER_PROFILE = "CUSTOMER_PROFILE";
        public static final String FARM = "FARM"; // Historical audit events retain their original entity code.
        public static final String FIELD = "FIELD";
        public static final String UAV_PROFILE = "UAV_PROFILE";
        public static final String DRONE = "DRONE";
        public static final String BATTERY = "BATTERY";
        public static final String BATTERY_IMPORT = "BATTERY_IMPORT";
        public static final String FLIGHT_RECORD = "FLIGHT_RECORD";
        public static final String TICKET = "TICKET";
        public static final String NOTIFICATION = "NOTIFICATION";
        public static final String MISSION_TYPE = "MISSION_TYPE";
        public static final String OPERATING_CONFIG = "OPERATING_CONFIG";
        public static final String SYSTEM_SETTING = "SYSTEM_SETTING";
        /** Một API bị gọi mà không có quyền; entityKey là phương thức và đường dẫn. */
        public static final String API = "API";

        /**
         * Loại đối tượng người có quyền audit:read-operations được xem. Liệt kê loại được phép chứ không liệt kê
         * loại cấm, nên loại mới chỉ hiện với Manager khi được thêm vào đây.
         */
        public static final Set<String> OPERATIONS = Set.of(
                FARM,
                FIELD,
                UAV_PROFILE,
                DRONE,
                BATTERY,
                BATTERY_IMPORT,
                FLIGHT_RECORD,
                TICKET,
                MISSION_TYPE,
                OPERATING_CONFIG);
    }

    public static final class Action {
        private Action() {}

        public static final String LOGIN = "LOGIN";
        public static final String LOGIN_FAILED = "LOGIN_FAILED";
        public static final String LOGOUT = "LOGOUT";
        public static final String CHANGE_PASSWORD = "CHANGE_PASSWORD";
        public static final String ACTIVATE = "ACTIVATE_ACCOUNT";
        public static final String ACCESS_DENIED = "ACCESS_DENIED";
        public static final String CREATE = "CREATE";
        public static final String UPDATE = "UPDATE";
        public static final String DEACTIVATE = "DEACTIVATE";
        public static final String REACTIVATE = "REACTIVATE";
        public static final String LOCK = "LOCK";
        public static final String UNLOCK = "UNLOCK";
        public static final String ASSIGN_ROLES = "ASSIGN_ROLES";
        public static final String RESET_PASSWORD = "RESET_PASSWORD";
        public static final String ISSUE_ACTIVATION_LINK = "ISSUE_ACTIVATION_LINK";
        public static final String REPLACE_BOUNDARY = "REPLACE_BOUNDARY";
        public static final String DEACTIVATE_FIELD = "DEACTIVATE_FIELD";
        /** Các bước xử lý phiếu dùng thẳng tên TicketDtos.Action (SUBMIT, ACCEPT, RESOLVE…). */
        public static final String COMMENT = "COMMENT";

        public static final String CANCEL = "CANCEL";
        public static final String REQUEST_CANCELLATION = "REQUEST_CANCELLATION";
        public static final String APPROVE_CANCELLATION = "APPROVE_CANCELLATION";
        public static final String REJECT_CANCELLATION = "REJECT_CANCELLATION";
        public static final String MARK_READ = "MARK_READ";
        public static final String UPLOAD_DOCUMENT = "UPLOAD_DOCUMENT";
        public static final String REMOVE_DOCUMENT = "REMOVE_DOCUMENT";
        /** Mở hoặc tải một tài liệu của phiếu, vì file có thể chứa thông tin cá nhân của khách. */
        public static final String DOWNLOAD_DOCUMENT = "DOWNLOAD_DOCUMENT";

        public static final String CONSENT_GIVEN = "CONSENT_GIVEN";
        public static final String CONSENT_DECLINED = "CONSENT_DECLINED";
        public static final String DRONE_STATUS_CHANGE = "DRONE_STATUS_CHANGE";
        public static final String MAINTENANCE_START = "MAINTENANCE_START";
        public static final String MAINTENANCE_CLOSE = "MAINTENANCE_CLOSE";
        public static final String BATTERY_INSTALL = "BATTERY_INSTALL";
        public static final String BATTERY_REPLACE = "BATTERY_REPLACE";
        public static final String BATTERY_DETACH = "BATTERY_DETACH";
        public static final String RECORD_SOH = "RECORD_SOH";
        public static final String IMPORT_SOH = "IMPORT_SOH";
        public static final String RECORD_PREFLIGHT_SOC = "RECORD_PREFLIGHT_SOC";
    }
}
