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

Hardened (post-audit):
- `matchesGroupMembers` enforces exact set equality between subcollection `memberUids` (`cycles`, `members`, `mealEntries`, `transactions`, `activityLogs`) and the parent `messGroups/{groupId}.memberUids`, closing arbitrary `memberUids` injection and audit-log hiding.
- `users/{userId}.activeGroupId` validated against `messGroups` membership (`isAllowedActiveGroup`) on assignment.
- `cycles` creation and non-closed updates require `canEditMealsAndExpenses(groupId)`; `messGroups.activeCycleId` updates require `canEditMealsAndExpenses(groupId)`.
- `isCycleOpenForWrites` enforces the `CLOSED` cycle lock server-side for `mealEntries`, `transactions`, and `activityLogs` creates/updates/deletes (while allowing pure `memberUids` sync).
- `transactions` updates restricted to `isGroupManager(groupId) || existing().createdByUid == request.auth.uid`.
- Removed members are added to `blockedUids` and blocked from rejoining via Action C; managers can rotate `inviteCode` atomically (`regenerateInviteCode`).

Remaining design notes:
- `avatarBase64` allows up to ~90k chars per member and now validates Base64 charset (`^[A-Za-z0-9+/=]+$`) in `firestore.rules`.
- `messInvites` readable by any signed-in user with a valid code (by design). Codes use an unambiguous 32-char `SecureRandom` charset and can now be rotated by the manager.

## 2. Android App Code

Strengths:
- Uses Firebase Auth (email/password), Firestore, WorkManager, DataStore.
- No hardcoded secrets found; `secrets-gradle-plugin` explicitly ignores `GEMINI_API_KEY`, `*API_KEY*`, `*SECRET*`, and `*TOKEN*`.
- Login/sign-up/reset throttling and per-account lockout (`LoginThrottlePreferences` + `LoginThrottlePolicy`): progressive cooldowns on early failures, 15-minute per-account lockout after 5 failed sign-in or sign-up attempts persisted via DataStore, 60-second password-reset cooldown, and enumeration-safe auth error messages.
- File upload/import hardening: `ProfilePhotoCodec` enforces image MIME types, 15 MB stream cap, `inJustDecodeBounds` dimension limits, and `inSampleSize` downsampling; `MemberAvatar` checks bounds before decode; `XlsxCodec.readWorkbook` enforces ZIP magic bytes, 5 MB compressed cap, 64 entries, 2 MB/entry & 10 MB total decompressed cap, `..` traversal rejection, 10,000 row limit, and DTD-disabled XML parsing.
- Export safety: `ReportDownloader` neutralizes CSV/spreadsheet formula injection (`=`, `+`, `-`, `@`, `\t`, `\r`) on string cells while preserving numeric balances, and `XlsxCodec.escapeXml` strips invalid XML 1.0 control characters.
- `propagateMemberUidsIfNeeded` fixed to sync only `memberUids` + `updatedAt` (no disallowed `editorUids` / `editPermissionsInitialized` fields on subcollections).
- `MessViewModel` / `MessAppScaffold` / `LedgerScreen` / `MealsScreen` / `ExpensesScreen` enforce manager/editor UI guards (`updateGroupSettings`, `startNewCycle`, `importXlsxFromStream`, `deleteTransaction`, local cycle viewing for read-only members).
- `android:allowBackup="false"` with explicit `backup_rules.xml` and `data_extraction_rules.xml` exclusions, and email/PII stripped from `FirestoreErrorHandler` release logs.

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
2. XSS / Formula Injection — ✅ Pass (Jetpack Compose renders text safely; CSV export neutralizes formula prefixes; XLSX XML escapes tags and strips invalid XML 1.0 control chars).
3. CSRF — ✅ N/A (native Android app; Firebase Auth tokens, no cookie-based CSRF surface).
4. File Upload Validation — ✅ Pass (`ProfilePhotoCodec` checks image MIME, 15 MB cap, bounds, `inSampleSize`, and JPEG `<= 60 KB`; `XlsxCodec` enforces ZIP magic, 5 MB compressed / 10 MB decompressed / 64-entry / 10k-row bounds and DTD-safe parsing; `firestore.rules` validates Base64 charset `<= 90k`).
5. SSRF — ✅ N/A (no server-side outbound fetch from the app; client-only).

### 02 // Auth & Access Control
6. BOLA/IDOR — ✅ Pass (Firestore rules enforce group membership, subcollection `matchesGroupMembers`, `users.activeGroupId` membership, creator/manager update+delete on `transactions`, and `blockedUids` on rejoin).
7. Rate Limiting — ⚠️ Partial (Client enforces progressive throttling + 5-failure 15-min per-account lockout + 60s reset cooldown; server-side Identity Platform blocking + Firebase App Check still needed in Console to block direct REST calls).
8. Secure Password Hashing — ✅ N/A (delegated to Firebase Auth).
9. MFA — ⚠️ Optional (Firebase supports MFA; not enabled in app). Enable for admin/manager if desired.
10. Server-Side Permissions — ✅ Pass (RBAC, `CLOSED` cycle lock, and `blockedUids` enforced in `firestore.rules`; UI checks match).
11. Row Level Security — ✅ Pass (Firestore security rules act as RLS; covered by `firestore.test.js` and `MessRepositoryRuleTest`).

### 03 // Secrets & Tokens
12. JWT Secret Security — ✅ N/A (Firebase manages ID tokens; app uses short-lived tokens via SDK).
13. Server-Side API Keys — ⚠️ Partial (`secrets-gradle-plugin` ignores `GEMINI_API_KEY`/`*API_KEY*`/`*SECRET*`/`*TOKEN*`; `google-services.json` public client key still needs Google Cloud Console package + SHA-1 + API restrictions).
14. Zero LocalStorage Tokens — ✅ Pass (tokens handled by Firebase SDK; `allowBackup="false"` and explicit backup/transfer exclusions configured).
15. No Default Credentials — ✅ Pass (no default admin/test accounts shipped).

### 04 // Config & Hygiene
16. Strict CORS — ✅ N/A (no custom HTTP server/CORS surface in the app).
17. Webhook Signatures — ✅ N/A (no inbound webhooks in the app).
18. Disable Source Maps — ✅ N/A (Android release build; no JS source maps).
19. Clean Production Logs — ✅ Pass (`FirestoreErrorHandler` scrubs email/PII and gates debug details behind `BuildConfig.DEBUG`).
20. Dependency Patching — ⚠️ Action (run Gradle dependency updates and check CVEs for Firebase/Compose before release).

### Action items
- Restrict the Firebase API key in Google Cloud Console (package + SHA-1 + allowed APIs).
- Enable Firebase App Check (Play Integrity) for production.
- Enable Email Enumeration Protection and (if needed) Identity Platform auth blocking/throttling in Firebase Console.
- Run CI offline tests (`gradle :app:testDebugUnitTest`), Firestore emulator rules tests (`node --test firestore.test.js`), and dependency scan before release.
