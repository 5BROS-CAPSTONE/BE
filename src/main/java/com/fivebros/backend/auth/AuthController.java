package com.fivebros.backend.auth;

import java.util.UUID;

import jakarta.validation.Valid;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fivebros.backend.account.UserAccountService;
import com.fivebros.backend.account.dto.UserResponse;
import com.fivebros.backend.auth.dto.ActivateAccountRequest;
import com.fivebros.backend.auth.dto.ChangePasswordRequest;
import com.fivebros.backend.auth.dto.LoginRequest;
import com.fivebros.backend.auth.dto.LoginResponse;
import com.fivebros.backend.auth.dto.PermissionsResponse;
import com.fivebros.backend.auth.dto.RefreshRequest;
import com.fivebros.backend.auth.dto.UpdateMyProfileRequest;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Đăng nhập tài khoản nội bộ, hồ sơ bản thân, đổi mật khẩu và đăng xuất")
public class AuthController {

    private final AuthService authentication;
    private final UserAccountService users;

    public AuthController(AuthService authentication, UserAccountService users) {
        this.authentication = authentication;
        this.users = users;
    }

    @PostMapping("/login")
    @SecurityRequirements
    @Operation(
            summary = "Đăng nhập và lấy JWT",
            description = "Dùng email và mật khẩu do Admin cung cấp. Copy accessToken vào nút Authorize. "
                    + "Sai mật khẩu quá số lần Admin cấu hình thì email đó tạm bị chặn (429 TOO_MANY_LOGIN_ATTEMPTS).")
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(authentication.login(request));
    }

    @PostMapping("/refresh")
    @SecurityRequirements
    @Operation(
            summary = "Gia hạn phiên bằng refresh token",
            description =
                    "Không cần access token, vì access token có thể đã hết hạn. Trả access token và refresh token "
                            + "mới; refresh token cũ hết hiệu lực ngay. Phiên kéo dài tối đa tới refreshExpiresAt rồi phải "
                            + "đăng nhập lại.")
    @ApiResponse(responseCode = "200", description = "Đã gia hạn phiên")
    @ApiResponse(
            responseCode = "401",
            description = "REFRESH_TOKEN_INVALID: token sai, đã dùng, hết hạn hoặc phiên đã bị thu hồi",
            content = @Content)
    public ResponseEntity<LoginResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(authentication.refresh(request));
    }

    @PostMapping("/activate")
    @SecurityRequirements
    @Operation(
            summary = "Khách hàng kích hoạt tài khoản bằng link",
            description = "Không cần đăng nhập. Token lấy từ link Admin gửi; link dùng một lần và hết hạn sau 72 giờ. "
                    + "Thành công thì khách đăng nhập bằng email và mật khẩu vừa đặt; mọi phiên cũ bị thu hồi.")
    @ApiResponse(responseCode = "204", description = "Đã đặt mật khẩu")
    @ApiResponse(
            responseCode = "400",
            description = "ACTIVATION_TOKEN_INVALID, ACTIVATION_TOKEN_EXPIRED hoặc mật khẩu không hợp lệ")
    public ResponseEntity<Void> activate(@Valid @RequestBody ActivateAccountRequest request) {
        users.activate(request.token(), request.password());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    @Operation(summary = "Đăng xuất và thu hồi phiên đang dùng")
    @ApiResponse(responseCode = "204", description = "Đã thu hồi phiên hiện tại")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal Jwt jwt) {
        authentication.logout(UUID.fromString(jwt.getSubject()), UUID.fromString(jwt.getId()));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/password")
    @Operation(
            summary = "Tự đổi mật khẩu",
            description =
                    "Mọi tài khoản đang hoạt động được đổi mật khẩu của chính mình. Tài khoản được lấy từ JWT; "
                            + "phải nhập đúng currentPassword. Thành công sẽ thu hồi mọi phiên, kể cả phiên hiện tại; đăng nhập lại bằng newPassword.")
    @ApiResponse(responseCode = "204", description = "Đã đổi mật khẩu và thu hồi mọi phiên")
    @ApiResponse(responseCode = "400", description = "Mật khẩu hiện tại không đúng hoặc mật khẩu mới không hợp lệ")
    @ApiResponse(responseCode = "401", description = "Chưa đăng nhập hoặc phiên không còn hiệu lực")
    public ResponseEntity<Void> changePassword(
            @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ChangePasswordRequest request) {
        authentication.changePassword(UUID.fromString(jwt.getSubject()), UUID.fromString(jwt.getId()), request);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    @Operation(
            summary = "Xem hồ sơ và trạng thái tài khoản bản thân",
            description = "Quyền được lấy từ role hiện tại trong database.")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        return users.get(UUID.fromString(jwt.getSubject()));
    }

    @PutMapping("/me")
    @Operation(
            summary = "Tự sửa hồ sơ của mình",
            description = "Đổi họ tên; khách hàng đổi thêm tên khách hàng và số điện thoại. Email, vai trò và trạng "
                    + "thái chỉ Admin đổi được. Ghi vào nhật ký thao tác.")
    @ApiResponse(responseCode = "200", description = "Hồ sơ sau khi sửa")
    @ApiResponse(
            responseCode = "400",
            description = "Dữ liệu không hợp lệ, hoặc CUSTOMER_PROFILE_NOT_ALLOWED khi nhân viên gửi hồ sơ khách hàng",
            content = @Content)
    @ApiResponse(responseCode = "401", description = "Chưa đăng nhập hoặc phiên không còn hiệu lực", content = @Content)
    public UserResponse updateMe(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody UpdateMyProfileRequest request) {
        return users.updateOwnProfile(UUID.fromString(jwt.getSubject()), request.fullName(), request.customerProfile());
    }

    @GetMapping("/me/permissions")
    @Operation(
            summary = "Xem quyền của người đang đăng nhập",
            description = "Trả role hiện tại trong database và các permission của role đó, sắp xếp tăng dần. "
                    + "CUSTOMER và OPERATOR nhận danh sách rỗng.")
    @ApiResponse(responseCode = "200", description = "Role và danh sách permission")
    @ApiResponse(responseCode = "401", description = "Chưa đăng nhập hoặc phiên không còn hiệu lực", content = @Content)
    public PermissionsResponse permissions(@AuthenticationPrincipal Jwt jwt) {
        return authentication.permissions(UUID.fromString(jwt.getSubject()));
    }
}
