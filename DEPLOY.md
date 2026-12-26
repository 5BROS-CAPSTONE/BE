# Deploy backend lên Railway

Tài liệu này dành cho người deploy. Cách chạy ở máy xem [README.md](README.md).

## Ba môi trường

| Môi trường | Ai dùng | Profile | Database | Backend chạy ở | Deploy từ nhánh |
| --- | --- | --- | --- | --- | --- |
| Local | Từng dev | `supabase` | Database **Staging** (dùng chung); test dùng database tạm `fivebros_test_*` trên cùng server | Máy dev | (không deploy) |
| Staging | Dev ráp code, nhóm test | `supabase` | Project Supabase **Staging**, dữ liệu thử | Railway, environment `staging` | `develop` |
| Production | Demo, người dùng thật | `supabase` | Project Supabase `CAPSTONE` (`rtjwehaefpzxrvxorvkn`) | Railway, environment `production` | `main` |

Staging và Production chạy **cùng một code và cùng profile `supabase`**. Chúng chỉ khác nhau ở
bộ biến môi trường trong Railway: chuỗi kết nối Supabase, khoá JWT, CORS. Code không cần biết
mình đang ở môi trường nào.

Schema của hai database luôn giống nhau mà không phải sao chép tay: mỗi lần backend khởi động,
Flyway tự chạy các migration còn thiếu. Database Staging mới tạo chỉ cần chạy
[`scripts/supabase-bootstrap.sql`](scripts/supabase-bootstrap.sql) một lần, khởi động backend là có đủ bảng.

**Không còn H2.** Máy dev trỏ `.env` vào **Staging**, không bao giờ vào Production. Trên Production,
xoá một bản ghi để thử là mất thật, chạy một migration nửa vời là cả nhóm và buổi demo cùng chịu.

### Dựng Staging lần đầu

1. **Supabase**: tạo project mới tên `5bros-staging`, cùng region với Production
   (`ap-southeast-1`). Lưu mật khẩu database vào trình quản lý mật khẩu, không dán vào chat.
2. Mở **SQL Editor** của project Staging, chạy nội dung file `scripts/supabase-bootstrap.sql`.
3. **Railway**: trong project hiện có, tạo environment mới tên `staging`
   (Settings → Environments → New Environment, chọn *Duplicate* `production`).
   Ở service backend của environment này, chọn nhánh deploy là `develop`.
4. Đổi các biến của environment `staging` theo bảng dưới, rồi deploy. Flyway tự tạo bảng.
5. **Settings → Networking → Generate Domain** để lấy domain Staging, đưa cho FE.

| Biến | Staging khác Production ở chỗ |
| --- | --- |
| `SUPABASE_DB_URL`, `SUPABASE_DB_USERNAME`, `SUPABASE_DB_PASSWORD` | Lấy từ nút **Connect** của project Staging (Session pooler, cổng `5432`) |
| `AUTH_JWT_SECRET` | **Sinh khoá mới**, không dùng chung với Production, để token Staging không đăng nhập được Production |
| `BOOTSTRAP_ADMIN_ENABLED` | `true` cho lần chạy đầu để tạo admin trong database trống, chạy xong đổi lại `false` |
| `CORS_ALLOWED_ORIGINS` | Domain FE Staging trên Cloudflare (`https://stg.smartdronehub.workers.dev`) và `http://localhost:5173` |

Production chỉ cần domain FE Production: FE Staging trỏ vào backend Staging.

## Biến môi trường đặt trong Railway

Đặt ở tab **Variables** của service, không đặt trong `railway.toml` và không commit.

| Biến | Giá trị | Ghi chú |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `supabase` | **Phải viết hoa, gạch dưới.** Xem lưu ý dưới bảng |
| `SUPABASE_DB_URL` | `jdbc:postgresql://...pooler.supabase.com:5432/postgres?sslmode=require` | Session pooler, **không** kèm mật khẩu |
| `SUPABASE_DB_USERNAME` | `postgres.<project-ref>` | |
| `SUPABASE_DB_PASSWORD` | mật khẩu database | |
| `AUTH_JWT_SECRET` | khoá Base64 | Xem bên dưới |
| `AUTH_TOKEN_TTL` | `PT30M` | |
| `AUTH_REFRESH_TOKEN_TTL` | `P30D` | |
| `BOOTSTRAP_ADMIN_ENABLED` | `false` | Database đã có sẵn tài khoản admin |
| `BOOTSTRAP_ADMIN_EMAIL` | email admin | Không dùng tới khi biến trên là `false` |
| `BOOTSTRAP_ADMIN_PASSWORD` | mật khẩu mạnh | Không dùng tới khi biến trên là `false` |
| `BOOTSTRAP_ADMIN_NAME` | `5BROS Administrator` | |
| `CORS_ALLOWED_ORIGINS` | `https://app.smartdronehub.workers.dev,http://localhost:5173` | Ngăn bằng dấu phẩy. Chấp nhận `*` |
| `DB_POOL_SIZE` | `5` | Supabase bản free giới hạn số kết nối |
| `SUPABASE_STORAGE_URL` | `https://<project-ref>.supabase.co` | Nơi lưu file đính kèm và file import SoH. Đặt đủ cả 3 biến `SUPABASE_STORAGE_*`, thiếu một thì app không khởi động |
| `SUPABASE_STORAGE_KEY` | secret key của project | Settings → API Keys. Toàn quyền trên project, **không** đưa cho FE, không commit |
| `SUPABASE_STORAGE_BUCKET` | tên bucket | Storage → New bucket, **tắt** Public bucket. Nếu giới hạn loại file thì cho phép PDF, JPG, PNG, CSV, XLSX. Staging và Production dùng bucket của project riêng |
| `API_DOCS_ENABLED` | `true` | Phải bật vì healthcheck gọi `/v3/api-docs` |

Không đặt `SERVER_PORT`. Railway tự tiêm `PORT` và `application.yml` đã ưu tiên biến đó.

**Tên biến môi trường phải viết hoa và dùng gạch dưới.** Trong file `.env` thì
`spring.profiles.active=supabase` chạy đúng, vì Spring đọc file đó như file properties.
Nhưng khi đặt làm biến môi trường thật thì tên có dấu chấm không phải định danh hợp lệ,
nhiều shell loại nó ra, và app sẽ im lặng rơi về profile mặc định rồi chết vì thiếu biến. Dùng `SPRING_PROFILES_ACTIVE`. Spring tự ánh xạ
`SPRING_PROFILES_ACTIVE` sang `spring.profiles.active`.

Sinh khoá JWT:

```bash
openssl rand -base64 32
```

Khoá hiện tại đã được chia sẻ qua chat trong nhóm. Ai có nó đều tự ký được token đăng nhập
giả với quyền bất kỳ. Trước khi domain Railway công khai, hãy **sinh khoá mới** và đặt vào
Railway. Đổi khoá sẽ làm mọi phiên đăng nhập hiện có hết hiệu lực — mọi người đăng nhập lại
là xong.

## Tài khoản admin

Database đã có sẵn tài khoản admin, nên để `BOOTSTRAP_ADMIN_ENABLED=false`.

Bật `true` sẽ khiến app tạo tài khoản ở mỗi lần khởi động và mật khẩu admin phải nằm
trong biến môi trường của Railway — ai vào được dashboard cũng đọc được.

## Các bước deploy

1. Railway → **New Project → Deploy from GitHub repo** → chọn `5BROS-CAPSTONE/BE`.
2. Branch deploy: `main`.
3. Railway đọc `railway.toml` và build bằng `Dockerfile`, không cần chỉnh gì thêm.
4. Điền đủ biến ở bảng trên rồi bấm deploy.
5. **Settings → Networking → Generate Domain** để lấy domain công khai.
6. Đưa domain đó cho FE đặt vào `VITE_API_BASE_URL`, dạng `https://<domain>/api/v1`.

## Kiểm tra sau khi deploy

```bash
curl -s -o /dev/null -w "%{http_code}\n" https://<domain>/v3/api-docs
curl -s -X POST https://<domain>/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"sai@example.com","password":"sai"}'
```

Lần lượt phải ra `200` và `401 INVALID_CREDENTIALS`.
Ra `500` nghĩa là sai cấu hình database — xem log trong Railway.

## Lỗi hay gặp

**`Migration checksum mismatch`** — ai đó sửa file migration đã chạy. Đừng tắt validate.
Xem lại `git log` của file bị báo, rồi chạy `flyway repair`. Phòng bệnh: không bao giờ
sửa file migration đã chạy, chỉ thêm file mới.

**`Connection refused` hoặc treo lúc khởi động** — dùng nhầm chuỗi Direct connection.
Phải dùng **Session pooler** cổng `5432`.

**FE gọi API bị chặn CORS** — `CORS_ALLOWED_ORIGINS` thiếu domain FE trên Cloudflare.
Mở Worker trên dashboard Cloudflare, tab **Settings → Domains & Routes** để xem domain đúng,
rồi thêm nguyên văn (có `https://`, không có `/` ở cuối). Mỗi backend chỉ cần domain của bản FE
trỏ vào nó: Production nhận `https://app.smartdronehub.workers.dev`, Staging nhận `https://stg.smartdronehub.workers.dev`.

Nên ghi domain đầy đủ, đừng dùng `*`: Spring đổi `*` thành `.*`, tức là nó **vượt qua cả dấu
chấm**, và `workers.dev` là tên miền dùng chung nên ai cũng tạo được Worker tên gần giống.

Origin **không bao giờ chứa đường dẫn**: trang `https://x.vn/admin` gửi `Origin: https://x.vn`.
Nên đừng thêm `/**` vào cuối, thêm vào là chặn sạch. Thêm site mới thì thêm một domain nữa,
ngăn bằng dấu phẩy. Và `https://*.x.vn` không khớp `https://x.vn` trần — muốn cả hai thì ghi cả hai.
