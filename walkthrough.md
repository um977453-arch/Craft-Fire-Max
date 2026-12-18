# Security Summary

**Reviewed Files**: 14
**Issues Resolved**: 3

### Issues Resolved
| Area | File | Line | What Was Happening | Impact | Status | How It Was Fixed |
|---|---|---|---|---|---|---|
| Admin Authorization | `firestore.rules`, `AdminGiftModal.tsx`, `SettingsModal.tsx` | 23 | Client-side hidden tap gesture and legacy email checks could expose admin UI outside the sole authorized owner. | High | Fixed | Removed the hidden gesture backdoor, restricted all Admin Panel UI and Cloud Firestore admin rules exclusively to verified `pm8549013@gmail.com`, and added server-side rule enforcement on `/serverConfig/live` and `/players`. |
| Client Score & Currency Integrity | `firestore.rules`, `secureStorage.ts`, `SecurityGuard.kt` | 91 | Client state in WebView `localStorage` and player updates lacked hardware-backed encryption, tamper checks, and server-side numeric bounds. | High | Fixed | Added R8 code obfuscation (`isMinifyEnabled = true`), Android KeyStore AES-256-GCM + APK SHA-256 certificate verification + hook detection (`SecurityGuard.kt`), HMAC-SHA256-signed local state (`secureStorage.ts`), and server-side Firestore delta/max bounds plus `/scoreSubmissions` logging. |
| Ad Network & Auth Surface | `SponsorRewardModal.tsx`, `AdsterraBanner.tsx`, `LoginScreen.tsx` | 1 | Third-party Adsterra external scripts and legacy auth paths enlarged untrusted WebView execution surface. | Medium | Fixed | Removed all Adsterra scripts and external ad iframes, replaced rewarded claims with verified Unity Ads (`800459127` / `BP_Rewarded_Android`) `COMPLETED` callbacks, and restricted auth to Google Sign-In + Guest. |

### Safeguards Verified
| Area | File | How It's Protected |
|---|---|---|
| Code Obfuscation & Shrinking | `app/build.gradle.kts`, `app/proguard-rules.pro` | Enables R8 minification, resource shrinking, class repackaging (`-repackageclasses 'cf'`), and source-file attribute stripping in release builds while preserving required `@JavascriptInterface` bridges. |
| Hardware Encryption & Anti-Tamper | `app/src/main/java/com/example/security/SecurityGuard.kt` | Verifies package name (`com.aistudio.leaguemax.brgame`), APK signing certificate SHA-256, release debuggable flag, and Xposed/Frida hook classes; wraps HMAC secret using `AndroidKeyStore` AES-256-GCM (`CraftFireAesKeyV1`). |
| Server-Side Validation & Admin Lock | `firestore.rules` | Enforces global default-deny, restricts `/serverConfig/live` writes and player directory listing to verified `pm8549013@gmail.com`, caps per-update currency/level/kill jumps, and validates signed `/scoreSubmissions` bounds (`kills <= 50`, `damage <= 25000`). |

## PoC Verification

### Blocked Client Currency/Score Hack & Unauthorized Admin Write

#### Summary
| Field | Value |
|---|---|
| Issue Type | Privilege Escalation & Client-Side Score/Currency Tampering |
| Impact | High |
| Affected File | `firestore.rules:23,91,138,193` |
| Test Scenario | Non-admin user (`um977453@gmail.com`) attempts to write `/serverConfig/live` or list `/players`; authenticated player attempts `+999,999` diamonds update, `+100` level jump, `gameUid` rewrite, or `kills: 999` score submission. |

#### How It Was Fixed
Added strict verified-email identity checks (`isAdmin()` checking `email_verified == true` and `email == 'pm8549013@gmail.com'`) plus numeric delta caps in `isValidOwnerPlayerUpdate` and strict bounds in `isValidScoreSubmission`. Verified via live Firestore Emulator unit tests (`firestore.test.js`, 4/4 tests passing) and deployed to the active project via `DeployRules`.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | Forged update (`diamonds: 999999`) or forged admin write (`serverConfig/live`) reaches Firestore rules engine | Request evaluated against `/players/{userId}` (`firestore.rules:226`) or `/serverConfig/{configId}` (`firestore.rules:199`) |
| 2 | `isValidOwnerPlayerUpdate` checks `data.diamonds <= prev.diamonds + 5000`; `isAdmin()` checks verified `pm8549013@gmail.com`; `isValidScoreSubmission` checks `kills <= 50` | Bounds or identity check evaluates to `false` |
| 3 | Firestore rejects the commit with `PERMISSION_DENIED` (confirmed by `assertFails` in `firestore.test.js`) | **Handled Safely** |

#### Conclusion
**Fix Verified** - Automated Firestore Emulator security tests confirm that hacked currency/level jumps, forged match scores, and unauthorized admin configuration writes are deterministically rejected server-side while legitimate gameplay syncs and verified `pm8549013@gmail.com` admin updates succeed.
