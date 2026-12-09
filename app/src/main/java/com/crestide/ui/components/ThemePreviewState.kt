package com.crestide.ui.components

/**
 * Live-preview state for the Color Theme QuickPick.
 *
 * VS Code applies the highlighted theme immediately while you move through the
 * list and restores the previously active theme if you dismiss the picker
 * without committing. This keeps the theme that was active when the picker
 * opened (the rollback target) alongside the theme currently previewed.
 *
 * Plain Kotlin on purpose so the logic is unit-testable without Compose.
 */
data class ThemePreview(
    /** Theme id that was committed when the picker opened. */
    val originalThemeId: String,
    /** Theme id currently reflected in the UI (may be an uncommitted preview). */
    val previewedThemeId: String = originalThemeId,
    /** Theme id committed during this picker session, if any. */
    val committedThemeId: String? = null
) {
    /** True while the UI shows an uncommitted theme. */
    val isDirty: Boolean get() = committedThemeId == null && previewedThemeId != originalThemeId

    /** Highlights [themeId] without committing it. */
    fun preview(themeId: String): ThemePreview =
        if (themeId == previewedThemeId) this else copy(previewedThemeId = themeId)

    /** Commits [themeId]; the preview keeps rendering it so there is no flash. */
    fun commit(themeId: String): ThemePreview = copy(previewedThemeId = themeId, committedThemeId = themeId)

    /** Theme id the UI should show: the commit, else the rollback target. */
    fun settledThemeId(): String = committedThemeId ?: originalThemeId
}
