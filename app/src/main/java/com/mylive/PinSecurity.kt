package com.mylive

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

sealed class PinCheckResult {
    object Success : PinCheckResult()
    data class Wrong(val attemptsLeft: Int, val nextLockMinutes: Long) : PinCheckResult()
    data class LockedOut(val remainingMs: Long, val lockMinutes: Long, val stage: Int) : PinCheckResult()
}

/**
 * Hardened Studio PIN manager with strict escalating lockout:
 * - 3 wrong attempts -> 30 min lockout
 * - Next 3 wrong attempts -> 40 min lockout
 * - Next 3 wrong attempts -> 50 min lockout
 * - Next 3 wrong attempts -> 60 min lockout (final cap; repeats at 60 min)
 *
 * Security protections:
 * - PBKDF2-HMAC-SHA256 (120,000 iterations, random 16-byte per-install salt)
 * - Constant-time hash comparison (`MessageDigest.isEqual`)
 * - Seamless upgrade of legacy SHA-256 / plaintext PINs after successful login
 * - Synchronous `.commit()` persistence so killing the app never resets strikes or timers
 * - Monotonic `SystemClock.elapsedRealtime()` + `BOOT_COUNT` check so changing the
 *   tablet date/time cannot skip an active lockout on the same boot
 * - Device-reboot persistence carries over remaining lockout time safely
 */
object PinSecurity {
    const val MAX_ATTEMPTS_PER_CYCLE = 3
    const val MAX_LOCK_STAGE = 4 // 1->30m, 2->40m, 3->50m, 4->60m (final cap)
    private const val PBKDF2_ITERATIONS = 120_000
    private const val PBKDF2_KEY_BITS = 256
    private const val SALT_BYTES = 16

    private const val KEY_PIN = "pin"
    private const val KEY_PIN_ENABLED = "pinEnabled"
    private const val KEY_PIN_EXPLICIT_OFF = "pinExplicitOff"
    private const val KEY_WRONG = "pinWrongAttempts"
    private const val KEY_STAGE = "pinLockStage"
    private const val KEY_UNTIL_ELAPSED = "pinLockUntilElapsed"
    private const val KEY_UNTIL_WALL = "pinLockUntilWall"
    private const val KEY_DURATION_MS = "pinLockDurationMs"
    private const val KEY_BOOT_COUNT = "pinLockBootCount"
    private const val KEY_LAST_REM_MS = "pinLockLastRemMs"
    private const val KEY_LAST_WALL = "pinLockLastWall"

    fun lockoutMinutesForStage(stage: Int): Long =
        (30L + (stage.coerceAtLeast(1) - 1) * 10L).coerceAtMost(60L)

    fun nextLockMinutes(prefs: Prefs): Long {
        val nextStage = (prefs.int(KEY_STAGE, 0) + 1).coerceAtMost(MAX_LOCK_STAGE)
        return lockoutMinutesForStage(nextStage)
    }

    fun currentStage(prefs: Prefs): Int = prefs.int(KEY_STAGE, 0).coerceIn(0, MAX_LOCK_STAGE)

    fun wrongAttempts(prefs: Prefs): Int = prefs.int(KEY_WRONG, 0).coerceIn(0, MAX_ATTEMPTS_PER_CYCLE)

    fun attemptsLeft(prefs: Prefs): Int = (MAX_ATTEMPTS_PER_CYCLE - wrongAttempts(prefs)).coerceIn(0, MAX_ATTEMPTS_PER_CYCLE)

    fun hasPin(prefs: Prefs): Boolean = prefs.str(KEY_PIN).isNotEmpty()

    /**
     * Require PIN on launch whenever a PIN exists OR on a fresh install unless the owner
     * explicitly turned it off after verifying their current PIN.
     */
    fun shouldRequireGateOnLaunch(prefs: Prefs): Boolean =
        hasPin(prefs) || !prefs.bool(KEY_PIN_EXPLICIT_OFF, false)

    fun isPinProtectionActive(prefs: Prefs): Boolean =
        hasPin(prefs) && prefs.bool(KEY_PIN_ENABLED, true)

    fun hashPinPbkdf2(pin: String): String {
        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        val derived = derivePbkdf2(pin, salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hashB64 = Base64.encodeToString(derived, Base64.NO_WRAP)
        return listOf("pbkdf2", PBKDF2_ITERATIONS.toString(), saltB64, hashB64).joinToString("$")
    }

    private fun derivePbkdf2(pin: String, salt: ByteArray, iterations: Int, keyBits: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, keyBits)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun legacySha256(pin: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest("mylive:$pin".toByteArray(Charsets.UTF_8))

    private fun matchesStoredPin(input: String, saved: String): Boolean {
        if (saved.isEmpty()) return false
        if (saved.startsWith("pbkdf2$")) {
            val parts = saved.split('$')
            if (parts.size != 4) return false
            val iters = parts[1].toIntOrNull() ?: return false
            if (iters < 10_000 || iters > 1_000_000) return false
            val salt = runCatching { Base64.decode(parts[2], Base64.NO_WRAP) }.getOrNull() ?: return false
            val expected = runCatching { Base64.decode(parts[3], Base64.NO_WRAP) }.getOrNull() ?: return false
            val actual = derivePbkdf2(input, salt, iters, expected.size * 8)
            return MessageDigest.isEqual(actual, expected)
        }
        // Backward compatibility with v1/v2/v3.0/v3.1 single-round SHA-256 hex (or ancient plaintext)
        val legacyHex = legacySha256(input).joinToString("") { "%02x".format(it) }
        val inputBytes = input.toByteArray(Charsets.UTF_8)
        val savedBytes = saved.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(legacyHex.toByteArray(Charsets.UTF_8), savedBytes) ||
            MessageDigest.isEqual(inputBytes, savedBytes)
    }

    private fun currentBootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)

    /**
     * Returns remaining active lockout duration in ms (0 if unlocked for attempts).
     * Automatically clears expired lock timestamps while preserving `lockStage` so the
     * next 3 failed attempts escalate properly (30m -> 40m -> 50m -> 60m cap).
     */
    @Synchronized
    fun remainingLockoutMs(context: Context, prefs: Prefs, persistSnapshot: Boolean = false): Long {
        val durMs = prefs.lng(KEY_DURATION_MS, 0L)
        if (durMs <= 0L) return 0L

        val curBoot = currentBootCount(context)
        val savedBoot = prefs.int(KEY_BOOT_COUNT, -1)
        val curElapsed = SystemClock.elapsedRealtime()
        val curWall = System.currentTimeMillis()
        val untilElapsed = prefs.lng(KEY_UNTIL_ELAPSED, 0L)
        val lastRem = prefs.lng(KEY_LAST_REM_MS, durMs).coerceIn(0L, durMs)
        val lastWall = prefs.lng(KEY_LAST_WALL, curWall)

        // Same boot: pure monotonic elapsedRealtime() — 100% immune to clock tampering!
        if (curBoot >= 0 && savedBoot == curBoot && untilElapsed > 0L) {
            val rawRem = untilElapsed - curElapsed
            if (rawRem <= 0L) {
                clearActiveLockKeepStage(prefs)
                return 0L
            }
            // Guard against unexpected elapsedRealtime inconsistency
            val clamped = rawRem.coerceIn(1L, durMs)
            if (rawRem > durMs) {
                val safeRem = lastRem.coerceIn(1_000L, durMs)
                prefs.sp.edit()
                    .putLong(KEY_UNTIL_ELAPSED, curElapsed + safeRem)
                    .putLong(KEY_UNTIL_WALL, curWall + safeRem)
                    .putLong(KEY_LAST_REM_MS, safeRem)
                    .putLong(KEY_LAST_WALL, curWall)
                    .commit()
                return safeRem
            }
            if (persistSnapshot) {
                prefs.sp.edit()
                    .putLong(KEY_LAST_REM_MS, clamped)
                    .putLong(KEY_LAST_WALL, curWall)
                    .apply()
            }
            return clamped
        }

        // Device rebooted (or BOOT_COUNT unavailable): carry over conservatively!
        val wallDelta = curWall - lastWall
        if (wallDelta < 0L) {
            // Clock was rolled backward: never reduce remaining time; re-anchor to this boot.
            val safeRem = lastRem.coerceIn(1_000L, durMs)
            reAnchorLock(prefs, curBoot, curElapsed, curWall, safeRem)
            return safeRem
        }
        val rem = lastRem - wallDelta
        if (rem <= 0L) {
            clearActiveLockKeepStage(prefs)
            return 0L
        }
        val clamped = rem.coerceIn(1L, durMs)
        reAnchorLock(prefs, curBoot, curElapsed, curWall, clamped)
        return clamped
    }

    private fun reAnchorLock(prefs: Prefs, boot: Int, elapsed: Long, wall: Long, remMs: Long) {
        prefs.sp.edit()
            .putInt(KEY_BOOT_COUNT, boot)
            .putLong(KEY_UNTIL_ELAPSED, elapsed + remMs)
            .putLong(KEY_UNTIL_WALL, wall + remMs)
            .putLong(KEY_LAST_REM_MS, remMs)
            .putLong(KEY_LAST_WALL, wall)
            .commit()
    }

    private fun clearActiveLockKeepStage(prefs: Prefs) {
        prefs.sp.edit()
            .putLong(KEY_DURATION_MS, 0L)
            .putLong(KEY_UNTIL_ELAPSED, 0L)
            .putLong(KEY_UNTIL_WALL, 0L)
            .putLong(KEY_LAST_REM_MS, 0L)
            .putLong(KEY_LAST_WALL, 0L)
            .commit()
    }

    /** Call inside a background thread because PBKDF2 uses 120k iterations. */
    @Synchronized
    fun verifyPin(
        context: Context,
        prefs: Prefs,
        input: String,
        resetLockoutOnSuccess: Boolean = true
    ): PinCheckResult {
        val activeLock = remainingLockoutMs(context, prefs)
        if (activeLock > 0L) {
            val stage = currentStage(prefs).coerceAtLeast(1)
            return PinCheckResult.LockedOut(activeLock, lockoutMinutesForStage(stage), stage)
        }

        val saved = prefs.str(KEY_PIN)
        if (matchesStoredPin(input, saved)) {
            val editor = prefs.sp.edit()
                .putBoolean(KEY_PIN_ENABLED, true)
                .putBoolean(KEY_PIN_EXPLICIT_OFF, false)
            if (resetLockoutOnSuccess) {
                editor
                    .putInt(KEY_WRONG, 0)
                    .putInt(KEY_STAGE, 0)
                    .putLong(KEY_DURATION_MS, 0L)
                    .putLong(KEY_UNTIL_ELAPSED, 0L)
                    .putLong(KEY_UNTIL_WALL, 0L)
                    .putLong(KEY_LAST_REM_MS, 0L)
                    .putLong(KEY_LAST_WALL, 0L)
                    .putInt(KEY_BOOT_COUNT, -1)
            }
            // Silently upgrade legacy SHA-256 / plaintext PIN to salted PBKDF2
            if (!saved.startsWith("pbkdf2$")) {
                editor.putString(KEY_PIN, hashPinPbkdf2(input))
            }
            editor.commit()
            return PinCheckResult.Success
        }

        val wrong = wrongAttempts(prefs) + 1
        if (wrong >= MAX_ATTEMPTS_PER_CYCLE) {
            val nextStage = (currentStage(prefs) + 1).coerceAtMost(MAX_LOCK_STAGE)
            val mins = lockoutMinutesForStage(nextStage)
            val durMs = mins * 60_000L
            val curBoot = currentBootCount(context)
            val curElapsed = SystemClock.elapsedRealtime()
            val curWall = System.currentTimeMillis()
            prefs.sp.edit()
                .putInt(KEY_WRONG, 0)
                .putInt(KEY_STAGE, nextStage)
                .putLong(KEY_DURATION_MS, durMs)
                .putInt(KEY_BOOT_COUNT, curBoot)
                .putLong(KEY_UNTIL_ELAPSED, curElapsed + durMs)
                .putLong(KEY_UNTIL_WALL, curWall + durMs)
                .putLong(KEY_LAST_REM_MS, durMs)
                .putLong(KEY_LAST_WALL, curWall)
                .commit()
            return PinCheckResult.LockedOut(durMs, mins, nextStage)
        }

        prefs.sp.edit().putInt(KEY_WRONG, wrong).commit()
        return PinCheckResult.Wrong(
            attemptsLeft = MAX_ATTEMPTS_PER_CYCLE - wrong,
            nextLockMinutes = nextLockMinutes(prefs)
        )
    }

    /** Records a failed Face Lock attempt using the exact same 3 -> 30m -> 40m -> 50m -> 60m lockout. */
    @Synchronized
    fun recordFailedAttempt(context: Context, prefs: Prefs): PinCheckResult {
        val activeLock = remainingLockoutMs(context, prefs)
        if (activeLock > 0L) {
            val stage = currentStage(prefs).coerceAtLeast(1)
            return PinCheckResult.LockedOut(activeLock, lockoutMinutesForStage(stage), stage)
        }
        val wrong = wrongAttempts(prefs) + 1
        if (wrong >= MAX_ATTEMPTS_PER_CYCLE) {
            val nextStage = (currentStage(prefs) + 1).coerceAtMost(MAX_LOCK_STAGE)
            val mins = lockoutMinutesForStage(nextStage)
            val durMs = mins * 60_000L
            val curBoot = currentBootCount(context)
            val curElapsed = SystemClock.elapsedRealtime()
            val curWall = System.currentTimeMillis()
            prefs.sp.edit()
                .putInt(KEY_WRONG, 0)
                .putInt(KEY_STAGE, nextStage)
                .putLong(KEY_DURATION_MS, durMs)
                .putInt(KEY_BOOT_COUNT, curBoot)
                .putLong(KEY_UNTIL_ELAPSED, curElapsed + durMs)
                .putLong(KEY_UNTIL_WALL, curWall + durMs)
                .putLong(KEY_LAST_REM_MS, durMs)
                .putLong(KEY_LAST_WALL, curWall)
                .commit()
            return PinCheckResult.LockedOut(durMs, mins, nextStage)
        }
        prefs.sp.edit().putInt(KEY_WRONG, wrong).commit()
        return PinCheckResult.Wrong(
            attemptsLeft = MAX_ATTEMPTS_PER_CYCLE - wrong,
            nextLockMinutes = nextLockMinutes(prefs)
        )
    }

    /** Resets strikes and escalation tier ONLY after full authentication (PIN + Face Lock). */
    @Synchronized
    fun markFullUnlockSuccess(prefs: Prefs) {
        prefs.sp.edit()
            .putInt(KEY_WRONG, 0)
            .putInt(KEY_STAGE, 0)
            .putLong(KEY_DURATION_MS, 0L)
            .putLong(KEY_UNTIL_ELAPSED, 0L)
            .putLong(KEY_UNTIL_WALL, 0L)
            .putLong(KEY_LAST_REM_MS, 0L)
            .putLong(KEY_LAST_WALL, 0L)
            .putInt(KEY_BOOT_COUNT, -1)
            .commit()
    }

    /** Saves a newly created or changed PIN using salted PBKDF2 and resets lockout state. */
    @Synchronized
    fun setNewPin(prefs: Prefs, newPin: String) {
        prefs.sp.edit()
            .putString(KEY_PIN, hashPinPbkdf2(newPin))
            .putBoolean(KEY_PIN_ENABLED, true)
            .putBoolean(KEY_PIN_EXPLICIT_OFF, false)
            .putInt(KEY_WRONG, 0)
            .putInt(KEY_STAGE, 0)
            .putLong(KEY_DURATION_MS, 0L)
            .putLong(KEY_UNTIL_ELAPSED, 0L)
            .putLong(KEY_UNTIL_WALL, 0L)
            .putLong(KEY_LAST_REM_MS, 0L)
            .putLong(KEY_LAST_WALL, 0L)
            .putInt(KEY_BOOT_COUNT, -1)
            .commit()
    }

    /** Turns off PIN protection (call ONLY after verifying current PIN!). */
    @Synchronized
    fun disablePin(prefs: Prefs) {
        prefs.sp.edit()
            .putString(KEY_PIN, "")
            .putBoolean(KEY_PIN_ENABLED, false)
            .putBoolean(KEY_PIN_EXPLICIT_OFF, true)
            .putInt(KEY_WRONG, 0)
            .putInt(KEY_STAGE, 0)
            .putLong(KEY_DURATION_MS, 0L)
            .putLong(KEY_UNTIL_ELAPSED, 0L)
            .putLong(KEY_UNTIL_WALL, 0L)
            .putLong(KEY_LAST_REM_MS, 0L)
            .putLong(KEY_LAST_WALL, 0L)
            .putInt(KEY_BOOT_COUNT, -1)
            .commit()
    }

    fun formatRemaining(ms: Long): String {
        val totalSec = ((ms + 999L) / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return "%02d:%02d".format(mins, secs)
    }
}
