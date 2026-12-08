package sh.pcx.packmerger.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Test kit: what the server reads from plugin.yml before any of the plugin's code runs, and the
 * permission rules every plugin keeps. Extend it once; the plugin id is taken from the main
 * class ({@code sh.pcx.<id>.bukkit.<Main>}).
 *
 * <p>The contract: the main class exists and is a JavaPlugin; Folia is declared and the API
 * version is the oldest supported one; the build filled in the version; every command has a
 * description; every permission the code checks (a {@code "<id>.x"} literal in a shipped source
 * set) is declared and a child of {@code <id>.admin}; every declared permission has an explicit
 * default; a bypass ({@code <id>.bypass} or {@code ....bypass}) defaults to false and stays out of
 * {@code <id>.admin}, so operators never get it silently.
 */
public abstract class DescriptorContract {

    protected YamlConfiguration descriptor;
    protected String id;

    /** The API version plugin.yml must declare: the oldest supported server. */
    protected String apiVersion() {
        return "1.21";
    }

    /** Literals that look like permissions but are not (system properties, metric names). */
    protected Set<String> notPermissions() {
        return Set.of();
    }

    @BeforeEach
    void readDescriptor() throws Exception {
        descriptor = new YamlConfiguration();
        // Permission names contain dots, so paths here are separated by '/'.
        descriptor.options().pathSeparator('/');
        descriptor.loadFromString(BukkitYaml.resource("plugin.yml"));
        Matcher main = Pattern.compile("sh\\.pcx\\.([a-z0-9_]+)\\.").matcher(descriptor.getString("main", ""));
        assertTrue(main.lookingAt(), "main is not a class under sh.pcx.<id>: " + descriptor.getString("main"));
        id = main.group(1);
    }

    /** Every permission a shipped source set checks: {@code "<id>.x"} literals; a literal ending in a dot is a prefix. */
    protected Set<String> checkedPermissions() {
        Pattern permission = Pattern.compile("\"(" + Pattern.quote(id) + "\\.[a-z0-9_.-]*[a-z0-9_-])\"");
        Set<String> used = new TreeSet<>();
        for (SourceScan.Line line : SourceScan.shippedCode()) {
            // System properties share the prefix but are not permissions.
            if (line.text().contains("_PROPERTY") || line.text().contains("getProperty(")) {
                continue;
            }
            Matcher matcher = permission.matcher(line.text());
            while (matcher.find()) {
                used.add(matcher.group(1));
            }
        }
        used.removeAll(notPermissions());
        return used;
    }

    @Test
    public void theMainClassIsAJavaPlugin() throws Exception {
        Class<?> main = Class.forName(descriptor.getString("main"));
        assertTrue(JavaPlugin.class.isAssignableFrom(main), main + " is not a JavaPlugin");
    }

    @Test
    public void itRunsOnFoliaAndTheOldestSupportedApi() {
        assertTrue(descriptor.getBoolean("folia-supported"), "folia-supported: true");
        assertEquals(apiVersion(), descriptor.getString("api-version"));
    }

    @Test
    public void theVersionIsFilledInByTheBuild() {
        String version = descriptor.getString("version", "");
        assertFalse(version.isBlank() || version.contains("$"), "version: " + version);
    }

    @Test
    public void everyCommandHasADescription() {
        ConfigurationSection commands = descriptor.getConfigurationSection("commands");
        assertNotNull(commands, "plugin.yml declares no commands");
        for (String command : commands.getKeys(false)) {
            assertFalse(commands.getString(command + "/description", "").isBlank(), command + " has no description");
        }
    }

    @Test
    public void everyPermissionTheCodeChecksIsDeclaredAndPartOfAdmin() {
        Set<String> used = checkedPermissions();
        assertFalse(used.isEmpty(), "no permission checks found in the shipped sources");
        assertEquals(List.of(), permissionProblems(descriptor, id, used));
    }

    @Test
    public void everyDeclaredPermissionHasAnExplicitDefaultAndABypassIsGivenToNobody() {
        assertEquals(List.of(), permissionProblems(descriptor, id, Set.of()));
    }

    /**
     * What is wrong with the permissions in {@code descriptor}, given the permissions the code
     * checks. Every permission has an explicit default; every checked permission is declared and
     * a child of {@code <id>.admin}, except a bypass, which defaults to false and stays out of admin.
     */
    public static List<String> permissionProblems(YamlConfiguration descriptor, String id, Set<String> used) {
        List<String> problems = new ArrayList<>();
        ConfigurationSection permissions = descriptor.getConfigurationSection("permissions");
        if (permissions == null) {
            return List.of("plugin.yml has no permissions section");
        }
        String adminName = id + ".admin";
        ConfigurationSection admin = permissions.getConfigurationSection(adminName + "/children");
        for (String permission : permissions.getKeys(false)) {
            ConfigurationSection declared = permissions.getConfigurationSection(permission);
            if (declared == null || !declared.contains("default")) {
                problems.add(permission + " has no explicit default");
            } else if (isBypass(id, permission) && !"false".equals(String.valueOf(declared.get("default")))) {
                problems.add(permission + " must default to false (operators would get it silently)");
            }
            if (isBypass(id, permission) && admin != null && admin.getBoolean(permission)) {
                problems.add(permission + " is a bypass and must not be a child of " + adminName);
            }
        }
        for (String permission : used.stream().sorted().toList()) {
            if (!permissions.isConfigurationSection(permission)) {
                problems.add(permission + " is not declared in plugin.yml");
            } else if (!isBypass(id, permission) && !permission.equals(adminName)
                    && (admin == null || !admin.getBoolean(permission))) {
                problems.add(permission + " is not a child of " + adminName);
            }
        }
        return problems;
    }

    /** {@code <id>.bypass}, or a narrower one such as {@code <id>.limit.bypass}. */
    public static boolean isBypass(String id, String permission) {
        return permission.equals(id + ".bypass") || permission.endsWith(".bypass");
    }
}
