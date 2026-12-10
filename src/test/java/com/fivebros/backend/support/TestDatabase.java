package com.fivebros.backend.support;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Test chạy trên server PostgreSQL của Supabase Staging, nhưng không bao giờ đụng database
 * {@code postgres} mà bản Staging đang dùng. Mỗi lần chạy tạo một database tạm
 * {@code fivebros_test_<giây>_<ngẫu nhiên>} trên cùng server, để Flyway dựng bảng từ đầu và test
 * xoá dữ liệu thoải mái. Chạy xong thì xoá database tạm; database tạm sót lại từ lần chạy bị
 * ngắt giữa chừng sẽ được dọn ở lần chạy sau.
 *
 * <p>Kết nối lấy từ biến môi trường {@code STAGING_DB_URL}, {@code STAGING_DB_USERNAME},
 * {@code STAGING_DB_PASSWORD}; trên máy dev thì đặt trong file {@code .env.test} ở thư mục BE.
 * Không đọc file {@code .env}, vì file đó có thể đang trỏ vào Production.
 *
 * <p>CI trỏ ba biến này vào PostgreSQL tạm trên chính máy chạy CI ({@code localhost}), vì máy GitHub ở
 * Mỹ: mỗi lệnh SQL tới Singapore mất cả trăm mili giây, cả bộ test lên hơn 20 phút.
 */
public final class TestDatabase {

    /** Chỉ cho phép project Supabase Staging (CAPSTONE-STAGING). */
    static final String STAGING_PROJECT_REF = "bsmeajxywaowxdlilrtr";

    private static final String PREFIX = "fivebros_test_";
    private static final Duration STALE_AFTER = Duration.ofHours(6);
    private static final Pattern JDBC_URL = Pattern.compile("^(jdbc:postgresql://[^/]+/)([^?]*)(\\?.*)?$");
    private static final Pattern NAME = Pattern.compile("^" + PREFIX + "(\\d+)_[a-z0-9]+$");

    private static volatile TestDatabase shared;

    private final String url;
    private final String username;
    private final String password;
    private final String name;

    private TestDatabase(String url, String username, String password, String name) {
        this.url = url;
        this.username = username;
        this.password = password;
        this.name = name;
    }

    /** Database dùng chung cho mọi integration test Spring trong một lần chạy. */
    public static TestDatabase shared() {
        TestDatabase current = shared;
        if (current == null) {
            synchronized (TestDatabase.class) {
                current = shared;
                if (current == null) {
                    current = create();
                    TestDatabase created = current;
                    Runtime.getRuntime().addShutdownHook(new Thread(created::drop, "drop-" + created.name));
                    shared = current;
                }
            }
        }
        return current;
    }

    /** Database riêng, người gọi phải tự {@link #drop()} khi xong. */
    public static TestDatabase create() {
        Settings settings = Settings.load();
        String name = PREFIX + Instant.now().getEpochSecond() + "_"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        try (Connection admin = settings.connect();
                Statement statement = admin.createStatement()) {
            dropStale(statement);
            if (settings.isThrowawayServer()) {
                // PostgreSQL tạm của CI không chạy scripts/supabase-bootstrap.sql; role là toàn cụm.
                statement.execute("""
                        DO $$ BEGIN
                            IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'fivebros_backend') THEN
                                CREATE ROLE fivebros_backend NOLOGIN;
                            END IF;
                        END $$""");
            }
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "Không tạo được database test trên Staging: " + exception.getMessage(), exception);
        }
        return new TestDatabase(settings.urlFor(name), settings.username, settings.password, name);
    }

    public String url() {
        return url;
    }

    public String username() {
        return username;
    }

    public String password() {
        return password;
    }

    public void drop() {
        Settings settings = Settings.load();
        try (Connection admin = settings.connect();
                Statement statement = admin.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (SQLException exception) {
            System.err.println("Không xoá được database test " + name + ": " + exception.getMessage());
        }
    }

    private static void dropStale(Statement statement) throws SQLException {
        List<String> stale = new ArrayList<>();
        long cutoff = Instant.now().minus(STALE_AFTER).getEpochSecond();
        try (var rows =
                statement.executeQuery("SELECT datname FROM pg_database WHERE datname LIKE '" + PREFIX + "%'")) {
            while (rows.next()) {
                Matcher matcher = NAME.matcher(rows.getString(1));
                if (matcher.matches() && Long.parseLong(matcher.group(1)) < cutoff) {
                    stale.add(rows.getString(1));
                }
            }
        }
        for (String database : stale) {
            statement.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private record Settings(String url, String username, String password) {

        static Settings load() {
            Properties file = new Properties();
            Path path = Path.of(".env.test");
            if (Files.isRegularFile(path)) {
                try (Reader reader = Files.newBufferedReader(path)) {
                    file.load(reader);
                } catch (IOException exception) {
                    throw new IllegalStateException("Không đọc được .env.test", exception);
                }
            }
            String url = value("STAGING_DB_URL", file);
            String username = value("STAGING_DB_USERNAME", file);
            String password = value("STAGING_DB_PASSWORD", file);
            if (!JDBC_URL.matcher(url).matches()) {
                throw new IllegalStateException("STAGING_DB_URL phải có dạng jdbc:postgresql://host:port/postgres");
            }
            Settings settings = new Settings(url, username, password);
            if (!settings.isThrowawayServer() && !username.endsWith("." + STAGING_PROJECT_REF)) {
                throw new IllegalStateException("STAGING_DB_USERNAME phải là user của project Staging (postgres."
                        + STAGING_PROJECT_REF + "). Test không được chạy trên database khác.");
            }
            return settings;
        }

        /**
         * PostgreSQL chạy ngay trên máy (CI dựng service container cạnh job). Chỉ có test dùng nó nên
         * không cần chặn theo project Supabase như với server Staging.
         */
        boolean isThrowawayServer() {
            return url.startsWith("jdbc:postgresql://localhost:") || url.startsWith("jdbc:postgresql://127.0.0.1:");
        }

        private static String value(String key, Properties file) {
            String value = System.getenv(key);
            if (value == null || value.isBlank()) {
                value = file.getProperty(key);
            }
            if (value == null || value.isBlank()) {
                throw new IllegalStateException("Thiếu " + key + ". Copy .env.test.example thành .env.test rồi điền"
                        + " mật khẩu database Staging (hỏi dev lead), hoặc đặt biến môi trường " + key + ".");
            }
            return value.strip();
        }

        Connection connect() throws SQLException {
            return DriverManager.getConnection(url, username, password);
        }

        String urlFor(String database) {
            Matcher matcher = JDBC_URL.matcher(url);
            matcher.matches();
            return matcher.group(1) + database + (matcher.group(3) == null ? "" : matcher.group(3));
        }
    }
}
