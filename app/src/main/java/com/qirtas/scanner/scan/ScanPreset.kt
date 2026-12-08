package com.qirtas.scanner.scan

import com.qirtas.scanner.R

/**
 * Ready presets (v1): filter + export DPI in one tap.
 * - Document: everyday pages — smart-auto filter, 150 DPI.
 * - Receipt: small dense print — pure-ink filter (kills the grey
 *   receipt background), 200 DPI so the small text stays readable.
 * - Whiteboard: brighten + strong white balance — 150 DPI.
 * The preset is stored on the Document (scanPreset + exportDpi) and
 * used at PDF export; the filter preset drives the Review screen.
 */
enum class ScanPreset(
    val nameRes: Int,
    val descRes: Int,
    val filter: FilterPipeline.FilterPreset,
    val dpi: Int
) {
    DOCUMENT(
        R.string.preset_document,
        R.string.preset_document_desc,
        FilterPipeline.FilterPreset.AUTO,
        150
    ),
    RECEIPT(
        R.string.preset_receipt,
        R.string.preset_receipt_desc,
        FilterPipeline.FilterPreset.INK,
        200
    ),
    WHITEBOARD(
        R.string.preset_whiteboard,
        R.string.preset_whiteboard_desc,
        FilterPipeline.FilterPreset.LIGHTEN,
        150
    )
}
