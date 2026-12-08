package sh.pcx.packmerger.pcxapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SecretsTest {

    @Test
    void passwordsAccountsAddressesAndLinksAreStripped() {
        String config = """
                # A comment that goes.
                debug: false
                webhooks:
                  enabled: true
                  url: "https://discord.com/api/webhooks/1/secret"
                  username: "Bot"
                storage:
                  type: "mysql"
                  table-prefix: "x_"
                  mysql:
                    host: "db.example.org"
                    port: 3306
                    username: "root"
                    password: "hunter2"
                    properties:
                      sslKey: abc
                      serverTimezone: "UTC"
                  pool:
                    maximum-size: 2
                other:
                  note: "contact admin@example.org"
                  server: 10.0.0.5
                  local: 127.0.0.1
                  servers:
                    - 192.168.1.20
                    - lobby
                  motd: |
                    first line
                    second line
                  after: kept
                """;
        String stripped = Secrets.strip(config);
        for (String secret : new String[] {"discord.com", "hunter2", "db.example.org", "root", "abc", "Bot",
                "admin@example.org", "10.0.0.5", "192.168.1.20", "second line"}) {
            assertFalse(stripped.contains(secret), secret + " leaked:\n" + stripped);
        }
        for (String kept : new String[] {"debug: false", "enabled: true", "type: \"mysql\"", "table-prefix: \"x_\"",
                "port: 3306", "serverTimezone: \"UTC\"", "maximum-size: 2", "local: 127.0.0.1", "- lobby",
                "after: kept"}) {
            assertTrue(stripped.contains(kept), kept + " lost:\n" + stripped);
        }
        assertTrue(stripped.contains("password: " + Secrets.STRIPPED));
        assertFalse(stripped.contains("#"));
    }

    @Test
    void aPrivateSectionLosesEverythingUnderIt() {
        assertEquals("credentials: " + Secrets.STRIPPED + "\nafter: 1\n",
                Secrets.strip("credentials:\n  user: a\n  key: b\nafter: 1\n"));
    }

    @Test
    void keysAreJudgedByTheirWordsNotBySubstrings() {
        assertTrue(Secrets.isPrivateKey("api-key"));
        assertTrue(Secrets.isPrivateKey("avatar-url"));
        assertTrue(Secrets.isPrivateKey("bot_token"));
        assertTrue(Secrets.isPrivateKey("dbPassword"));
        assertFalse(Secrets.isPrivateKey("keep-inventory"));
        assertFalse(Secrets.isPrivateKey("tooltip"));
        assertFalse(Secrets.isPrivateKey("table-prefix"));
    }

    @Test
    void anEmptyConfigIsEmpty() {
        assertEquals("", Secrets.strip(""));
        assertEquals("", Secrets.strip(null));
    }
}
