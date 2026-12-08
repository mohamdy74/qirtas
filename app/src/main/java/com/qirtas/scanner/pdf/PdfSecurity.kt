package com.qirtas.scanner.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File

/**
 * Local PDF password protection via PdfBox-Android.
 * Android's PdfDocument has no encryption, so protection is a separate
 * post-processing step on the exported file. Everything stays on-device.
 */
object PdfSecurity {

    /** Encrypts [input] with [password] (user + owner password are the same) and writes [output]. */
    fun protectPdf(input: File, output: File, password: String) {
        PDDocument.load(input, com.tom_roush.pdfbox.io.MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val policy = StandardProtectionPolicy(password, password, AccessPermission())
            policy.encryptionKeyLength = 128
            doc.protect(policy)
            doc.save(output)
        }
    }
}
