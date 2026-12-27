package dev.kinotv.launcher.integration

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * Verifies exact partner package name and matching signing certificate SHA-256 on API 28+ (M4.2).
 */
object PartnerVerifier {
    data class VerificationResult(
        val allowed: Boolean,
        val reason: String? = null
    )

    fun verifyPartner(
        context: Context,
        expectedPackage: String,
        callingPackage: String? = expectedPackage,
        overrideCheck: ((String) -> VerificationResult)? = null
    ): VerificationResult {
        if (callingPackage != expectedPackage) {
            return VerificationResult(false, "package_mismatch")
        }
        if (overrideCheck != null) {
            return overrideCheck(expectedPackage)
        }
        return try {
            val pm = context.packageManager
            val ownDigests = signingCertSha256(pm, context.packageName)
            val partnerDigests = signingCertSha256(pm, expectedPackage)
            if (ownDigests.isEmpty() || partnerDigests.isEmpty()) {
                return VerificationResult(false, "missing_signature")
            }
            if (ownDigests.intersect(partnerDigests).isEmpty()) {
                return VerificationResult(false, "signature_mismatch")
            }
            VerificationResult(true)
        } catch (_: PackageManager.NameNotFoundException) {
            VerificationResult(false, "partner_not_found")
        } catch (_: Exception) {
            VerificationResult(false, "verify_error")
        }
    }

    @Suppress("DEPRECATION")
    fun signingCertSha256(pm: PackageManager, packageName: String): Set<String> {
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = pkgInfo.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else {
            pkgInfo.signatures
        } ?: return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return signatures.map { sig ->
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
