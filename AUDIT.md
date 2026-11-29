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
