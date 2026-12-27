# Hướng dẫn cho AI agent – 5BROS Backend

File này dành cho mọi AI coding agent làm việc trong repo (Claude Code, Cursor, Copilot, Codex…).
Người cũng nên đọc. Kiến trúc và cách chạy ở [README.md](README.md).

Nếu một yêu cầu của người dùng mâu thuẫn với file này, **nói ra chỗ mâu thuẫn trước khi làm**, đừng im lặng làm theo.

## Bắt buộc trước khi báo "xong"

```bash
./mvnw spotless:apply                      # tự format, chạy TRƯỚC
./mvnw --batch-mode clean verify           # build + 87 test + spotless:check
```

`verify` đã bao gồm `spotless:check`, nên **bỏ bước `spotless:apply` là CI đỏ chắc chắn**.
Đừng báo hoàn thành khi chưa chạy `verify`. Nếu fail mà không sửa được thì dán output ra, đừng giấu.

Trên Windows dùng `.\mvnw.cmd` thay cho `./mvnw`.

## Bật hook kiểm tra tại máy (làm một lần cho mỗi máy)

```bash
git config core.hooksPath .githooks
```

Hook `pre-commit` sẽ chặn commit nhầm lên `main` và chặn commit code Java chưa format.
Nó là lưới an toàn, không thay cho việc tự chạy `verify` ở trên.

## Tuyệt đối không

- **Không sửa trực tiếp trên `main` hay `develop`.** Làm trên nhánh mang tên thành viên (`phat`, `duy`). Hai nhánh này có ruleset chặn push thẳng.
- **Không commit `.env`**, mật khẩu, khoá JWT, chuỗi kết nối Supabase, hay dán chúng vào code, test, ảnh chụp, file `.http`. Cấu hình mới thì thêm vào `.env.example` với **giá trị trống**.
- **Không trả entity thẳng từ controller.** Luôn qua DTO — entity chứa password hash.
- **Không nối máy cá nhân vào Supabase Production.** Không còn H2. Máy dev chạy app bằng database Staging
  (đặt trong `.env`), test chạy trên database tạm của server Staging (đặt trong `.env.test`). Mọi thao tác
  thêm/sửa/xoá trên Production là thật.
- **Không sửa file migration Flyway đã chạy.** Đổi schema thì **thêm file migration mới**; sửa file cũ làm hỏng checksum và vỡ database của cả nhóm.
- **Không đổi `ddl-auto`.** Đang là `validate` và phải giữ nguyên; schema do Flyway quản.
- **Không tự nâng version Spring Boot hay dependency khác** khi không được yêu cầu. Dependabot đã lo.
- **Không tắt test** hay thêm `@Disabled` để build qua. Test đỏ là tín hiệu.
- **Không nới quyền** trong `@PreAuthorize` để code chạy được. Thiếu quyền thì hỏi, đừng mở rộng.
- **Không sửa repo FE** từ trong repo này.

## Quy ước code

- **Java 21**, indent **4 space**, giới hạn **120 cột** — Spotless + Palantir Java Format tự lo, nên cứ chạy `spotless:apply` thay vì căn tay.
- **Thứ tự import**: `java`, `javax`, `jakarta`, thư viện bên thứ ba, rồi `com.fivebros`. Spotless tự sắp.
- **Phân lớp**: controller nhận request và trả response → service xử lý nghiệp vụ trong transaction → repository truy cập database. Không để logic nghiệp vụ trong controller, không gọi repository thẳng từ controller.
- **Mỗi module một package** như `account`, `auth`, `security`, `fleet`, với `dto/` riêng.
- **Lỗi nghiệp vụ** ném `ApiException` với `HttpStatus` phù hợp, không trả message thô ra client. `include-message` và `include-stacktrace` đang tắt có chủ đích.
- **Không hard-code thời gian**: dùng `Clock` đã cấu hình trong `config/` để test còn kiểm soát được.
- **Permission** (TECH-03): tên dạng `tài-nguyên:hành-động`, chữ thường, nhiều từ nối bằng `-`, ví dụ `drone:update`.
  Hành động dùng `read`, `create`, `update`; việc có người duyệt riêng mới đặt tên riêng, ví dụ `user:assign-roles`.
  Thêm vào `Permission.java`, gán trong `Role.java`, chặn ở controller bằng `@PreAuthorize`. FE thêm cùng tên trong
  `src/auth/model.ts`.
- **Quyền chỉnh được** (AUTH-11): quyền trong `Role.java` là mặc định, Admin thêm bớt được lúc chạy. Lấy quyền của vai
  trò qua `RolePermissionService.permissionsOf`, đừng gọi thẳng `Role.permissions()`. Permission mới mà chỉ một vai trò
  được giữ thì khai báo thêm trong `PermissionRules`.
- **Quyền theo dữ liệu** (AUTH-03): API trên phiếu và lượt bay phải gọi `TicketAccessService` trong service, ngoài
  permission của vai trò.
- **Nhật ký** (AUTH-05): mọi thao tác ghi gọi `AuditService.record` trong cùng transaction; việc thuộc một phiếu thì gọi
  `recordForTicket`. Mã đối tượng và hành động thêm vào `AuditCodes`; loại nghiệp vụ Manager được xem thì thêm vào
  `Entity.OPERATIONS`. Không đưa mật khẩu, hash hay token vào before/after.
  API ghi thành công mà không để lại dòng `audit_events` thì test đỏ (`AuditCoverage` trong `support/`). Database chặn
  sửa và xoá `audit_events`; vai trò lúc thao tác và lần bị trả 403 được ghi tự động.
- **Nhật ký DSS**: mỗi lần đánh giá lưu một dòng `flight_assessments` mới kèm `input_snapshot`, model, bộ luật và kết quả;
  không ghi đè lần cũ. Người bấm đánh giá, bật/ngưng model, sửa luật hay ngưỡng, và quyết định cất cánh khác khuyến nghị
  phải ghi thêm `audit_events`.
- **Commit message** dạng `loại(phạm vi): mô tả`, ví dụ `feat(fleet): API tạo drone`.

## Viết test

Mỗi endpoint mới hoặc thay đổi luật nghiệp vụ phải kèm test, profile `test`.

Test chạy trên **server PostgreSQL của Supabase Staging**, không dùng H2. Mỗi lần chạy, `TestDatabase`
tạo một database tạm `fivebros_test_<giây>_<ngẫu nhiên>` trên server đó, Flyway dựng đủ bảng (kể cả 58 bảng
ERD V3), chạy xong thì xoá. Database `postgres` mà bản Staging đang dùng không bị đụng tới, nên test vẫn được
xoá dữ liệu thoải mái trước mỗi case.

Làm một lần cho mỗi máy: copy `.env.test.example` thành `.env.test` rồi điền mật khẩu database Staging (hỏi dev
lead). Test không đọc `.env`, và tự dừng nếu user không phải của project Staging. CI không nối tới Staging (máy GitHub
ở Mỹ, quá chậm) mà dựng PostgreSQL 17 tạm ngay trong job, xem `.github/workflows/CI.yml`. Máy dev chạy `verify`
mất khoảng 6 phút vì mỗi lệnh SQL phải đi Việt Nam ↔ Singapore; CI khoảng 2–3 phút.

- **Integration test qua Spring Security** là mẫu chính — xem `src/test/java/com/fivebros/backend/fleet/FleetIntegrationTest.java`.
- **Phải test cả nhánh bị từ chối**, không chỉ nhánh thành công: sai quyền trả 403, chưa đăng nhập trả 401, dữ liệu sai trả 400. Đây là phần dễ bỏ sót nhất và cũng là phần quan trọng nhất.
- Migration nâng cấp dữ liệu cũ thì thêm test trên database tạm riêng, xem `InternalAccountsMigrationTest`.
- **Không xoá hay sửa dữ liệu ngoài database tạm**, không đổi `TestDatabase` để trỏ vào database `postgres`.

**Sửa bug thì viết test tái hiện bug trước**, rồi mới sửa.

## Việc nào phải hỏi người, không tự quyết

- Thêm hoặc sửa migration Flyway.
- Thêm dependency mới vào `pom.xml`.
- Đổi cấu hình CI, ruleset, Spotless.
- Đổi `SecurityConfig`, danh sách role, hay bảng permission trong `security/`.
- Đổi shape response của API đang có — FE đang gọi theo shape cũ.
- Xoá hoặc sửa test đang có.

## Quy trình đưa code lên

```bash
git switch phat                 # hoặc nhánh của bạn; KHÔNG phải main hay develop
git merge origin/develop
# ... sửa code, viết test ...
./mvnw spotless:apply
./mvnw --batch-mode clean verify
git add -A
git commit -m "feat(...): ..."
git push
```

Rồi mở Pull Request **vào `develop`**, không phải `main`. Merge vào `develop` thì Railway tự deploy
lên Staging. Khi Staging đã thử ổn, dev lead mở Pull Request từ `develop` vào `main` để lên Production.
Mọi lần merge chọn **"Create a merge commit"**.
PR vào `main` từ nhánh khác `develop` bị check `main-source-guard` chặn; Dependabot cũng mở PR vào `develop`.

```text
nhánh cá nhân ──PR──▶ develop (Staging) ──PR──▶ main (Production)
```

Migration Flyway mới vì vậy luôn chạy trên Staging trước. Lỗi ở Staging thì vẫn còn kịp thêm
migration sửa trước khi lên Production.

## Môi trường

- Cần **Java 21**. Không cần cài PostgreSQL hay Docker.
- Profile mặc định là `supabase`. Copy `.env.example` thành `.env`, điền mật khẩu Staging, rồi chạy `./mvnw spring-boot:run`.
- Ba môi trường Local / Staging / Production và cách trỏ vào từng cái ở [DEPLOY.md](DEPLOY.md).
  Supabase Production không phải sân tập; sân tập là Staging.
- API mặc định ở `http://localhost:8080/api/v1`, Swagger UI ở `/swagger-ui.html`.
