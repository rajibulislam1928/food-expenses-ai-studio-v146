# Audit Report — Food Expenses (v1.4.16 / build 56)

Date: 2026-11-29

## Summary

Overall the project is well-structured (Compose + Firebase + WorkManager) with hardened Firestore rules and no tracked signing secrets. Key issues found are mostly operational (Play Console access, upload key registration) and a few code/rule robustness items.

## 1. Security — Firestore Rules (`firestore.rules`)

Strengths:
- Default deny global rule.
- Invite lookup is get-only by exact 6-char code; listing disabled.
- Group reads restricted to members.
- Join flow validated atomically (Action C) with member/editor UID invariants.
- Manager permissions enforced via `managerAlwaysEnabled` / `managerMemberAlwaysEnabled`.

Findings:
- `isValidMemberUidsList` only validates the first element; remaining UIDs are not individually size/charset-checked. Low risk but tighten if hardening further.
- `avatarBase64` allows up to ~90k per member; large payloads could be abused. Consider lowering or validating.
- `messInvites` readable by any signed-in user with a valid code (by design). Ensure codes are unguessable (current charset excludes ambiguous chars — good).
- `editorUids` must remain a subset of `memberUids` (enforced). Good.

## 2. Android App Code

Strengths:
- Uses Firebase Auth (email/password + Google), Firestore, WorkManager, DataStore.
- No hardcoded secrets found.
- `runCatching` + `handleFirestoreError` for error reporting.

Findings / Fixed:
- **Join-by-invite-code (FIXED in v1.4.16):** v1.4.15 read the group document before joining, which Firestore rules reject for non-members, causing silent join failure. Fixed by removing the pre-read and using atomic `arrayUnion`.
- `joinMessGroupByInviteCode` creates a member row only if not already linked; retried joins are handled. Good.
- `observeUserGroups` relies on `memberUids` array-contains; newly joined users appear after the group update propagates. Acceptable.
- Ensure `onSuccess` is wired in all entry points so the UI navigates after join (checked in `MessAppScaffold` — both NeedsGroup and dialog flows).

## 3. Repository / Release Hygiene

Strengths:
- No `.env`, `.jks`, or `.keystore` tracked.
- MIT License added.
- CI workflow verifies tag/version match and refuses debug-signed release APKs.

Findings:
- `app/google-services.json` is tracked. This is expected for Firebase client config, but restrict the API key in Google Cloud Console (Android app restriction by package + SHA-1).
- Large binary assets tracked (`public/assets/aistudio/IMG_...jpg` ~9.6 MB). Consider Git LFS or removal to reduce clone size.
- Release signing secrets are required in CI; missing secrets block release builds.

## 4. APK Inspection (upload-signed build 56)

- Package: `com.aistudio.messexpense.kmrxqp`
- Version: 1.4.16 (build 56)
- Min SDK 24 / Target SDK 36.
- Permissions: INTERNET, ACCESS_NETWORK_STATE, POST_NOTIFICATIONS, WAKE_LOCK, RECEIVE_BOOT_COMPLETED, FOREGROUND_SERVICE, READ_GSERVICES. Reasonable for the feature set.
- Signed with dedicated upload key (not Android debug). V2/V3 verified; V1 false (acceptable for Android 7+).
- Exported components are library-provided (WorkManager/Firebase); review any custom exported activities — none found beyond standard.

## 5. Operational Items (not code)

1. Play Console access / ownership unknown.
2. Register the upload key (SHA-256: `F0:21:29:CE:B9:B9:29:F8:C1:02:6E:4C:76:67:0E:70:58:CF:BC:F7:0D:9C:03:6F:E7:F6:4D:64:F3:D1:F8:C7`) with Play App Signing.
3. GitHub installs need an in-app updater (Play In-App Updates won't apply).
4. On-device validation of manager Meals/Expenses permissions and join flow still pending.

## Recommendation

Ship v1.4.16 build 56 (join fix) as the baseline, complete Play Console ownership + upload key registration, then implement the GitHub-based in-app updater.

## 6. Production Security Checklist (20 items)

Legend: ✅ Pass/N/A (not applicable to this stack), ⚠️ Partial, ❌ Needs action.

### 01 // Injection & Input
1. SQL Injection — ✅ N/A (Firestore NoSQL; no raw string-concatenated queries).
2. XSS — ✅ N/A (Jetpack Compose renders text safely; no WebView or HTML injection).
3. CSRF — ✅ N/A (native Android app; Firebase Auth tokens, no cookie-based CSRF surface).
4. File Upload Validation — ✅ Pass (avatar compressed to JPEG with size cap; XLSX parsed via XmlPullParser; no server-side upload endpoint).
5. SSRF — ✅ N/A (no server-side outbound fetch from the app; client-only).

### 02 // Auth & Access Control
6. BOLA/IDOR — ✅ Pass (Firestore rules enforce `request.auth.uid in memberUids` on all group data; ownership checked server-side).
7. Rate Limiting — ⚠️ Partial (Firebase Auth has built-in throttling; no app-level rate limit on Firestore reads). Consider Firebase App Check + budget alerts.
8. Secure Password Hashing — ✅ N/A (delegated to Firebase Auth).
9. MFA — ⚠️ Optional (Firebase supports MFA; not enabled in app). Enable for admin/manager if desired.
10. Server-Side Permissions — ✅ Pass (RBAC enforced in Firestore rules; UI checks are cosmetic only).
11. Row Level Security — ✅ Pass (Firestore security rules act as RLS; tested by MessRepositoryRuleTest).

### 03 // Secrets & Tokens
12. JWT Secret Security — ✅ N/A (Firebase manages ID tokens; app uses short-lived tokens via SDK).
13. Server-Side API Keys — ⚠️ Partial (`google-services.json` is client config with a public API key; restrict it in Google Cloud Console by package name + SHA-1).
14. Zero LocalStorage Tokens — ✅ Pass (tokens handled by Firebase SDK, not in app SharedPreferences as plaintext).
15. No Default Credentials — ✅ Pass (no default admin/test accounts shipped).

### 04 // Config & Hygiene
16. Strict CORS — ✅ N/A (no custom HTTP server/CORS surface in the app).
17. Webhook Signatures — ✅ N/A (no inbound webhooks in the app).
18. Disable Source Maps — ✅ N/A (Android release build; no JS source maps).
19. Clean Production Logs — ⚠️ Partial (Log.w calls exist; ensure no PII/tokens logged. Review `MessViewModel` logging).
20. Dependency Patching — ⚠️ Action (run Gradle dependency updates + `npm audit` not applicable; use Gradle `dependencyUpdates` and check CVEs for Firebase/Compose).

### Action items
- Restrict the Firebase API key in Google Cloud Console (package + SHA-1).
- Enable Firebase App Check for production.
- Review logging statements for PII.
- Run dependency vulnerability scan before each release.
