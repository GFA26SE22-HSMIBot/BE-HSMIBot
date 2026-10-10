package com.hsmibot.common.config;

/** Fictitious contract examples; keys/codes must match runtime responses. */
public final class ApiExamples {
    private ApiExamples() {}
    public static final String PROFILE = """
        {"data":{"accountId":1,"email":"user@example.com","fullName":"Nguyễn An","phone":"0901234567",
        "avatarUrl":null,"status":"ACTIVE","createdAt":"2026-10-10T04:00:00","updatedAt":"2026-10-10T04:00:00"}}
        """;
    public static final String WEB_TOKENS = """
        {"data":{"accessToken":"<access-jwt>","tokenType":"Bearer","expiresIn":900,"refreshToken":null,
        "account":{"accountId":1,"email":"user@example.com","fullName":"Nguyễn An","phone":null,
        "avatarUrl":null,"status":"ACTIVE","createdAt":"2026-10-10T04:00:00","updatedAt":"2026-10-10T04:00:00"}}}
        """;
    public static final String MOBILE_TOKENS = """
        {"data":{"accessToken":"<access-jwt>","tokenType":"Bearer","expiresIn":900,"refreshToken":"<opaque-refresh-token>",
        "account":{"accountId":1,"email":"user@example.com","fullName":"Nguyễn An","phone":null,
        "avatarUrl":null,"status":"ACTIVE","createdAt":"2026-10-10T04:00:00","updatedAt":"2026-10-10T04:00:00"}}}
        """;
    public static final String VALIDATION = """
        {"code":"VALIDATION_FAILED","message":"Thông tin không hợp lệ.","fieldErrors":{"email":"Email không hợp lệ."}}
        """;
    public static final String INVALID_REQUEST = """
        {"code":"INVALID_REQUEST","message":"Nội dung yêu cầu không hợp lệ.","fieldErrors":{}}
        """;
    public static final String PROFILE_VALIDATION = """
        {"code":"VALIDATION_FAILED","message":"Thông tin không hợp lệ.","fieldErrors":{"fullName":"Họ tên không được để trống."}}
        """;
    public static final String PASSWORD_VALIDATION = """
        {"code":"VALIDATION_FAILED","message":"Thông tin không hợp lệ.","fieldErrors":{"newPassword":"Mật khẩu phải có ít nhất 8 ký tự và không vượt quá 72 byte UTF-8."}}
        """;
    public static final String REFRESH_VALIDATION = """
        {"code":"VALIDATION_FAILED","message":"Thông tin không hợp lệ.","fieldErrors":{"refreshToken":"Refresh token không hợp lệ."}}
        """;
    public static final String INVALID_CLIENT = """
        {"code":"INVALID_CLIENT_TYPE","message":"Loại client phải là web hoặc mobile.","fieldErrors":{}}
        """;
    public static final String UNAUTHORIZED = """
        {"code":"UNAUTHORIZED","message":"Vui lòng đăng nhập lại.","fieldErrors":{}}
        """;
    public static final String CREDENTIALS = """
        {"code":"INVALID_CREDENTIALS","message":"Email hoặc mật khẩu không đúng.","fieldErrors":{}}
        """;
    public static final String SUSPENDED = """
        {"code":"ACCOUNT_SUSPENDED","message":"Tài khoản đã bị tạm ngưng.","fieldErrors":{}}
        """;
    public static final String ORIGIN = """
        {"code":"AUTH_CLIENT_REJECTED","message":"Nguồn yêu cầu không hợp lệ.","fieldErrors":{}}
        """;
    public static final String CORS_ORIGIN = """
        {"code":"ORIGIN_REJECTED","message":"Nguồn yêu cầu không được phép.","fieldErrors":{}}
        """;
    public static final String DUPLICATE_EMAIL = """
        {"code":"EMAIL_ALREADY_EXISTS","message":"Email đã được sử dụng.","fieldErrors":{}}
        """;
    public static final String CONFLICT = """
        {"code":"DATA_CONFLICT","message":"Thông tin đã tồn tại hoặc không đáp ứng ràng buộc dữ liệu.","fieldErrors":{}}
        """;
    public static final String INVALID_REFRESH = """
        {"code":"INVALID_REFRESH_TOKEN","message":"Refresh token không hợp lệ hoặc đã hết hạn.","fieldErrors":{}}
        """;
    public static final String REUSE = """
        {"code":"REFRESH_TOKEN_REUSED","message":"Phiên đăng nhập đã bị thu hồi. Vui lòng đăng nhập lại.","fieldErrors":{}}
        """;
    public static final String REQUIRED_REFRESH = """
        {"code":"REFRESH_TOKEN_REQUIRED","message":"Vui lòng cung cấp refresh token.","fieldErrors":{}}
        """;
    public static final String COOKIE_REFRESH = """
        {"code":"COOKIE_REFRESH_REQUIRED","message":"Client web phải gửi refresh token qua cookie.","fieldErrors":{}}
        """;
    public static final String CURRENT_PASSWORD = """
        {"code":"CURRENT_PASSWORD_INCORRECT","message":"Mật khẩu hiện tại không đúng.","fieldErrors":{}}
        """;
}
