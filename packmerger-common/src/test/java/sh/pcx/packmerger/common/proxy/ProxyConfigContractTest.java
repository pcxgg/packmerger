package sh.pcx.packmerger.common.proxy;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.packmerger.common.testkit.ConfigContract;

/**
 * The proxy plugins' config.properties against the kit's config contract. A properties file holds
 * text only, so the wrong value is the contract's value written as text.
 */
class ProxyConfigContractTest extends ConfigContract {

    @TempDir
    Path folder;

    /** The file the proxy writes on its first start. */
    @Override
    protected Map<?, ?> bundled() throws Exception {
        Path dir = Files.createTempDirectory(folder, "bundled");
        ProxySettings.load(dir, warning -> { }, name -> null);
        Properties props = new Properties();
        try (Reader in = Files.newBufferedReader(dir.resolve(ProxySettings.FILE_NAME))) {
            props.load(in);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        props.stringPropertyNames().stream().sorted().forEach(key -> out.put(key, props.getProperty(key)));
        return out;
    }

    @Override
    protected List<String> read(Map<?, ?> file, Set<String> asked) {
        Properties props = new Properties() {
            @Override
            public String getProperty(String key) {
                asked.add(key);
                return super.getProperty(key);
            }

            @Override
            public String getProperty(String key, String defaultValue) {
                asked.add(key);
                String value = super.getProperty(key);
                return value == null ? defaultValue : value;
            }
        };
        file.forEach((key, value) -> props.setProperty(String.valueOf(key), String.valueOf(value)));
        List<String> problems = new ArrayList<>();
        ProxySettings.read(props, problems::add, name -> null);
        return problems;
    }

    /** Allowed difference: config.properties has no layout version; keys it lacks are appended on load. */
    @Override
    protected String versionKey() {
        return null;
    }

    @Override
    protected int currentVersion() {
        return 0;
    }

    @Override
    protected int migratedVersionOfTheOldestFile() {
        return 0;
    }

    @Override
    protected Map<String, String> theWrongValueIsValidAt() {
        return Map.of(
                "prompt", "any text is a prompt",
                "secret", "any text is a secret",
                "accept-from", "a comma-separated list of proxy server names, which may be any text");
    }
}
