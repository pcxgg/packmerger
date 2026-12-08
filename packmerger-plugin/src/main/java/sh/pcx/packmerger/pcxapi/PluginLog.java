package sh.pcx.packmerger.pcxapi;

/**
 * Where the PCX service client and its notices write to the console. The plugin passes its
 * {@link sh.pcx.packmerger.PluginLogger}; tests pass {@link #NONE} or a list. Any thread.
 */
public interface PluginLog {

    /** Writes nothing. */
    PluginLog NONE = new PluginLog() {
        @Override
        public void info(String message) {
        }

        @Override
        public void warn(String message) {
        }

        @Override
        public void debug(String message) {
        }
    };

    void info(String message);

    void warn(String message);

    /** Only shown with {@code log-level: debug}. */
    void debug(String message);
}
