package app.genkan.launch

/** One entry of the Apps shelf: its name, and what it opens: a package's own launcher entry, or a component ("pkg/class"). */
data class AppEntry(val label: String, val target: String)

/**
 * What the Apps shelf offers. Never an app that can be a home screen (one with a HOME activity):
 * starting one can make it the home app (the Thor's own launcher does so as it opens, a system app
 * needing no one's say), and Genkan's top screen is then gone behind it. The Thor's own tools are
 * there instead, by plain names, each opened at its own screen.
 */
object AppsShelf {

    /** A device tool, opened at [className] of [packageName], under a plain [label]. */
    data class Tool(val label: String, val packageName: String, val className: String) {
        val target: String get() = "$packageName/$className"
    }

    /** The Thor's own tools (AYN's "Odin" apps): its game assistant, its settings, its dual-screen app. */
    val THOR_TOOLS = listOf(
        Tool("Game assistant", "com.odin.gameassistant", "com.ro.gameassistant.activity.MainActivity"),
        Tool("Thor settings", "com.odin.settings", "com.ro.settings.activity.MainSettingsActivity"),
        Tool("Dual-screen", "com.odin.dualscreen.assistant", "com.odin.dualscreen.assistant.activities.MainActivity"),
    )

    /**
     * The shelf from the [launchable] apps (label, package), less Genkan itself ([own]), every
     * package with a home screen ([homes]) and the tools' own packages, which come as [tools] for
     * those [installed] that the device lets another app open ([opens]: some of the Thor's are
     * reached only from its own launcher); by name.
     */
    fun entries(
        launchable: List<Pair<String, String>>,
        homes: Set<String>,
        own: String,
        installed: (String) -> Boolean,
        tools: List<Tool> = THOR_TOOLS,
        opens: (Tool) -> Boolean = { true },
    ): List<AppEntry> {
        val toolPackages = tools.map { it.packageName }.toSet()
        val apps = launchable
            .filter { (_, pkg) -> pkg != own && pkg !in homes && pkg !in toolPackages }
            .distinctBy { it.second }
            .map { (label, pkg) -> AppEntry(label, pkg) }
        val own = tools.filter { installed(it.packageName) && it.packageName !in homes && opens(it) }.map { AppEntry(it.label, it.target) }
        return (apps + own).sortedBy { it.label.lowercase() }
    }

    /** The component an entry's [target] names ("pkg/class"), or null for a package's own launcher entry. */
    fun component(target: String): Pair<String, String>? =
        target.split('/').takeIf { it.size == 2 && it.all(String::isNotBlank) }?.let { it[0] to it[1] }
}
