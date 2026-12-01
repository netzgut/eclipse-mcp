package net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring;

import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.internal.corext.codemanipulation.CodeGenerationSettings;
import org.eclipse.jdt.internal.corext.codemanipulation.tostringgeneration.ToStringGenerationSettings;
import org.eclipse.jdt.internal.corext.codemanipulation.tostringgeneration.ToStringGenerationSettingsCore;
import org.eclipse.jdt.internal.corext.codemanipulation.tostringgeneration.ToStringTemplateParser;
import org.eclipse.jdt.internal.corext.fix.CleanUpConstants;
import org.eclipse.jdt.internal.ui.JavaPlugin;
import org.eclipse.jdt.internal.ui.preferences.JavaPreferencesSettings;
import org.eclipse.jdt.ui.PreferenceConstants;
import org.eclipse.jface.dialogs.DialogSettings;
import org.eclipse.jface.dialogs.IDialogSettings;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// How Eclipse's Source menu generates code for a project: the project's code style preferences, and the choices the
/// user last made in the Generate `toString()` and Generate `hashCode()` and `equals()` dialogs.
///
/// The dialog choices are read, never written. Uses JDT's internal `JavaPreferencesSettings`, `JavaPlugin` and
/// `ToStringGenerationSettings`.
@NullMarked
public final class CodeSettings {

    /// The section of Eclipse's dialog settings shared by the source action dialogs for methods.
    private static final String METHODS_SECTION = "SourceActionDialog.methods";

    private static final String INSTANCE_OF  = "InstanceOf";
    private static final String BLOCKS       = "Blocks";
    private static final String OBJECTS_HASH = "Objects.equals & Objects.hash";
    private static final String TRUE         = "true";

    /// The choices of the Generate `hashCode()` and `equals()` dialog.
    ///
    /// @param instanceOf compare the types with `instanceof` rather than `getClass()`
    /// @param blocks put the body of each `if` in a block
    /// @param objectsHash use `Objects.hash` and `Objects.equals`
    public record EqualsStyle(boolean instanceOf, boolean blocks, boolean objectsHash) {
    }

    private CodeSettings() {
        // Static functions only
    }

    /// The project's settings for generated code: comments, `this.`, `@Override` and indentation.
    public static CodeGenerationSettings generation(IJavaProject project) {
        return JavaPreferencesSettings.getCodeGenerationSettings(project);
    }

    /// The style the Generate `hashCode()` and `equals()` dialog last used, or its defaults.
    public static EqualsStyle equalsStyle() {
        IDialogSettings section = methodsSection();
        return new EqualsStyle(bool(section.get(INSTANCE_OF), false),
                               bool(section.get(BLOCKS), false),
                               bool(section.get(OBJECTS_HASH), true));
    }

    /// The style the Generate `toString()` dialog last used, or its defaults, with the project's code settings.
    public static ToStringGenerationSettingsCore toStringStyle(IJavaProject project) {
        IDialogSettings section = methodsSection();
        ToStringGenerationSettings settings = new ToStringGenerationSettings(section);
        String[] templates = section.getArray(ToStringGenerationSettingsCore.SETTINGS_TEMPLATES);
        int chosen = settings.stringFormatTemplateNumber;
        settings.stringFormatTemplate = templates != null && chosen >= 0 && chosen < templates.length
            ? templates[chosen]
            : ToStringTemplateParser.DEFAULT_TEMPLATE;
        generation(project).setSettings(settings);
        settings.useBlocks = usesBlocks(project);
        return settings;
    }

    /// Whether the project's clean-up profile puts control statement bodies in blocks, as the Generate `toString()`
    /// action reads it.
    private static boolean usesBlocks(IJavaProject project) {
        if (TRUE.equals(PreferenceConstants.getPreference(CleanUpConstants.CONTROL_STATEMENTS_USE_BLOCKS, project)) == false) {
            return false;
        }

        return TRUE.equals(PreferenceConstants.getPreference(CleanUpConstants.CONTROL_STATEMENTS_USE_BLOCKS_ALWAYS, project))
               || TRUE.equals(PreferenceConstants.getPreference(CleanUpConstants.CONTROL_STATEMENTS_USE_BLOCKS_NO_FOR_RETURN_AND_THROW,
                                                                project));
    }

    /// The dialog settings section, or an empty one when no dialog was opened yet. Never adds a section.
    private static IDialogSettings methodsSection() {
        IDialogSettings section = JavaPlugin.getDefault().getDialogSettings().getSection(METHODS_SECTION);
        return section == null ? new DialogSettings(METHODS_SECTION) : section;
    }

    private static boolean bool(@Nullable String value, //
                                boolean fallback) {
        return value == null ? fallback : Boolean.parseBoolean(value);
    }
}
