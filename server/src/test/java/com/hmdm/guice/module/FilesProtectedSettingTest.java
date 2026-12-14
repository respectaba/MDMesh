package com.hmdm.guice.module;

import com.hmdm.rest.filter.LegacyDeviceApiFilter;
import org.junit.Test;

import javax.servlet.ServletContext;
import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * {@code files.protected}: explicit 1/0 wins; unset or empty is on, except with the legacy device API on (Headwind
 * launchers without secure enrollment download unsigned). The deployment layers must pass "unset" through, or the
 * legacy fallback is unreachable.
 */
public class FilesProtectedSettingTest {

    @Test
    public void unsetOrEmptyIsOnUnlessTheLegacyApiIsOn() {
        Map<String, String> p = new HashMap<>();
        assertTrue(ConfigureModule.filesProtected(context(p)));
        p.put("files.protected", "");
        assertTrue(ConfigureModule.filesProtected(context(p)));
        p.put(LegacyDeviceApiFilter.PARAMETER, "1");
        assertFalse(ConfigureModule.filesProtected(context(p)));
        p.put("files.protected", "${files.protected}");
        assertFalse("an unsubstituted build placeholder counts as unset", ConfigureModule.filesProtected(context(p)));
    }

    @Test
    public void anExplicitValueWins() {
        Map<String, String> p = new HashMap<>();
        p.put(LegacyDeviceApiFilter.PARAMETER, "1");
        p.put("files.protected", "1");
        assertTrue(ConfigureModule.filesProtected(context(p)));
        p.remove(LegacyDeviceApiFilter.PARAMETER);
        p.put("files.protected", "0");
        assertFalse(ConfigureModule.filesProtected(context(p)));
    }

    @Test
    public void theDeploymentDefaultsLeaveItUnset() throws Exception {
        String[][] checks = {
                {"docker/entrypoint.sh", ": \"${FILES_PROTECTED:=}\""},
                {"docker-compose.yml", "FILES_PROTECTED: ${FILES_PROTECTED:-}"},
                {"docker-compose.release.yml", "FILES_PROTECTED: ${FILES_PROTECTED:-}"},
                {"install/install-native.sh", "root_param FILES_PROTECTED files.protected \"\")"},
                {"server/build.properties.example", "\nfiles.protected=\n"},
        };
        for (String[] c : checks) {
            String text = read(c[0]);
            assertTrue(c[0] + " must default FILES_PROTECTED to unset: " + c[1], text.contains(c[1]));
            assertFalse(c[0] + " hard-codes 1", text.contains("FILES_PROTECTED:-1") || text.contains("FILES_PROTECTED:=1")
                    || text.contains("files.protected 1)") || text.contains("\nfiles.protected=1"));
        }
    }

    private static String read(String path) throws Exception {
        File dir = new File(System.getProperty("basedir", ".")).getAbsoluteFile();
        while (dir != null && !(new File(dir, "server").isDirectory() && new File(dir, "install").isDirectory())) {
            dir = dir.getParentFile();
        }
        assertTrue("found the repository root", dir != null);
        return new String(Files.readAllBytes(new File(dir, path).toPath()), StandardCharsets.UTF_8);
    }

    private static ServletContext context(Map<String, String> params) {
        return (ServletContext) Proxy.newProxyInstance(FilesProtectedSettingTest.class.getClassLoader(),
                new Class<?>[]{ServletContext.class},
                (proxy, method, args) -> method.getName().equals("getInitParameter") ? params.get((String) args[0]) : null);
    }
}
