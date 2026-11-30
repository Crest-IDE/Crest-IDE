package com.crestide.core.model

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.crestide.icons.CrestIcons

/**
 * Descriptor containing Monaco language ID and Compose UI icon styling for a file type.
 */
data class FileTypeDescriptor(
    val languageId: String,
    val icon: ImageVector,
    val iconColor: Color
)

/**
 * Single source of truth for file extensions, Monaco language identifiers, and UI icon styling.
 */
object FileTypeRegistry {
    // Theme Colors for File Icons matching VS Code Material standards
    val ColorFolder = Color(0xFFDCDCAA)
    val ColorKotlin = Color(0xFFFFA657)
    val ColorJava = Color(0xFFE76F00)
    val ColorJavaScript = Color(0xFFF7DF1E)
    val ColorTypeScript = Color(0xFF3178C6)
    val ColorPython = Color(0xFF3776AB)
    val ColorJson = Color(0xFFCBCB41)
    val ColorYaml = Color(0xFFCB171E)
    val ColorHtml = Color(0xFFE34C26)
    val ColorCss = Color(0xFF388BFD)
    val ColorMarkdown = Color(0xFF519ABA)
    val ColorXml = Color(0xFF4EC9B0)
    val ColorSql = Color(0xFFCC292B)
    val ColorShell = Color(0xFF89E051)
    val ColorRust = Color(0xFFDEA584)
    val ColorCpp = Color(0xFF00599C)
    val ColorC = Color(0xFF555555)
    val ColorCSharp = Color(0xFF178600)
    val ColorGo = Color(0xFF00ADD8)
    val ColorPhp = Color(0xFF4F5D95)
    val ColorRuby = Color(0xFF701516)
    val ColorSwift = Color(0xFFF05138)
    val ColorDart = Color(0xFF00B4AB)
    val ColorLua = Color(0xFF000080)
    val ColorToml = Color(0xFF9C4221)
    val ColorVue = Color(0xFF41B883)
    val ColorSvelte = Color(0xFFFF3E00)
    val ColorDocker = Color(0xFF2496ED)
    val ColorDefault = Color(0xFFCCCCCC)

    /**
     * Resolves the [FileTypeDescriptor] corresponding to the given file name or extension.
     */
    fun getDescriptor(filename: String): FileTypeDescriptor {
        val lower = filename.lowercase()
        // Special filenames
        if (lower == "dockerfile" || lower.startsWith("dockerfile.")) {
            return FileTypeDescriptor("dockerfile", CrestIcons.Code, ColorDocker)
        }
        if (lower == "makefile" || lower == "gnumakefile") {
            return FileTypeDescriptor("makefile", CrestIcons.ToolHammer, ColorDefault)
        }
        if (lower == ".gitignore" || lower == ".gitattributes" || lower == ".gitmodules") {
            return FileTypeDescriptor("ignore", CrestIcons.FileGit, ColorDefault)
        }
        if (lower == ".env" || lower.startsWith(".env.")) {
            return FileTypeDescriptor("ini", CrestIcons.SettingsGear, ColorDefault)
        }

        val ext = filename.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "kt", "kts" -> FileTypeDescriptor("kotlin", CrestIcons.Code, ColorKotlin)
            "java" -> FileTypeDescriptor("java", CrestIcons.Code, ColorJava)
            "js", "jsx", "mjs", "cjs" -> FileTypeDescriptor("javascript", CrestIcons.Code, ColorJavaScript)
            "ts", "tsx", "mts", "cts" -> FileTypeDescriptor("typescript", CrestIcons.Code, ColorTypeScript)
            "py", "pyw", "ipynb" -> FileTypeDescriptor("python", CrestIcons.Code, ColorPython)
            "json" -> FileTypeDescriptor("json", CrestIcons.Json, ColorJson)
            "jsonc", "json5" -> FileTypeDescriptor("jsonc", CrestIcons.Json, ColorJson)
            "yml", "yaml" -> FileTypeDescriptor("yaml", CrestIcons.Json, ColorYaml)
            "html", "htm", "xhtml" -> FileTypeDescriptor("html", CrestIcons.Code, ColorHtml)
            "css" -> FileTypeDescriptor("css", CrestIcons.Code, ColorCss)
            "scss", "sass" -> FileTypeDescriptor("scss", CrestIcons.Code, ColorCss)
            "less" -> FileTypeDescriptor("less", CrestIcons.Code, ColorCss)
            "md", "markdown", "mdx" -> FileTypeDescriptor("markdown", CrestIcons.FileTextOutlined, ColorMarkdown)
            "xml", "xsd", "svg", "plist" -> FileTypeDescriptor("xml", CrestIcons.Code, ColorXml)
            "sql", "dsql" -> FileTypeDescriptor("sql", CrestIcons.Code, ColorSql)
            "sh", "bash", "zsh", "fish", "ksh" -> FileTypeDescriptor("shell", CrestIcons.TerminalAlt, ColorShell)
            "ps1", "psm1", "psd1" -> FileTypeDescriptor("powershell", CrestIcons.TerminalAlt, ColorShell)
            "bat", "cmd" -> FileTypeDescriptor("bat", CrestIcons.TerminalAlt, ColorShell)
            "c", "h" -> FileTypeDescriptor("c", CrestIcons.Code, ColorC)
            "cpp", "cc", "cxx", "hpp", "hh", "hxx", "inl" -> FileTypeDescriptor("cpp", CrestIcons.Code, ColorCpp)
            "cs", "csx" -> FileTypeDescriptor("csharp", CrestIcons.Code, ColorCSharp)
            "rs" -> FileTypeDescriptor("rust", CrestIcons.FileRust, ColorRust)
            "go" -> FileTypeDescriptor("go", CrestIcons.Code, ColorGo)
            "php", "phtml" -> FileTypeDescriptor("php", CrestIcons.Code, ColorPhp)
            "rb", "erb", "rake", "gemspec" -> FileTypeDescriptor("ruby", CrestIcons.Code, ColorRuby)
            "swift" -> FileTypeDescriptor("swift", CrestIcons.Code, ColorSwift)
            "dart" -> FileTypeDescriptor("dart", CrestIcons.Code, ColorDart)
            "lua" -> FileTypeDescriptor("lua", CrestIcons.Code, ColorLua)
            "toml" -> FileTypeDescriptor("toml", CrestIcons.FileToml, ColorToml)
            "ini", "cfg", "conf", "properties" -> FileTypeDescriptor("ini", CrestIcons.SettingsGear, ColorDefault)
            "dockerfile" -> FileTypeDescriptor("dockerfile", CrestIcons.Code, ColorDocker)
            "vue" -> FileTypeDescriptor("vue", CrestIcons.Code, ColorVue)
            "svelte" -> FileTypeDescriptor("svelte", CrestIcons.Code, ColorSvelte)
            "graphql", "gql" -> FileTypeDescriptor("graphql", CrestIcons.Code, ColorJson)
            "r", "rmd" -> FileTypeDescriptor("r", CrestIcons.Code, ColorCpp)
            "zig" -> FileTypeDescriptor("zig", CrestIcons.Code, ColorRust)
            "diff", "patch" -> FileTypeDescriptor("diff", CrestIcons.FileDiff, ColorDefault)
            else -> FileTypeDescriptor("plaintext", CrestIcons.File, ColorDefault)
        }
    }

    /**
     * Detects the Monaco language ID for syntax highlighting.
     */
    fun detectLanguage(filename: String): String = getDescriptor(filename).languageId

    /**
     * Returns the pair of (ImageVector, Color) for UI file tree rendering.
     */
    fun getFileIcon(filename: String): Pair<ImageVector, Color> {
        val descriptor = getDescriptor(filename)
        return Pair(descriptor.icon, descriptor.iconColor)
    }
}
