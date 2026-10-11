# HSMIBot API documentation conventions

For every new or changed endpoint, define its OpenAPI contract alongside implementation.
Use controller annotations rather than centralized path switches that overwrite other modules.

- Every controller has a module @Tag. Use Authentication, Accounts, House Management,
  Mapping, Workflow & Mission, and Alert, Media & History as applicable.
- Every operation has a stable unique operationId, concise Vietnamese summary and description
  covering purpose, authentication, required permissions, input rules and side effects.
- Document public endpoints explicitly without Bearer security; protected endpoints use bearerAuth.
  Hide injected AuthenticationPrincipal and servlet objects from caller parameters.
- Describe headers, path/query parameters, required/optional behavior, defaults and accepted values.
  X-Client-Type accepts web/mobile, defaults to web, and is not authentication or authorization.
- Annotate request/response DTOs with @Schema descriptions, examples, formats and required fields.
  Passwords use writeOnly/password format; custom byte limits must be explained.
  Use fictitious examples only. Runtime validation is separate from documentation.
- Document each actual success/error status using @ApiResponses, typed schemas and JSON examples.
  Examples must match current runtime envelopes and error codes; never silently change runtime
  response formats just to match an illustrative example.
- Web refresh is HttpOnly cookie based; mobile refresh uses JSON from native clients without
  Origin/Cookie. Swagger runs in web mode and uses {} for refresh/logout.
  Describe cookies, token rotation/reuse, expiry and logout/password-change effects.
- Account never stores role. House permissions resolve accountId + houseId -> HouseMember.
  Document OWNER/MEMBER permissions for House endpoints and enforce them at runtime.
- Expand documentation scanning for new modules; do not document endpoints that are not implemented.
- Keep springdoc pinned to a version compatible with the project's Spring Boot major version.
- Verify generated JSON/YAML, schemas/examples/security and UI access after contract changes.
- Local-password accounts start PENDING_VERIFICATION and require email OTP before login, including legacy accounts.
  New Google accounts become ACTIVE with emailVerifiedAt after backend verification of Google's signed email_verified claim; no HSMIBot OTP.
  Account status uses ACTIVE/INACTIVE/PENDING_VERIFICATION only; INACTIVE never gains access through OTP or Google.
  Document OTP as a six-digit string, never return/log it, and keep verification separate from status.
  Verification does not issue a session. OTP request uses a generic acknowledgement and persistent limits.
- Google ID tokens are distinct from HSMIBot JWTs. Document successful (200) and
  link-required (409) responses. Never auto-link matching email; linking requires JWT + current password.
  Account may have no password; first-password setup and recovery are not implemented.
